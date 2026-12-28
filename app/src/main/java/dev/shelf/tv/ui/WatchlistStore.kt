package dev.shelf.tv.ui

import android.util.Log
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.shelf.tv.data.CachedDetail
import dev.shelf.tv.data.CachedSeen
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.data.WatchlistCache
import dev.shelf.tv.data.WatchlistSnapshot
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.plex.WatchlistRead
import dev.shelf.tv.plex.catalogId
import dev.shelf.tv.plex.catalogKey
import dev.shelf.tv.plex.externalNumber
import dev.shelf.tv.plex.isCatalog
import dev.shelf.tv.seerr.AutoRequest
import dev.shelf.tv.seerr.SeerrClient
import dev.shelf.tv.seerr.SeerrException
import dev.shelf.tv.seerr.SeerrMediaInfo
import dev.shelf.tv.seerr.SeerrQuality
import dev.shelf.tv.seerr.SeerrRequestInfo
import dev.shelf.tv.seerr.SeerrSeasonStatus
import dev.shelf.tv.seerr.SeerrSession
import dev.shelf.tv.seerr.SeerrTitle
import dev.shelf.tv.seerr.autoRequestOf
import dev.shelf.tv.seerr.autoRequestOff
import dev.shelf.tv.seerr.hostOf
import dev.shelf.tv.seerr.lanHost
import dev.shelf.tv.seerr.normalizeSeerrAddress
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.externalIds
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.safeError
import dev.shelf.tv.server.sameTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** A Seerr that answered at [base]; [jellyfinSignIn]: it takes Jellyfin accounts only, so no Plex token goes there. */
data class FoundSeerr(val base: String, val version: String, val jellyfinSignIn: Boolean)

/**
 * The Plex Watchlist and what goes with it: the list and its details, changes made on the TV, which titles the library in
 * use has, the Seerr sign-in and the requests made there. The state is Compose's; the decisions are in WatchlistRules.
 * Everything here belongs to the Plex account: [reset] drops it all.
 */
class WatchlistStore(
    private val parent: CoroutineScope,
    private val prefs: Prefs,
    private val plex: PlexClient,
    private val seerr: SeerrClient,
    private val cache: WatchlistCache,
    /** The media server in use, if connected, and its client. */
    private val server: () -> PlexServer?,
    private val client: (PlexServer) -> MediaClient,
    /** True while the title's page is on screen: an error is said there, not in a notice. */
    private val onScreen: (String) -> Boolean,
    private val say: (String) -> Unit,
    private val now: () -> Long,
    private val countdownMs: Long = COUNTDOWN_MS,
    private val spaceAgainMs: Long = SPACE_AGAIN_MS,
    /** What Shelf knows of a film (a tmdb id) it had deleted and the library does not have; empty for any other. See FilmDeletion. */
    private val deleted: (Int) -> List<DeletedFilm> = { emptyList() },
    /** Whether Shelf's delete of this film happened is not known yet. */
    private val deleteOpen: (Int) -> Boolean = { false },
) {
    private var job = SupervisorJob(parent.coroutineContext[Job])
    private var scope = CoroutineScope(parent.coroutineContext + job)

    var signedIn by mutableStateOf(prefs.plexToken != null); private set
    var onHome by mutableStateOf(prefs.watchlistOnHome); private set
    /** The row is on Home, the menus offer the list. */
    val visible: Boolean get() = signedIn && onHome

    fun showOnHome(on: Boolean) { onHome = on; prefs.watchlistOnHome = on }

    // ---------------- the list ----------------

    /** A list is known (from the file or from Plex): an empty one is then really empty. */
    var loaded by mutableStateOf(false); private set
    var unreachable by mutableStateOf(false); private set
    /** plex.tv refused the token: the titles stay, the row says so. Nothing is signed out by it. */
    var signInAgain by mutableStateOf(false); private set

    private var rows by mutableStateOf<List<PlexItem>>(emptyList())
    private var intents by mutableStateOf<Map<String, ListIntent>>(emptyMap())
    private val details = mutableStateMapOf<String, CachedDetail>()
    /** Titles looked at that need not be on the list (search results, a title just removed, one added from the library). */
    private val seeds = mutableStateMapOf<String, PlexItem>()

    /** The row: every title on the list, in list order, as fully as it is known. */
    val items: List<PlexItem> by derivedStateOf { applyIntents(rows, intents.values).map { row -> full(row) } }
    private val listed: Set<String> by derivedStateOf { items.mapTo(HashSet()) { it.ratingKey } }

    fun onList(key: String): Boolean = key in listed

    /** The row's title with its details, the row's own art kept (another address would load the picture twice). */
    private fun full(row: PlexItem): PlexItem {
        val d = details[row.ratingKey]?.item ?: return row
        return d.copy(thumb = row.thumb ?: d.thumb, art = row.art ?: d.art)
    }

    /** A title by its "pd:" key, wherever it is known from. */
    fun title(key: String): PlexItem? =
        items.firstOrNull { it.ratingKey == key } ?: details[key]?.item ?: seeds[key]

    fun seed(item: PlexItem) {
        if (item.ratingKey !in details) seeds[item.ratingKey] = item
    }

    private var etag: String? = null
    private var etagWrites = -1
    private var writes = 0
    private var lastRead: Long? = null
    private var readJob: Job? = null
    private var readAgain = false
    private var errors = 0

    /** The wait before the next read while Home is open, counted from the last one: longer after each failure. */
    fun pollDelay(): Long {
        val gap = minOf(POLL_MS shl minOf(errors, 4), POLL_MAX_MS)
        return (gap - (lastRead?.let { now() - it } ?: 0L)).coerceIn(POLL_LEAST_MS, gap)
    }

    /** The file's list, at start: ahead of Plex's answer. */
    fun restore(s: WatchlistSnapshot?) {
        if (s == null || prefs.plexToken == null || loaded) return
        rows = s.items
        details.putAll(s.details)
        s.seen.forEach { (key, seen) -> if (key !in online) online[key] = seen }
        loaded = true
    }

    /** Reads the list. [force]: however recent the last read, and once more if one is running. */
    fun refresh(force: Boolean = false) {
        val token = prefs.plexToken
        signedIn = token != null
        if (token == null) return
        if (readJob?.isActive == true) {
            if (force) readAgain = true
            return
        }
        val t = now()
        if (!force && lastRead?.let { t - it < THROTTLE_MS } == true) return
        lastRead = t
        readJob = scope.launch {
            do {
                readAgain = false
                read(token)
            } while (readAgain)
        }
    }

    private suspend fun read(token: String) {
        val startedAt = now()
        val writesBefore = writes
        try {
            // Only a tag from a complete read with no change since: else "unchanged" could hide one of our own writes.
            val tag = etag?.takeIf { etagWrites == writes && intents.isEmpty() }
            when (val answer = plex.watchlist(token, tag)) {
                WatchlistRead.Unchanged -> Log.i(TAG, "watchlist: unchanged")
                is WatchlistRead.Titles -> {
                    rows = answer.items
                    answer.items.forEach(::noteSeen)
                    etag = answer.etag
                    etagWrites = writesBefore
                    intents = settleIntents(intents, answer.items.mapTo(HashSet()) { it.ratingKey }, startedAt)
                    Log.i(TAG, "watchlist: ${answer.items.size} titles in ${now() - startedAt}ms")
                    persist()
                }
            }
            errors = 0; unreachable = false; signInAgain = false; loaded = true
            loadDetails(token)
            if (needsMatch()) match() else loadSeen()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The titles stay as they were: a failed read never empties the row.
            etag = null
            errors++
            if (e is PlexHttpException && e.code == 401) signInAgain = true else unreachable = true
            Log.w(TAG, "watchlist: ${safeError(e)}")
        }
    }

    private var saveJob: Job? = null

    private fun persist() {
        saveJob?.cancel()
        val epoch = cache.epoch
        saveJob = scope.launch {
            delay(SAVE_AFTER_MS)
            val list = applyIntents(rows, intents.values)
            val snapshot = WatchlistSnapshot(
                list, list.mapNotNull { r -> details[r.ratingKey]?.let { r.ratingKey to it } }.toMap(),
                list.mapNotNull { r -> online[r.ratingKey]?.let { r.ratingKey to it } }.toMap(),
            )
            withContext(Dispatchers.IO) { cache.save(snapshot, epoch) }
        }
    }

    // ---------------- details ----------------

    private var detailJob: Job? = null
    /** Titles whose details could not be read (the page then says so instead of waiting). */
    private val detailFailed = mutableStateMapOf<String, Boolean>()

    fun failedToLoad(key: String): Boolean = detailFailed[key] == true

    private fun stale(d: CachedDetail?): Boolean = d == null || System.currentTimeMillis() - d.at > DETAIL_TTL_MS

    /** Every title's details, three at a time in list order; the ones kept are read again after a week. */
    private fun loadDetails(token: String) {
        if (detailJob?.isActive == true) return
        detailJob = scope.launch {
            val tried = HashSet<String>()
            var read = 0
            while (true) {
                val batch = items.filter { it.ratingKey !in tried && stale(details[it.ratingKey]) }.take(DETAILS_AT_ONCE)
                if (batch.isEmpty()) break
                batch.forEach { tried += it.ratingKey }
                batch.map { async { loadDetail(token, it.ratingKey) } }.awaitAll()
                read += batch.size
                if (read % 30 == 0) persist()
            }
            if (read > 0) {
                persist()
                if (needsMatch()) match()
            }
        }
    }

    private suspend fun loadDetail(token: String, key: String) {
        try {
            val item = plex.catalogItem(token, catalogId(key)) ?: throw IOException("no such title")
            details[key] = CachedDetail(System.currentTimeMillis(), item.copy(ratingKey = key))
            noteSeen(item.copy(ratingKey = key))
            detailFailed.remove(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            detailFailed[key] = true
            Log.w(TAG, "watchlist details ${catalogId(key)}: ${safeError(e)}")
        }
    }

    // ---------------- watched, for what the library does not have ----------------

    /** What the Plex account says of online titles. Not here: not known, and then nothing is said. */
    private val online = mutableStateMapOf<String, CachedSeen>()
    private var seenJob: Job? = null
    private var seenFailedAt: Long? = null

    /** The account has watched [item], an online title the library does not have (a held one shows the library's own mark). */
    fun watchedOnline(item: PlexItem): Boolean =
        item.isCatalog && heldItem(item.ratingKey) == null && (online[item.ratingKey]?.seen ?: item.seenOnline) == true

    private fun noteSeen(item: PlexItem) {
        val seen = item.seenOnline ?: return
        online[item.ratingKey] = CachedSeen(System.currentTimeMillis(), seen)
    }

    private fun askedSince(key: String, ms: Long): Boolean = online[key]?.let { System.currentTimeMillis() - it.at in 0 until ms } == true

    /** Asks the account about one title; false: no answer, what was known stays. */
    private suspend fun readSeen(token: String, item: PlexItem): Boolean = try {
        val seen = plex.seenOnline(token, catalogId(item.ratingKey), item.isShow)
        online[item.ratingKey] = CachedSeen(System.currentTimeMillis(), seen)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "watched online: ${safeError(e)}")
        false
    }

    /**
     * The marks of the row's tiles whose title the library does not have. The list and the details bring them where Plex sends
     * them along; the rest is asked for one by one, three at a time and once a day, and not on after a failure.
     */
    private fun loadSeen() {
        val token = prefs.plexToken ?: return
        if (seenJob?.isActive == true || seenFailedAt?.let { now() - it < SEEN_RETRY_MS } == true) return
        val missing = items.filter { held[it.ratingKey].let { h -> h != null && h.item == null } }
        val ask = missing.filter { !askedSince(it.ratingKey, SEEN_TTL_MS) }
        if (ask.isEmpty()) return
        seenJob = scope.launch {
            var read = 0
            for (some in ask.chunked(DETAILS_AT_ONCE)) {
                val ok = some.map { async { readSeen(token, it) } }.awaitAll()
                read += ok.count { it }
                if (false in ok) { seenFailedAt = now(); break }
            }
            Log.i(
                TAG,
                "watched online: ${missing.size} titles not in the library, ${missing.size - ask.size} marks known or sent with the list, " +
                    "$read of ${ask.size} asked for one by one, ${missing.count { online[it.ratingKey]?.seen == true }} watched",
            )
            persist()
        }
    }

    /**
     * [film] of the library was deleted ([guid]: what Plex online calls it): it is not held any more, Seerr can be asked for it
     * again, and it says "Watched" if that was made sure of. Told here, as no server has noticed yet.
     */
    fun libraryLost(film: PlexItem, tmdb: Int, guid: String?, watched: Boolean) {
        freedAt = now()
        val keys = held.filterValues { it.item?.ratingKey == film.ratingKey }.keys + listOfNotNull(guid?.let { catalogKey(it.substringAfterLast('/')) })
        for (key in keys) {
            held[key] = Held(null)
            failed.remove(key)
            if (watched) online[key] = CachedSeen(System.currentTimeMillis(), true) else online.remove(key)
        }
        val before = media["movie:$tmdb"]?.info ?: SeerrMediaInfo(tmdbId = tmdb, mediaType = "movie")
        media["movie:$tmdb"] = MediaAnswer(before.copy(status = 7, downloadStatus = emptyList(), serviceId = null, externalServiceId = null))
        persist()
        loadSeen()
    }

    // ---------------- changes ----------------

    private var seq = 0L
    private val writing = HashSet<String>()

    /** Puts [item] (a "pd:" title) on the list or takes it off: shown at once, written to Plex, taken back if it refuses. */
    fun setListed(item: PlexItem, on: Boolean) {
        val token = prefs.plexToken ?: return
        val key = item.ratingKey
        seed(item)
        val before = intents[key]
        val fallback = if (before?.landedAt != null) before.copy(fallback = null) else before?.fallback
        intents = intents + (key to ListIntent(title(key) ?: item, on, ++seq, fallback = fallback))
        writes++
        // One request at a time per title: the one running sends the newest wish when it is done.
        if (writing.add(key)) scope.launch { write(token, key) }
        persist()
        if (on) {
            loadDetails(token)
            match()
            // Asked now: it may have been switched on in Seerr a minute ago, and then adding is as good as Download.
            scope.launch {
                readAutoRequest(maxAgeMs = 0)
                autoRequestFor(item.isShow)?.let(say)
            }
        }
    }

    private suspend fun write(token: String, key: String) {
        try {
            while (true) {
                val want = intents[key]?.takeIf { it.landedAt == null } ?: break
                val action = if (want.on) "add" else "remove"
                try {
                    plex.setWatchlisted(token, catalogId(key), want.on)
                    Log.i(TAG, "watchlist $action ${catalogId(key)}: ok")
                    writes++
                    val landed = want.copy(landedAt = now(), fallback = null)
                    val current = intents[key] ?: continue
                    intents = intents + (key to if (current.seq == want.seq) landed else current.copy(fallback = landed))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "watchlist $action ${catalogId(key)}: ${safeError(e)}")
                    if (e is PlexHttpException && e.code == 401) signInAgain = true
                    if (intents[key]?.seq != want.seq) continue // pressed again meanwhile: that is what gets sent
                    intents = want.fallback?.let { intents + (key to it) } ?: (intents - key)
                    say(if (want.on) "Plex did not add ${want.item.title} to the Watchlist" else "Plex did not remove ${want.item.title} from the Watchlist")
                    persist()
                    refresh(force = true)
                }
            }
        } finally {
            writing.remove(key)
        }
    }

    // ---------------- the library in use ----------------

    private class Held(val item: PlexItem?)

    /** Titles the library was asked about: with the server's item, or without one (not held). Not here: not known. */
    private val held = mutableStateMapOf<String, Held>()
    var matchFailed by mutableStateOf(false); private set
    /** When the library in use last answered. */
    private var matchedAt: Long? = null
    private var serverIdentity: String? = null
    private var serverGen = 0
    private var matchJob: Job? = null
    private var matchAgain = false

    fun heldItem(key: String): PlexItem? = held[key]?.item

    /** The list's title a library item is, if it is on the list. */
    fun listedAs(item: PlexItem): PlexItem? {
        if (!item.isMovie && !item.isShow) return null
        return items.firstOrNull { t ->
            held[t.ratingKey]?.item?.ratingKey == item.ratingKey ||
                (item.guid?.startsWith("plex://") == true && t.guid == item.guid) || sameTitle(t, item)
        }
    }

    /** [item] (a library's movie or show) as a title of Plex online, when it carries Plex's own guid. */
    fun catalogFor(item: PlexItem): PlexItem? {
        val guid = item.guid?.takeIf { (item.isMovie || item.isShow) && it.startsWith("plex://") } ?: return null
        return PlexItem(
            ratingKey = catalogKey(guid.substringAfterLast('/')), type = item.type, title = item.title, guid = guid,
            year = item.year, guids = item.guids,
        )
    }

    /** Puts a library title on the list: the library has it, which is known without asking. */
    fun addFromLibrary(item: PlexItem) {
        val catalog = catalogFor(item) ?: return
        held[catalog.ratingKey] = Held(item)
        setListed(catalog, true)
    }

    private fun syncServer(s: PlexServer?) {
        val identity = s?.let { "${it.kind} ${it.id} ${it.userId}" }
        if (identity == serverIdentity) return
        serverIdentity = identity
        serverGen++
        held.clear()
        matchFailed = false; matchedAt = null
        if (session == null) found = null
    }

    /** The server in use changed (or went): what the last one had says nothing about this one. */
    fun onServer(s: PlexServer?) {
        syncServer(s)
        if (s == null || !signedIn) return
        match()
        probe()
    }

    private fun needsMatch(): Boolean = items.any { it.ratingKey !in held } || downloadedNotHeld() ||
        // What the library gained or lost without a word to Shelf (Jellyfin sends no live notices).
        matchedAt?.let { now() - it > MATCH_TTL_MS } != false

    /** Seerr has finished one the library did not list yet. */
    private fun downloadedNotHeld(): Boolean = held.any { (key, h) ->
        h.item == null && title(key)?.let(::seerrKey)?.let { told(it)?.info?.status == 5 } == true
    }

    /** Seerr's last answer about a title, a film that was deleted here never "downloaded" by it. */
    private fun told(seerrKey: String): MediaAnswer? = media[seerrKey]?.let { answer ->
        val tmdb = seerrKey.takeIf { it.startsWith("movie:") }?.substringAfter(':')?.toIntOrNull()
        MediaAnswer(afterDelete(answer.info, tmdb?.let(deleted).orEmpty()))
    }

    /** Asks the library in use which of the titles it has. */
    fun match() {
        if (!signedIn) return
        if (matchJob?.isActive == true) {
            matchAgain = true
            return
        }
        matchJob = scope.launch {
            do {
                matchAgain = false
                matchOnce()
            } while (matchAgain)
        }
    }

    private suspend fun matchOnce() {
        val s = server() ?: return
        syncServer(s)
        val gen = serverGen
        val titles = (items + seeds.keys.mapNotNull { title(it) }).distinctBy { it.ratingKey }
            // Jellyfin is matched by IMDb, TMDB and TVDB ids: a thin row without them cannot be asked about yet.
            .filter { !s.isJellyfin || externalIds(it).isNotEmpty() || it.ratingKey in details }
        if (titles.isEmpty()) return
        try {
            val found = client(s).findHeld(s, titles)
            if (gen != serverGen) {
                matchAgain = true
                return
            }
            for (t in titles) {
                val own = found[t.ratingKey]
                // Gone from the library since: what the account said before that is from before it was watched there.
                if (own == null && held[t.ratingKey]?.item != null) online.remove(t.ratingKey)
                held[t.ratingKey] = Held(own)
            }
            matchFailed = false; matchedAt = now()
            Log.i(TAG, "watchlist match on ${s.kind}: ${found.size} of ${titles.size}")
            loadSeen()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No answer is not "not in the library": what was held stays, an earlier "no" is not relied on any more.
            if (gen == serverGen) {
                matchFailed = true
                titles.forEach { t -> if (held[t.ratingKey]?.item == null) held.remove(t.ratingKey) }
            }
            Log.w(TAG, "watchlist match: ${safeError(e)}")
        }
    }

    // ---------------- Seerr ----------------

    var session by mutableStateOf(prefs.seerrSession); private set
    var found by mutableStateOf<FoundSeerr?>(null); private set
    var connecting by mutableStateOf(false); private set
    var seerrError by mutableStateOf<String?>(null); private set
    var autoRequest by mutableStateOf<AutoRequest?>(null); private set
    /** The default quality for movies (false) and shows (true). */
    private val qualities = mutableStateMapOf<Boolean, SeerrQuality>()
    private var infoAt: Long? = null
    /** When the free space for movies (false) and shows (true) was last read as it is ([freshSpace]). */
    private val spaceAt = HashMap<Boolean, Long>()
    /** When a film was last deleted: a page that shows the free space asks for it anew ([freshSpace]). */
    var freedAt by mutableStateOf<Long?>(null); private set
    private var autoAt: Long? = null
    private var autoNoticed = false
    private var probeJob: Job? = null
    /** Seerr's answers by "movie:<tmdb>" / "tv:<tmdb>". */
    private val media = mutableStateMapOf<String, MediaAnswer>()
    private val seerrTitles = mutableStateMapOf<String, SeerrTitle>()

    val link: SeerrLink
        get() = when {
            session != null -> SeerrLink.CONNECTED
            found?.jellyfinSignIn == false -> SeerrLink.FOUND
            else -> SeerrLink.NONE
        }

    /** The host Seerr is (or was found) at, as the screen names it. */
    val host: String get() = (session?.base ?: found?.base)?.let(::hostOf).orEmpty()

    fun quality(show: Boolean): SeerrQuality? = qualities[show]

    /** What to say when Seerr downloads such a title by itself once it is on the list; null when it does not. */
    fun autoRequestFor(show: Boolean): String? = autoRequest?.takeIf { if (show) it.shows else it.movies }?.let(::autoRequestLine)

    val hasInFlight: Boolean by derivedStateOf { media.values.any { inFlight(it.info) } }

    private fun seerrKey(item: PlexItem): String? = item.externalNumber("tmdb")?.let { (if (item.isShow) "tv:" else "movie:") + it }

    /** Looks for Seerr on the media server's host. Nothing but /status and its public settings is asked: no token. */
    fun probe() {
        if (session != null || found != null || !signedIn || probeJob?.isActive == true) return
        val host = server()?.baseUrl?.let(::lanHost) ?: return
        probeJob = scope.launch { look("http://$host:5055") }
    }

    private suspend fun look(base: String): FoundSeerr? = try {
        val version = seerr.version(base)
        val type = seerr.publicSettings(base).mediaServerType
        Log.i(TAG, "seerr: found $version at ${hostOf(base)}")
        FoundSeerr(base, version, type == 2).also { found = it }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun signIn(base: String, token: String): SeerrSession =
        seerr.signIn(base, token).also { session = it; prefs.seerrSession = it; infoAt = null; autoAt = null }

    /**
     * Signs in at [base] with the Plex account. Only ever after a press while the screen named that host (Connect here,
     * Download in [press]): Seerr keeps the token it is given.
     */
    suspend fun connect(base: String): Boolean {
        val token = prefs.plexToken ?: return false
        connecting = true
        seerrError = null
        return try {
            signIn(base, token)
            autoNoticed = false
            loadInfo()
            readInFlight(force = true)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seerr sign-in: ${safeError(e)}")
            seerrError = seerrFailure(hostOf(base), e, signingIn = true)
            false
        } finally {
            connecting = false
        }
    }

    /** Connect on the Seerr screen, to the host it names. */
    fun connectFound() {
        val base = found?.base ?: return
        if (!connecting) scope.launch { connect(base) }
    }

    /** Connect on the Seerr screen, to the typed address. */
    fun connectTo(typed: String) {
        val base = normalizeSeerrAddress(typed)
        if (base == null) { seerrError = "Enter the address of your Seerr"; return }
        if (connecting) return
        connecting = true
        seerrError = null
        scope.launch {
            val answered = look(base)
            connecting = false
            when {
                answered == null -> seerrError = "No Seerr answered at ${base.substringAfter("://")}"
                answered.jellyfinSignIn -> seerrError = "Seerr at ${hostOf(base)} signs in with Jellyfin, which Shelf does not do."
                else -> { prefs.seerrAddress = base; connect(base) }
            }
        }
    }

    fun disconnect() {
        countJobs.values.forEach { it.cancel() }
        countJobs.clear(); counting.clear()
        prefs.seerrSession = null
        session = null; found = null; seerrError = null
        autoRequest = null; qualities.clear(); spaceAt.clear(); infoAt = null; autoAt = null
        media.clear(); seerrTitles.clear(); failed.clear(); readFailed.clear()
        probe()
    }

    /** [block] with the Seerr sign-in, for what is not about downloads (FilmDeletion). */
    suspend fun <T> atSeerr(block: suspend (SeerrSession) -> T): T = withSession(block)

    /** Signed out, or not permitted, both answer 403: sign in once more, try once more, then report. */
    private suspend fun <T> withSession(block: suspend (SeerrSession) -> T): T {
        val s = session ?: throw IOException("not connected")
        return try {
            block(s)
        } catch (e: SeerrException) {
            // Disconnected meanwhile, or connected to another one: that stays so.
            if (e.code != 403 || session?.base != s.base) throw e
            val token = prefs.plexToken ?: throw e
            val fresh = session?.takeIf { it.base == s.base && it.cookie != s.cookie } ?: signIn(s.base, token)
            block(fresh)
        }
    }

    /** Auto-Request as it is: switched in Seerr at any time, so what was read is good for [maxAgeMs] only. */
    private suspend fun readAutoRequest(maxAgeMs: Long = AUTO_TTL_MS) {
        if (session == null || autoAt?.let { now() - it < maxAgeMs } == true) return
        autoAt = now()
        try {
            val auto = withSession { autoRequestOf(seerr.userSettings(it)) }
            if (auto != autoRequest) {
                Log.i(TAG, "seerr: signed in, auto-request movies=${if (auto.movies) "on" else "off"} shows=${if (auto.shows) "on" else "off"}")
            }
            autoRequest = auto
            // Said once by itself, on a Home that shows the list; the title pages and Settings say it all the time.
            if (auto.on && !autoNoticed && onHome) say(autoRequestLine(auto))
            autoNoticed = auto.on && (autoNoticed || onHome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            autoAt = null
            Log.w(TAG, "seerr settings: ${safeError(e)}")
        }
    }

    /** Auto-Request ([force]: read now), and the default quality with its free space, at most every ten minutes. */
    suspend fun loadInfo(force: Boolean = false) {
        if (session == null) return
        readAutoRequest(if (force) 0 else AUTO_TTL_MS)
        if (infoAt?.let { now() - it < INFO_TTL_MS } == true) return
        infoAt = now()
        for (show in listOf(false, true)) if (!readQuality(show)) infoAt = null // asked again the next time
    }

    /** The default quality of movies or shows with its free space; false when Seerr did not answer: what is known stays. */
    private suspend fun readQuality(show: Boolean): Boolean {
        val kind = if (show) "sonarr" else "radarr"
        return try {
            val service = withSession { seerr.services(it, kind) }.let(::requestService) ?: return true
            val detail = withSession { seerr.service(it, kind, service.id) }
            val profile = detail.profiles.firstOrNull { it.id == service.activeProfileId }?.name ?: return true
            qualities[show] = SeerrQuality(profile, detail.rootFolders.firstOrNull { it.path == service.activeDirectory }?.freeSpace)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seerr $kind: ${safeError(e)}")
            false
        }
    }

    /** A page that shows the free space is in front: asks for it when [spaceAsks] says so. Cancelled when the page is not in front any more. */
    suspend fun freshSpace(show: Boolean) {
        if (session == null) return
        val start = now()
        for (wait in spaceAsks(start, spaceAt[show], freedAt)) {
            delay(start + wait - now())
            readQuality(show)
            delay(spaceAgainMs)
            if (readQuality(show)) spaceAt[show] = now()
        }
    }

    fun turnOffAutoRequest() {
        val base = session?.base ?: return
        scope.launch {
            try {
                withSession { s -> seerr.saveUserSettings(s, autoRequestOff(seerr.userSettings(s))) }
                readAutoRequest(maxAgeMs = 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "seerr settings: ${safeError(e)}")
                say(seerrFailure(hostOf(base), e))
            }
        }
    }

    // ---------------- one title at Seerr ----------------

    private val failed = mutableStateMapOf<String, String>()
    private val readFailed = mutableStateMapOf<String, String>()

    private suspend fun readSeerr(show: Boolean, tmdb: Int): SeerrTitle {
        val answer = withSession { if (show) seerr.tv(it, tmdb) else seerr.movie(it, tmdb) }
        val key = (if (show) "tv:" else "movie:") + tmdb
        seerrTitles[key] = answer
        media[key] = MediaAnswer(answer.mediaInfo)
        return answer
    }

    private val looking = HashSet<String>()

    /** A title's page is open (or still waits for an answer): its details, whether the library has it, and what Seerr says. */
    fun lookUp(key: String) {
        val token = prefs.plexToken ?: return
        if (!looking.add(key)) return
        scope.launch {
            try {
                title(key)?.takeIf { heldItem(key) == null && !askedSince(key, SEEN_PAGE_MS) }?.let { t -> launch { if (readSeen(token, t) && onList(key)) persist() } }
                if (stale(details[key])) {
                    loadDetail(token, key)
                    if (onList(key)) persist()
                }
                match() // however fresh the last answer: the library may have gained it since
                if (session == null) {
                    probe()
                    return@launch
                }
                loadInfo()
                readStatus(key)
            } finally {
                looking.remove(key)
            }
        }
    }

    private var flightAt: Long? = null

    /** What Seerr is working on: two requests, whatever the list's length. */
    suspend fun readInFlight(force: Boolean = false) {
        if (session == null || (!force && flightAt?.let { now() - it < FLIGHT_MIN_MS } == true)) return
        flightAt = now()
        try {
            val list = withSession { seerr.media(it, "processing") } + withSession { seerr.media(it, "pending") }
            val busy = list.filter { it.tmdbId != null && it.mediaType != null }.associateBy { "${it.mediaType}:${it.tmdbId}" }
            val gone = media.filter { (key, answer) -> inFlight(answer.info) && key !in busy }.keys.toList()
            for ((key, info) in busy) {
                val before = media[key]?.info
                // The list leaves out what was asked for: kept from the title's own answer.
                media[key] = MediaAnswer(
                    info.copy(
                        requests = info.requests.ifEmpty { before?.requests.orEmpty() },
                        seasons = info.seasons.ifEmpty { before?.seasons.orEmpty() },
                    ),
                )
            }
            Log.i(TAG, "seerr: ${busy.size} in flight")
            for (key in gone) {
                readSeerr(key.startsWith("tv:"), key.substringAfter(':').toInt())
                match()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seerr in flight: ${safeError(e)}")
        }
    }

    // ---------------- download ----------------

    private val counting = mutableStateMapOf<String, Int>()
    private val countJobs = HashMap<String, Job>()
    private val pressedAt = HashMap<String, Long>()
    private val sending = mutableStateMapOf<String, Boolean>()

    fun isCounting(key: String): Boolean = key in counting

    fun downloadState(key: String): DownloadState {
        val t = title(key)
        val seerrKey = t?.let(::seerrKey)
        val answer = seerrKey?.let(::told)
        val more = t?.isShow == true && seerrKey?.let { seerrTitles[it] }?.let { openSeasons(it.seasons, answer?.info).isNotEmpty() } == true
        return downloadState(
            held = held[key]?.let { it.item != null },
            detailed = key in details,
            tmdb = t?.externalNumber("tmdb"),
            countdown = counting[key],
            sending = sending[key] == true,
            // A read that failed matters only while nothing is known of the title.
            failed = failed[key] ?: readFailed[key].takeIf { answer == null },
            link = link,
            media = answer,
            moreSeasons = more,
            deleteOpen = t?.takeIf { it.isMovie }?.externalNumber("tmdb")?.let(deleteOpen) == true,
        )
    }

    /** The hold-OK menu offers Download: the button would, or the answers are still to be read ([prepare]). */
    fun mayDownload(key: String): Boolean {
        val state = downloadState(key)
        if (state == DownloadState.CanAsk || state is DownloadState.Failed) return true
        return state == DownloadState.Checking && link != SeerrLink.NONE && !matchFailed
    }

    /** Reads what a title's page would have: details, the library's answer, Seerr's. For a press with no page open. */
    suspend fun prepare(key: String) {
        val token = prefs.plexToken ?: return
        if (stale(details[key])) loadDetail(token, key)
        match()
        matchJob?.join()
        readStatus(key)
    }

    /** The YouTube video id of a title's trailer, as Seerr names it; "" for none, null while a connected Seerr was not heard about it ([askTrailer]). */
    fun youtubeTrailer(key: String): String? {
        val t = title(key)
        if (session == null || t == null) return ""
        val seerrKey = seerrKey(t) ?: return if (key in details || failedToLoad(key)) "" else null
        seerrTitles[seerrKey]?.let { return youtubeTrailerOf(it.relatedVideos).orEmpty() }
        return if (key in readFailed) "" else null
    }

    /** Seerr did not answer about [key] before; it may now: [youtubeTrailer] waits again. */
    fun forgetFailedRead(key: String) { readFailed.remove(key) }

    /** Asks for what [youtubeTrailer] still waits for: a press on a title whose page did not (all of) it yet. */
    suspend fun askTrailer(key: String) {
        val token = prefs.plexToken ?: return
        if (title(key)?.let(::seerrKey) == null) loadDetail(token, key)
        readStatus(key)
    }

    /** Download or Undo was taken for this title a moment ago: a press now is the second half of a double one. */
    fun justPressed(key: String): Boolean = pressedAt[key]?.let { now() - it < DOUBLE_PRESS_MS } == true

    /**
     * Download was pressed: nothing is sent for [countdownMs], and a second press in that time undoes it. A press right after
     * the last one counts for nothing ([justPressed]): it would undo a Download, or start an undone one again. Held here, so
     * leaving the page does not cancel it. [seasons]: a show's, null for a movie.
     */
    fun press(key: String, seasons: List<Int>? = null) {
        if (sending[key] == true || justPressed(key)) return
        if (key in counting) {
            undo(key)
            return
        }
        // Only where the button says Download: whoever calls, a title on its way is never asked for again.
        downloadState(key).let { if (it != DownloadState.CanAsk && it !is DownloadState.Failed) return }
        // The address the screen named at this press is the one the sign-in may go to.
        val base = session?.base ?: found?.takeIf { !it.jellyfinSignIn }?.base ?: return
        failed.remove(key)
        pressedAt[key] = now()
        counting[key] = ((countdownMs + 999) / 1000).toInt()
        val name = title(key)?.title.orEmpty() + when (seasons?.size) {
            null -> ""
            1 -> ", season ${seasons[0]},"
            else -> ", ${seasons.size} seasons,"
        }
        // The page shows the countdown and Undo; anywhere else this is all that tells of it.
        if (!onScreen(key)) say("$name downloads in ${counted(counting[key] ?: 0, "second")}. Hold OK on it to undo.")
        match() // asked again meanwhile: what the library has got by the end is not requested
        countJobs[key] = scope.launch {
            var left = countdownMs
            while (left > 0) {
                counting[key] = ((left + 999) / 1000).toInt()
                val step = if (left % 1000 == 0L) 1000L else left % 1000
                delay(step)
                left -= step
            }
            if (title(key)?.takeIf { it.isMovie }?.externalNumber("tmdb")?.let(deleteOpen) == true) {
                counting.remove(key)
                return@launch // its page says so
            }
            if (held[key]?.item != null) {
                counting.remove(key)
                say("${title(key)?.title.orEmpty()} is in your library already")
                return@launch
            }
            // Sending before counting ends: between the two no press may start a second request.
            sending[key] = true
            counting.remove(key)
            try {
                send(key, seasons, base)
            } finally {
                sending.remove(key)
            }
        }
    }

    /** Stops the countdown. False: there is none any more, the request went out. */
    fun undo(key: String): Boolean {
        if (sending[key] == true || key !in counting) return false
        countJobs.remove(key)?.cancel()
        counting.remove(key)
        pressedAt[key] = now()
        return true
    }

    private fun fail(key: String, title: String, message: String) {
        failed[key] = message
        if (!onScreen(key)) say("$title: $message")
    }

    /**
     * Film [tmdb] was deleted by Shelf: Seerr's row can still be the one from before that ([blocksRequest]), and a request then
     * fetches nothing. So the row is read now, and an old one set to "unknown". Only in the path of a press on Download, right
     * before its request. A row of a new download is believed and left alone. False: no request, and why is said.
     */
    private suspend fun freeRow(key: String, title: String, tmdb: Int): Boolean {
        val gone = deleted(tmdb)
        if (gone.isEmpty()) return true
        var stuck = false
        try {
            // One sign-in for both: a row's number means something at one Seerr only.
            val row = withSession { s ->
                stuck = false
                val info = seerr.movie(s, tmdb).mediaInfo
                if (info == null || !blocksRequest(info, gone)) return@withSession info
                stuck = true
                val id = info.id?.takeIf { info.tmdbId == tmdb && info.mediaType == "movie" } ?: throw IOException("a row of another title")
                Log.i(TAG, "seerr: row of a deleted film says ${info.status}, set to unknown")
                if (seerr.forgetRow(s, id).status != 1) throw SeerrException(500, null)
                info.copy(status = 1, serviceId = null, externalServiceId = null)
            }
            media["movie:$tmdb"] = MediaAnswer(row)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seerr row tmdb=$tmdb: ${safeError(e)}")
            fail(key, title, if (stuck) rowStuckLine(host, e) else seerrFailure(host, e))
            return false
        }
        val state = seerrState(told("movie:$tmdb")?.info, moreSeasons = false)
        if (state == DownloadState.CanAsk || state is DownloadState.Failed) return true
        // Asked for by somebody else meanwhile: a title on its way is not asked for again.
        if (!onScreen(key)) say(if (state == DownloadState.Blocked) "$title is on Seerr's blocklist" else "$title was requested already")
        return false
    }

    private suspend fun send(key: String, seasons: List<Int>?, base: String) {
        val t = title(key) ?: return
        val tmdb = t.externalNumber("tmdb") ?: return fail(key, t.title, "Seerr has no id for this title.")
        val type = if (t.isShow) "tv" else "movie"
        var signingIn = false
        try {
            if (session == null) {
                signingIn = true
                signIn(base, prefs.plexToken ?: return)
                signingIn = false
                scope.launch { loadInfo() }
            }
            // Read for every request: without this answer it could be taken and never sent on.
            val to = requestServer(withSession { seerr.services(it, if (t.isShow) "sonarr" else "radarr") })
            if (to == RequestServer.Undecided) return fail(key, t.title, undecidedLine(t.isShow))
            if (t.isMovie && !freeRow(key, t.title, tmdb)) return
            val answer = withSession { seerr.request(it, t.isShow, tmdb, seasons, t.externalNumber("tvdb"), (to as? RequestServer.Only)?.id) }
            Log.i(TAG, "seerr request $type tmdb=$tmdb: ${answer.code}")
            readFailed.remove(key)
            val mediaKey = "$type:$tmdb"
            val before = told(mediaKey)?.info
            val asked = SeerrRequestInfo(status = answer.status ?: 2, seasons = seasons.orEmpty().map { SeerrSeasonStatus(it) })
            val requested = SeerrMediaInfo(
                tmdbId = tmdb, mediaType = type, status = if (answer.status == 1) 2 else 3,
                requests = before?.requests.orEmpty() + asked, seasons = before?.seasons.orEmpty(),
            )
            // Nothing left to request, or the request closed as it came: Seerr's own view says why.
            suspend fun nothingFetched(otherwise: String) {
                readSeerr(t.isShow, tmdb)
                val state = seerrState(told(mediaKey)?.info, moreSeasons = false)
                if (state == DownloadState.CanAsk) fail(key, t.title, otherwise)
                else if (state == DownloadState.Downloaded && !onScreen(key)) say("Seerr has ${t.title} as downloaded already")
            }
            if (answer.status == REQUEST_COMPLETED && answer.code != 409) return nothingFetched(CLOSED_REQUEST)
            when (answer.code) {
                202 -> nothingFetched(seerrWords(answer.message) ?: "Seerr had nothing left to request.")
                // A request from before the title was deleted keeps Seerr from a new one, and fetches nothing.
                409 -> if (before?.status == 7 && readSeerr(t.isShow, tmdb).let { told(mediaKey)?.info?.status == 7 }) fail(key, t.title, OLD_REQUEST)
                else media[mediaKey] = MediaAnswer(requested)
                // Made now: it is on its way (as one asked for before, above). Seerr's next answer refines it.
                else -> media[mediaKey] = MediaAnswer(requested)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seerr request $type tmdb=$tmdb: ${safeError(e)}")
            fail(key, t.title, seerrFailure(hostOf(base), e, signingIn))
        }
    }

    /** What Seerr says about the title now, for a press that comes before any page asked (the hold-OK menu). */
    suspend fun readStatus(key: String) {
        val t = title(key) ?: return
        val tmdb = t.externalNumber("tmdb") ?: return
        if (session == null) return
        try {
            readSeerr(t.isShow, tmdb)
            readFailed.remove(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seerr title tmdb=$tmdb: ${safeError(e)}")
            readFailed[key] = session?.base?.let { seerrFailure(hostOf(it), e) } ?: "Seerr did not answer."
        }
    }

    /**
     * A show's seasons to ask about, after signing in if need be (the press that asked named the host). Null: it could not
     * be read, said on the page or in a notice.
     */
    suspend fun seasonsFor(key: String): List<SeasonChoice>? {
        val t = title(key) ?: return null
        val tmdb = t.externalNumber("tmdb") ?: return null
        val base = session?.base ?: found?.takeIf { !it.jellyfinSignIn }?.base ?: return null
        failed.remove(key)
        var signingIn = false
        return try {
            if (session == null) {
                signingIn = true
                signIn(base, prefs.plexToken ?: return null)
                signingIn = false
                scope.launch { loadInfo() }
            }
            val answer = seerrTitles["tv:$tmdb"] ?: readSeerr(true, tmdb)
            readFailed.remove(key)
            seasonChoices(answer.seasons, media["tv:$tmdb"]?.info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seerr seasons tmdb=$tmdb: ${safeError(e)}")
            fail(key, t.title, seerrFailure(hostOf(base), e, signingIn))
            null
        }
    }

    // ---------------- sign-out ----------------

    /**
     * The Plex account went or changed: its list, the file, its Seerr sign-in and everything on its way go with it. Call
     * after the new token (or none) is in Prefs.
     */
    fun reset() {
        job.cancel()
        job = SupervisorJob(parent.coroutineContext[Job])
        scope = CoroutineScope(parent.coroutineContext + job)
        cache.clear()
        prefs.seerrSession = null
        signedIn = prefs.plexToken != null
        rows = emptyList(); intents = emptyMap(); details.clear(); seeds.clear(); detailFailed.clear()
        online.clear(); seenFailedAt = null
        loaded = false; unreachable = false; signInAgain = false
        etag = null; lastRead = null; errors = 0; readAgain = false; matchAgain = false
        writing.clear(); looking.clear(); held.clear(); matchFailed = false; serverIdentity = null; serverGen++
        session = null; found = null; connecting = false; seerrError = null; autoRequest = null
        qualities.clear(); spaceAt.clear(); freedAt = null; infoAt = null; autoAt = null; flightAt = null; autoNoticed = false; matchedAt = null
        media.clear(); seerrTitles.clear(); failed.clear(); readFailed.clear()
        countJobs.clear(); counting.clear(); pressedAt.clear(); sending.clear()
    }

    companion object {
        private const val TAG = "Shelf"
        const val COUNTDOWN_MS = 5_000L
        private const val THROTTLE_MS = 15_000L
        private const val POLL_MS = 60_000L
        private const val POLL_MAX_MS = 600_000L
        private const val POLL_LEAST_MS = 1_000L
        private const val SAVE_AFTER_MS = 300L
        private const val DETAILS_AT_ONCE = 3
        private const val DETAIL_TTL_MS = 7 * 24 * 3_600_000L
        private const val INFO_TTL_MS = 600_000L
        private const val AUTO_TTL_MS = 60_000L
        private const val MATCH_TTL_MS = 300_000L
        private const val FLIGHT_MIN_MS = 10_000L
        /** A page asks for the watched mark each time it opens, not each time it looks for something else. */
        private const val SEEN_PAGE_MS = 60_000L
        private const val SEEN_RETRY_MS = 600_000L
    }
}
