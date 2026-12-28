package dev.shelf.tv.ui

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.shelf.tv.apps.AppsRepo
import dev.shelf.tv.apps.TvApp
import dev.shelf.tv.apps.keptPins
import dev.shelf.tv.apps.movedPin
import dev.shelf.tv.apps.toggledPin
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.plex.catalogImageUrl
import dev.shelf.tv.plex.isCatalog
import dev.shelf.tv.plex.isCatalogKey
import dev.shelf.tv.seerr.SeerrClient
import dev.shelf.tv.jellyfin.JellyfinClient
import dev.shelf.tv.server.Discovery
import dev.shelf.tv.server.DiscoveryChoice
import dev.shelf.tv.server.FoundServer
import dev.shelf.tv.server.HidingClient
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.ServerKind
import dev.shelf.tv.server.StreamSelection
import dev.shelf.tv.server.discoveryChoice
import dev.shelf.tv.server.externalIds
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.needsPlexForSurround
import dev.shelf.tv.server.safeError
import dev.shelf.tv.server.sameAddress
import dev.shelf.tv.server.sameCodecName
import dev.shelf.tv.server.sameEpisode
import dev.shelf.tv.server.sameTitle
import dev.shelf.tv.server.selectionChange
import dev.shelf.tv.server.selectionOf
import dev.shelf.tv.server.selectionRestore
import dev.shelf.tv.server.twinCandidates
import dev.shelf.tv.server.twinMediaIndex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Screen {
    data object Home : Screen
    data class Detail(val ratingKey: String) : Screen
    data object Login : Screen
    data object Settings : Screen
    data object ManageApps : Screen
    data object Search : Screen
    /** The servers found on the LAN, and the way to the other kind's sign-in (first run, Settings). */
    data object ServerPick : Screen
    data object JellyfinLogin : Screen
    /** A trailer with sound, over the backdrop that plays it or in YouTube's player (see [ShelfViewModel.trailer]). */
    data object Trailer : Screen
    /** The connection to Seerr (Settings, Watchlist). */
    data object Seerr : Screen
    data class Player(val ratingKey: String, val fromStart: Boolean = false) : Screen
}

sealed interface PlexState {
    data object Unknown : PlexState
    data object SignedOut : PlexState
    data class Linking(val code: String) : PlexState
    data object Connecting : PlexState
    data class Ready(val server: PlexServer) : PlexState
    data class Error(val message: String) : PlexState
}

/** What [query] found: in the library, and online beyond it. */
class SearchResults(val query: String, val library: List<PlexItem>, val online: List<PlexItem>, /** Everything asked did answer. */ val whole: Boolean = true)

/** The Jellyfin sign-in screen's steps. */
sealed interface JellyfinSignIn {
    /** The address field; [error] says why the last address did not answer. */
    data class Address(val error: String? = null) : JellyfinSignIn
    data object Checking : JellyfinSignIn
    /**
     * A server answered at [baseUrl]: Quick Connect's [code] to approve in another Jellyfin app (null while it is asked
     * for, or when the server has Quick Connect off: [quickConnect]), and user name and password beside it.
     */
    data class Server(val baseUrl: String, val name: String, val quickConnect: Boolean, val code: String? = null, val error: String? = null) : JellyfinSignIn
    data object SigningIn : JellyfinSignIn
}


/** Hold-OK menu entry. */
data class MenuAction(val label: String, val run: () -> Unit)

/** A line said at the bottom of the screen for a moment; [id] tells two of the same words apart. */
data class Notice(val id: Int, val text: String)

/**
 * The trailer playing with sound: [key] the Watchlist key it was opened for, [item] the title whose page belongs to it
 * (the library's item when it is held). [fromPage]: Back goes to that page; [hops]: Left and Right go along the list;
 * [attempt]: raised when a failed trailer is tried once more. [url] is Plex's; null for the YouTube video [youtube], which
 * YouTube's own player shows (YoutubeTrailer).
 */
class TrailerShow(
    val key: String, val item: PlexItem, val url: String?, val fromPage: Boolean, val hops: Boolean, val attempt: Int = 0,
    val youtube: String? = null,
) {
    /** OK and play/pause. */
    var paused by mutableStateOf(false)
    /** The player's position, 0 to 1. */
    var progress by androidx.compose.runtime.mutableFloatStateOf(0f)
    /** A later title of the list has a trailer to go on to. */
    var next by mutableStateOf(false)
}

/** What the Seerr polling depends on. */
private data class SeerrWatch(val foreground: Boolean, val screen: Screen, val busy: Boolean, val connected: Boolean)

class ShelfViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val plex = PlexClient(prefs.clientId)
    val jellyfin = JellyfinClient(prefs.clientId, dev.shelf.tv.BuildConfig.VERSION_NAME, android.os.Build.MODEL ?: "Android TV")

    /** The films Shelf had deleted, until the library has noticed. */
    val deletedFilms = DeletedFilms(prefs)
    /** The deletes nobody knows the end of yet. */
    private val openDeletes = OpenDeletes(prefs)
    /** What the server was told of playback, and what it is still owed (see [PlaybackReports]). */
    private val reports = PlaybackReports(
        viewModelScope, dev.shelf.tv.data.ListFile(app.filesDir, "reports.json", PlaybackReport.serializer()),
        account = { prefs.plexToken }, jellyfinUser = { prefs.jellyfin?.userId },
    )
    private val shownPlex = OwedClient(HidingClient(plex, ::hides), reports)
    private val shownJellyfin = OwedClient(HidingClient(jellyfin, ::hides), reports)

    /** Called for every title a server lists (also off the main thread). */
    private fun hides(s: PlexServer, item: PlexItem): Boolean {
        if (deletedFilms.of(s, item) == null) return false
        deletion.seen(s, item)
        return true
    }

    /**
     * The client of [s]'s kind: every library, art and playback call goes through it (see MediaClient). It leaves out deleted
     * films, and knows of every title where it was left.
     */
    fun clientFor(s: PlexServer): MediaClient = if (s.isJellyfin) shownJellyfin else shownPlex

    val apps = AppsRepo(app)
    private val plexCache = dev.shelf.tv.data.HomeCache(app, ServerKind.PLEX)
    private val jellyfinCache = dev.shelf.tv.data.HomeCache(app, ServerKind.JELLYFIN)
    private fun cacheFor(kind: String) = if (kind == ServerKind.JELLYFIN) jellyfinCache else plexCache
    /** The active server kind's Home snapshot. */
    private val cache get() = cacheFor(prefs.activeBackend)

    var notice by mutableStateOf<Notice?>(null); private set
    private var notices = 0
    fun say(text: String) { notice = Notice(++notices, text) }

    private val watchlistCache = dev.shelf.tv.data.WatchlistCache(app.filesDir)
    private val seerr = SeerrClient()
    /** The Plex Watchlist, its downloads through Seerr, and all their state. */
    val watchlist = WatchlistStore(
        viewModelScope, prefs, plex, seerr, watchlistCache,
        server = { server }, client = { clientFor(it) },
        onScreen = { key -> screen == Screen.Detail(key) },
        say = ::say,
        now = { android.os.SystemClock.elapsedRealtime() },
        deleted = deletedFilms::recordsOf, deleteOpen = openDeletes::has,
    )
    /** Deletes a film: the record first, then Seerr's delete, then what is true. */
    private val deletion = FilmDeletion(
        viewModelScope, prefs, plex, seerr, watchlist, deletedFilms, openDeletes,
        client = { if (it.isJellyfin) jellyfin else plex },
        owed = { s, key -> reports.ready(); reports.owedFor(s, key) != null },
        onBack = ::filmIsBack,
        onSettled = ::deleteSettled,
    )

    /** The active server kind has a sign-in: the Plex account's token, or a Jellyfin login. */
    private fun signedIn(): Boolean = if (prefs.activeBackend == ServerKind.JELLYFIN) prefs.jellyfin != null else prefs.plexToken != null

    // navigation: simple back stack
    val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen: Screen get() = stack.last()
    /** Opens [s]; the one already on top is not opened again (a double OK before it took the focus: Back would need two presses). */
    fun push(s: Screen) {
        if (screen == s) return
        headerRoom.clear()
        stack.add(s)
        enterNew(s)
    }

    /**
     * Focus for a screen opened anew (Back into one keeps its place). Search starts on Speak, an online title's page on its
     * trailer, not on the button they were left on: a second quick OK on a poster must reach neither Download nor Remove.
     */
    private fun enterNew(s: Screen) {
        if (s == Screen.Search || s == Screen.Seerr || (s is Screen.Detail && isCatalogKey(s.ratingKey))) focus.forget(s.toString())
        focus.enter(s)
    }
    fun back(): Boolean = if (stack.size > 1) {
        stack.removeAt(stack.lastIndex); focus.enter(screen); true
    } else false
    fun goHome() {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        focus.enter(screen)
    }
    /** [s] in place of the top screen (Back skips the one replaced). Entered like a pushed one: its default tile takes focus. */
    private fun replaceTop(s: Screen) { stack[stack.lastIndex] = s; enterNew(s) }

    var plexState by mutableStateOf<PlexState>(PlexState.Unknown); private set
    var servers by mutableStateOf<List<PlexServer>>(emptyList()); private set
    var continueWatching by mutableStateOf<List<PlexItem>>(emptyList()); private set
    var recent by mutableStateOf<List<LibraryShelf>>(emptyList()); private set
    var sections by mutableStateOf<List<PlexSection>>(emptyList()); private set

    var installed by mutableStateOf<List<TvApp>>(emptyList()); private set
    var pinned by mutableStateOf<List<TvApp>>(emptyList()); private set

    /** Root tab: 0 = Home, 1 = Movies, 2 = TV Shows. */
    var tab by mutableStateOf(0)

    /** Bumped when Home is pressed while already home: scroll back to the top. */
    var homeReset by mutableStateOf(0)

    /** Library grids cached per "type|sort" so tab switches are instant. */
    val libraryCache = androidx.compose.runtime.mutableStateMapOf<String, List<PlexItem>>()

    /** Remembers the last focused tile per screen so Back lands where you left. */
    val focus = FocusMemory()

    /**
     * The height of what stands over a title page's buttons, by its key, until another screen opens. The page that takes a
     * deleted film's place often says less there, and its buttons stay where they were all the same ([filmGone]).
     */
    val headerRoom = HashMap<String, Int>()

    /** Bumped after a refresh that changed the content, so open screens can reload their data. */
    var dataVersion by mutableStateOf(0); private set

    /** Bumped when the server answers again after a failure and by every connect: a list or page that failed to load loads again on it. */
    var serverBack by androidx.compose.runtime.mutableIntStateOf(0); private set

    /** How the server shown answers, and since when: what Home and Settings say of it (see HomeRules.kt). */
    var health by mutableStateOf(HomeHealth()); private set

    /** True while the player is leaving towards Home (Home is drawn underneath). */
    var playerExiting by mutableStateOf(false)

    /** Set when the player already revealed Home: the layer then leaves without a fade. */
    var playerFolded = false

    /** Bumped when the player returns to Home: Up Next jumps back to its first card. */
    var upNextToStart by mutableStateOf(0)

    /** Extra zoom on Home while it settles in after the player (1 = none). */
    var homeZoom by androidx.compose.runtime.mutableFloatStateOf(1f)

    /**
     * The player is left on [item] at [atMs], towards Home ([toHome]) or the page it was opened from: Up Next shows now what the
     * refresh after the final report will bring (see [upNextAfterPlaying]), and Home's place goes along from the episode the
     * player was opened on to the one it was left on. [finished] (PlayerRules.finished): the title is about to leave the row, so
     * it is not brought to the front; the focus goes on when the refresh takes its card away ([focusAfterChange]).
     * [reported]: the server was told of this position already.
     */
    fun leftInUpNext(item: PlexItem, atMs: Long, finished: Boolean, toHome: Boolean, reported: Boolean) {
        val card = upNextCard(continueWatching, item) ?: return
        if (finished) {
            if (toHome) { finishedKey = card.ratingKey; finishedAt = android.os.SystemClock.uptimeMillis() }
            return
        }
        if (!reported) untold = LeftAt(item, atMs)
        val home = Screen.Home.toString()
        val on = continueWatching.firstOrNull { "cw" + it.ratingKey == focus.place(home) }
        if (on != null && showOf(on) != null && showOf(on) == showOf(item)) focus.remember(home, "cw" + item.ratingKey)
        continueWatching = upNextAfterPlaying(continueWatching, item, atMs, manyOfAShow = server?.isJellyfin == true)
        upNextToStart++
    }

    /** Where the player was left, until the server knows it: an answer from before that is brought up to it ([refreshServer]). */
    private class LeftAt(val item: PlexItem, val atMs: Long)
    private var untold: LeftAt? = null

    /** The server took the final report of [ratingKey]: what it says of Up Next from now on is right. */
    private fun told(ratingKey: String) {
        if (untold?.item?.ratingKey == ratingKey && server?.let { reports.owedFor(it, ratingKey) } == null) untold = null
    }

    /** The show the player played last. Its tile in Up Next is followed from episode to episode, until the person marks something themselves. */
    var watchedShow: String? = null; private set

    /** The Up Next title just watched to its end, for the refresh that follows the stop (it comes within seconds). */
    fun finishedUpNextTile(): String? = finishedKey?.takeIf { android.os.SystemClock.uptimeMillis() - finishedAt < 20_000 }
    private var finishedKey: String? = null
    private var finishedAt = 0L

    /** Bumped when HOME is pressed with the player on top: it leaves through its own exit, then calls [goHomeFresh]. */
    var playerHomeRequests by androidx.compose.runtime.mutableIntStateOf(0); private set

    /** HOME with the player on top: true if the player took it (it leaves via exit()); false = caller goes home itself. */
    fun requestHomeFromPlayer(): Boolean {
        if (screen !is Screen.Player) return false
        playerHomeRequests++
        return true
    }

    /** Where HOME ends: Home tab, top of Home, first Up Next card focused, menu closed. */
    fun goHomeFresh() {
        menuFor = null
        dropTrailer()
        tab = 0
        goHome()
        homeReset++
        focus.pending = FocusMemory.DEFAULT
        continueWatching.firstOrNull()?.let { spotlight = it }
        watchlist.refresh(force = true) // what was just added on the phone need not wait for the next read
    }

    // playable() prefetch: focus dwelling on a title warms the metadata the player waits for.
    private class PrefetchedPlayable(val at: Long, val version: Int, val result: kotlinx.coroutines.Deferred<PlexItem?>)
    private val playableCache = HashMap<String, PrefetchedPlayable>()
    private val playableTtlMs = 60_000L

    private fun PrefetchedPlayable.fresh() =
        android.os.SystemClock.elapsedRealtime() - at <= playableTtlMs && version == dataVersion

    /** Starts fetching [item]'s playback metadata (movies/episodes only); [playable] picks it up while fresh. */
    fun prefetchPlayable(item: PlexItem) {
        if (item.isCatalog || (!item.isMovie && !item.isEpisode) || isDeleted(item)) return
        val s = server ?: return
        playableCache.entries.removeAll { !it.value.fresh() }
        if (playableCache.containsKey(item.ratingKey)) return
        if (playableCache.size >= 4) playableCache.entries.minByOrNull { it.value.at }?.let { playableCache.remove(it.key) }
        playableCache[item.ratingKey] = PrefetchedPlayable(
            android.os.SystemClock.elapsedRealtime(), dataVersion,
            viewModelScope.async { runCatchingIo { clientFor(s).playable(s, item.ratingKey) } },
        )
    }

    /**
     * With "7.1 from Plex" on: [item]'s copy on Plex is looked up ahead (a title page, the next episode), once its prefetched
     * metadata says it has a track for it, so Play rarely waits for the lookup (the player waits a few seconds at most).
     */
    fun prefetchPlexTwin(item: PlexItem) {
        val s = server ?: return
        if (!s.isJellyfin || !prefs.surroundFromPlex || prefs.plexToken == null || twins.containsKey(item.ratingKey)) return
        val pending = playableCache[item.ratingKey]?.takeIf { p -> p.fresh() }?.result ?: return
        viewModelScope.launch { pending.await()?.takeIf { p -> wantsPlexTwin(p) }?.let { p -> plexTwin(p) } }
    }

    /** True while a fresh prefetch of [ratingKey] is waiting for [playable] (the player's start timing logs it). */
    fun hasPrefetched(ratingKey: String): Boolean = playableCache[ratingKey]?.fresh() == true

    /**
     * Metadata for playback. A fresh prefetch is used once (never a stale viewOffset: entries die after a minute, on
     * every refresh that changed something, and the title's own on its playback report); otherwise a plain fetch.
     */
    suspend fun playable(ratingKey: String): PlexItem? {
        val s = server ?: return null
        val hit = playableCache.remove(ratingKey)
        val item = (if (hit != null && hit.fresh()) hit.result.await() else null) ?: clientFor(s).playable(s, ratingKey)
        return item?.let { i -> withOwed(i, reports.owedFor(s, ratingKey)) } // a position the server has yet to be told counts too
    }

    // ---------------- playback engine and preload ----------------
    @Volatile private var engine: PlayEngine? = null

    /** The player factory and preloader, built on first use (and again when Tunneled Playback or TrueHD Passthrough changes, which its parts depend on). */
    @Synchronized
    fun playEngine(): PlayEngine {
        engine?.takeIf { it.tunneling == prefs.tunneling && it.trueHd == prefs.trueHdPassthrough }?.let { return it }
        // The old engine's preload manager belongs to the main thread (Media3 checks it), and the first caller after a
        // setting change can be preload's worker thread: releasing there crashed Shelf (TV, 2026-12-11).
        engine?.let { old ->
            val main = android.os.Looper.getMainLooper()
            if (android.os.Looper.myLooper() == main) old.release() else android.os.Handler(main).post { old.release() }
        }
        return PlayEngine(getApplication(), prefs, prefs.tunneling, prefs.trueHdPassthrough).also { engine = it }
    }

    /** False between the Activity's stop and start (screensaver, standby, another app): nothing preloads then. */
    var foreground by mutableStateOf(true); private set

    fun onForeground(on: Boolean) {
        val woke = on && !foreground
        foreground = on
        if (!on) {
            engine?.drop()
            closeTrailer() // HOME, standby, another app: its sound ends with it
        } else {
            viewModelScope.launch { dev.shelf.tv.data.DebugProps.refresh() }
            watchlist.refresh(force = true) // what was added on the phone meanwhile is there at once
            if (woke) askAfterWake()
        }
    }

    /**
     * Preloads what Play on [target] (the movie, or the episode a show's Play picks) would start, for the title page
     * [owner]. Direct play only. Returns quietly when it can't: Play then simply starts the normal way.
     */
    suspend fun preloadPlay(owner: String, target: PlexItem) = preload(owner, target) { screen == Screen.Detail(owner) }

    /** True while [ratingKey]'s preload is held: a page whose Play target it is adopts it at once (see [preloadPlay]). */
    fun holdsPreload(ratingKey: String): Boolean = engine?.holds(ratingKey) == true

    /** Same, for the Home tile focus rests on: what OK (or Play, on a page whose target is this item) would start. Shows and seasons have none. */
    private suspend fun preloadHome(target: PlexItem) {
        if (target.isCatalog || (!target.isMovie && !target.isEpisode)) return
        preload(HOME_PRELOAD, target) { screen == Screen.Home }
    }

    private suspend fun preload(owner: String, target: PlexItem, stillWanted: () -> Boolean) {
        val s = server ?: return
        if (!prefs.preload || (prefs.playWithPlexApp && !s.isJellyfin) || !foreground || !stillWanted()) return
        // Same metadata (not consumed) and same start the player will use: it takes the prefetch afterwards.
        prefetchPlayable(target)
        val item = playableCache[target.ratingKey]?.takeIf { it.fresh() }?.result?.await() ?: return
        val part = item.media.firstOrNull()?.parts?.firstOrNull() ?: return
        val mediaItem = directMediaItem(clientFor(s), s, part)
        val e = withContext(Dispatchers.Default) { playEngine() } // the first build probes the codecs: not on the main thread
        if (!stillWanted() || !foreground) return // moved on meanwhile
        e.preload(owner, item, mediaItem, item.viewOffset ?: 0L)
    }

    /** Rows rise in one after another at power-on / wake; bumped to replay. */
    var introKey by mutableStateOf(1)
    var introPlaying by mutableStateOf(true)

    /** Hold-OK menu target; null = closed. Open it with [openMenu]. */
    var menuFor by mutableStateOf<PlexItem?>(null)
    /** Choices the menu's card shows instead of the item's actions (a show's seasons); and a count of its openings. */
    var menuChoices: List<MenuAction>? = null
        private set
    /** What those choices answer, said over them; null: they speak for themselves. */
    var menuQuestion: String? = null
        private set
    var menuSeq by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    /** What a plain OK does on the tile the menu came from: plays it (true) or opens its page. The menu never repeats it. */
    private var menuOkPlays = false

    fun openMenu(item: PlexItem, okPlays: Boolean) {
        menuOkPlays = okPlays
        menuChoices = null
        menuQuestion = null
        if (item.isCatalog) watchlist.seed(item)
        // A card with nothing in it could take no focus: it is not opened.
        if (menuActions(item).isEmpty()) return
        menuSeq++
        menuFor = item
    }

    private var menuRunAt = 0L

    fun runFromMenu(action: MenuAction) {
        menuRunAt = android.os.SystemClock.uptimeMillis()
        action.run()
    }

    /** An OK this soon after a menu entry's is the second half of a double one: it must not press what has the focus now. */
    fun justAfterMenu(): Boolean = menuFor == null && android.os.SystemClock.uptimeMillis() - menuRunAt < DOUBLE_PRESS_MS

    private fun openChoices(item: PlexItem, choices: List<MenuAction>, question: String? = null) {
        menuChoices = choices
        menuQuestion = question
        menuSeq++
        menuFor = item
    }

    // Kept by the server's own keys: all of these go with the server (forgetServer). "None" holds for a day (stillKnown).
    /** clearLogo path per title owner. */
    private val logos = androidx.compose.runtime.mutableStateMapOf<String, Looked<String>>()
    /** IMDb score per title owner. */
    private val imdbScores = androidx.compose.runtime.mutableStateMapOf<String, Looked<Double>>()
    /** An episode's own IMDb score per episode ratingKey. */
    private val episodeScores = androidx.compose.runtime.mutableStateMapOf<String, Looked<Double>>()
    /** Title owners being looked up now. */
    private val logoRequests = HashSet<String>()

    /** Muted background trailer currently playing (direct URL), if any. */
    var ambientTrailer by mutableStateOf<String?>(null)
    /** Trailer URL per title owner. A URL holds the server's address and token. */
    private val trailerCache = androidx.compose.runtime.mutableStateMapOf<String, Looked<String>>()

    private var socket: okhttp3.WebSocket? = null
    private var socketServerId: String? = null
    private var socketUrl: String? = null
    /** The socket was down: what changed meanwhile was not told, so Home is read once it is up again. */
    private var socketMissed = false
    /** The library changed while Shelf was not in use. */
    private var changedWhileAway = false
    private var liveRefreshJob: Job? = null
    private var refreshJob: Job? = null

    /** The item whose art currently fills the background. */
    var spotlight by mutableStateOf<PlexItem?>(null)

    /** The last tile of Home with a title that had the focus: from an app or a pill Home still shows that title. */
    private var homeTile: String? = null

    /** The focus is on [tile] of Home, which stands for [item]. */
    fun onHomeTile(tile: String, item: PlexItem) { homeTile = tile; spotlight = item }

    /** The title of a tile of Home as its row has it now; null: the tile has none, or is gone. */
    private fun titleOfTile(tile: String): PlexItem? =
        continueWatching.firstOrNull { "cw" + it.ratingKey == tile }
            ?: (if (watchlist.visible) watchlist.items.firstOrNull { watchlistTile(it.ratingKey) == tile } else null)
                // Found in the library while the hero shows it: the same film, it does not come in anew for that.
                ?.let { if (it.ratingKey == spotlight?.ratingKey) it else watchlist.heldItem(it.ratingKey) ?: it }
            ?: recent.firstNotNullOfOrNull { shelf -> shelf.items.firstOrNull { "r" + shelf.section.key + it.ratingKey == tile } }

    /**
     * The hero shows a title of Home whenever Home is in front, or about to be under the player that leaves (see [homeHero]).
     * [landing]: Home is on its way to its first tile, whatever tile it was left on.
     */
    fun showHomeTitle(landing: Boolean = false) {
        val first = continueWatching.firstOrNull() ?: recent.firstOrNull()?.items?.firstOrNull() ?: watchlist.items.firstOrNull()?.takeIf { watchlist.visible }
        val wanted = homeHero(if (landing) null else focus.place(Screen.Home.toString()), homeTile, first, ::titleOfTile)
        val next = heroAfter((screen == Screen.Home || playerExiting) && tab == 0, spotlight, wanted)
        if (next !== spotlight) spotlight = next
    }

    val server: PlexServer? get() = (plexState as? PlexState.Ready)?.server

    private var loadedOnce by mutableStateOf(false)

    /**
     * True from creation until the cached Home was read off the main thread and applied (or
     * found unusable); MainActivity holds the first frame while this is set.
     */
    var restoringSnapshot = false; private set

    /** What home.json currently holds, so an unchanged refresh doesn't rewrite it. */
    private var savedSnapshot: dev.shelf.tv.data.HomeSnapshot? = null
    /** One file job after another: an older Home is never written over a newer one. */
    private val saver = Dispatchers.IO.limitedParallelism(1)

    /** True once we know whether there is anything to continue watching. */
    val contentSettled: Boolean
        get() = when (plexState) {
            is PlexState.Ready -> loadedOnce
            PlexState.Connecting, PlexState.Unknown -> false
            else -> true
        }

    private var linkJob: Job? = null
    private var connectJob: Job? = null
    /** elapsedRealtime of the last refresh and of the last lookup of the server (the wall clock jumps when the TV gets its time). */
    private var lastRefresh = NEVER
    private var lastLookup = NEVER

    // ---------------- apps ----------------

    fun loadApps() {
        viewModelScope.launch {
            val saved = prefs.pinnedApps
            // At a start the pinned ones come first: the scan of every installed app takes a while, and only Choose Apps needs it.
            if (saved != null && installed.isEmpty() && pinned.isEmpty()) {
                val first = withContext(Dispatchers.IO) { runCatching { apps.appsFor(saved) }.getOrNull() }
                if (first != null && installed.isEmpty()) showPins(first)
            }
            val list = withContext(Dispatchers.IO) { runCatching { apps.installedApps() }.getOrNull() } ?: return@launch
            applyApps(list)
        }
    }

    private fun applyApps(list: List<TvApp>) {
        installed = list
        val saved = prefs.pinnedApps
        val kept = saved?.let { keptPins(it, AppsRepo.uninstalled) } ?: defaultPins()
        if (kept != saved) prefs.pinnedApps = kept
        showPins(list)
    }

    /** The pins as tiles, those found among [tiles]; one that is not there right now stays in the saved order (AppPins.kt). */
    private fun showPins(tiles: List<TvApp>) {
        val byPkg = tiles.associateBy { it.packageName }
        pinned = prefs.pinnedApps.orEmpty().mapNotNull { byPkg[it] }
    }

    private fun defaultPins(): List<String> {
        val pkgs = installed.map { it.packageName }
        val preferred = AppsRepo.PREFERRED.filter { it in pkgs }
        val rest = pkgs.filter {
            it !in preferred && it !in NEVER_DEFAULT && !it.startsWith("com.sony.") && !it.startsWith(AppsRepo.INPUT_PREFIX)
        }
        return (preferred + rest).take(10)
    }

    fun isPinned(pkg: String) = pinned.any { it.packageName == pkg }

    fun togglePin(app: TvApp) = savePins(toggledPin(prefs.pinnedApps.orEmpty(), app.packageName))

    fun movePin(pkg: String, delta: Int) {
        savePins(movedPin(prefs.pinnedApps.orEmpty(), pinned.mapTo(HashSet()) { it.packageName }, pkg, delta) ?: return)
    }

    private fun savePins(order: List<String>) {
        prefs.pinnedApps = order
        showPins(pinned + installed)
    }

    /** Paint the last known home immediately; the network refresh replaces it moments later. */
    private fun restoreSnapshot() {
        val home = signedIn() && cache.exists()
        val listed = prefs.plexToken != null && watchlistCache.exists()
        if (!home && !listed) return
        val file = cache
        restoringSnapshot = true
        viewModelScope.launch {
            try {
                // Reading and decoding the files is the slow part: off the main thread, the two side by side.
                val usable = withContext(Dispatchers.IO) {
                    // A start that follows a crash seconds after launch may be crashing on the cached Home: drop it, rebuild from the network.
                    if (!dev.shelf.tv.data.CrashLog.previousRunCrashedEarly()) true else { file.clear(); watchlistCache.clear(); false }
                }
                if (!usable) return@launch
                // The Watchlist is inside the same hold as Home (the row does not pop in), but Home does not wait for it.
                kotlinx.coroutines.coroutineScope {
                    if (listed) launch { watchlist.restore(withContext(Dispatchers.IO) { watchlistCache.load() }) }
                    if (home) {
                        val (snap, savedAt) = withContext(Dispatchers.IO) { val at = file.savedAt(); file.load() to at }
                        reports.ready() // where a title was left without the server knowing is newer than the saved Home
                        if (snap != null) applySnapshot(snap, savedAt)
                    }
                }
            } finally {
                restoringSnapshot = false
            }
        }
    }

    private fun applySnapshot(snap: dev.shelf.tv.data.HomeSnapshot, savedAt: Long?) {
        val s = snap.server ?: return
        // A connect/sign-out that finished meanwhile knows better than the file (or a switch to the other server kind).
        if (plexState is PlexState.Ready || !signedIn() || s.kind != prefs.activeBackend) return
        if (isStandIn(s, prefs.serverId)) return // written by an older Shelf: not the user's server
        savedSnapshot = snap
        val home = asLeft(s, withoutDeleted(s, HomeContent(snap.continueWatching, snap.recent.map { LibraryShelf(it.section, it.items) })))
        continueWatching = home.upNext
        recent = home.recent
        sections = snap.sections
        spotlight = continueWatching.firstOrNull() ?: recent.firstOrNull()?.items?.firstOrNull()
        health = HomeHealth(goodAt = savedAt)
        plexState = PlexState.Ready(s)
        loadedOnce = true
        // Root's ON_RESUME refresh bailed out while the server was unknown.
        refresh()
    }

    // ---------------- plex auth ----------------

    /**
     * Debug builds: sign in to the Jellyfin server at [url] with [token] (a user's token, or an API key: then [userId], or the
     * server's first administrator) and make it the active server, skipping the sign-in screen.
     */
    fun debugConnectJellyfin(url: String, token: String, userId: String?) {
        val base = dev.shelf.tv.jellyfin.normalizeJellyfinAddress(url) ?: return
        viewModelScope.launch {
            try {
                val info = jellyfin.publicInfo(base)
                val user = userId ?: jellyfin.firstAdminId(base, token) ?: return@launch
                finishJellyfinSignIn(base, info.id, info.serverName, token, user, null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "debug jellyfin sign-in: ${safeError(e)}")
            }
        }
    }

    /** Debug builds: point straight at a server, skipping plex.tv (used for UI testing). */
    fun debugConnect(url: String, token: String) {
        prefs.backend = ServerKind.PLEX
        cancelRetry(); connectJob?.cancel()
        if (prefs.plexToken != token) { prefs.plexToken = token; watchlist.reset() } // another account: its list, not the last one's
        reports.forget(jellyfin = false); forgetServer() // every debug server has the same id
        servers = listOf(PlexServer("debug", "Debug Server", url.trimEnd('/'), token, owned = true))
        if (screen == Screen.Login) back()
        selectServer(servers.first())
    }

    /** The next automatic try (see [scheduleRetry]); null when none is waiting. */
    private var retryJob: Job? = null
    private var retryAttempt = 0

    /** True after a refresh that failed or brought only a part of Home. */
    private var refreshFailed = false
    /** True after a connect that found no server or did not get as far. */
    private var lookupFailed = false

    /** A grid or a title's page could not load (see [loadFailed]). */
    private var loadMissed = false

    /** Nothing is left to ask again for: the user's own server is shown, all of Home came and no list waits for the server. */
    private val settled: Boolean
        get() = server?.let { !isStandIn(it, prefs.serverId) } == true && !refreshFailed && !lookupFailed && !loadMissed

    private val netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            viewModelScope.launch { onNetworkAvailable() } // binder thread -> main
        }
    }

    /** Wi-Fi coming up late at boot or wake: reconnect (or refresh) as soon as a network appears. */
    private fun watchNetwork() {
        runCatching {
            val cm = getApplication<Application>().getSystemService(android.net.ConnectivityManager::class.java)
            cm.registerDefaultNetworkCallback(netCallback)
        }.onFailure { Log.w(TAG, "network watch", it) }
    }

    private fun onNetworkAvailable() {
        watchlist.refresh(force = watchlist.unreachable) // plex.tv's, whichever server is shown
        if (!signedIn() || !foreground) return // a wake asks by itself
        val step = networkStep(connecting = connectJob?.isActive == true, ready = server != null, failing = !settled)
        Log.i(TAG, "network up: $step")
        when (step) {
            // The callback also fires for the network already up when it is registered: that connect is under way. Should it
            // have begun without a network and fail, the next try comes soon.
            NetworkStep.SKIP -> if (!settled) { cancelRetry(); scheduleRetry() }
            NetworkStep.REFRESH -> refresh()
            NetworkStep.REFRESH_AND_LOOK_UP -> { cancelRetry(); refreshServer(force = true); startConnect(quiet = true) }
            NetworkStep.LOOK_UP -> { cancelRetry(); startConnect(quiet = true) }
        }
    }

    /** After every answer and every failure, of a refresh or a connect: the tries go on, further and further apart, or end. */
    private fun settleRetries() { if (settled) cancelRetry() else scheduleRetry() }

    /** Asks again later (see [retryWait]) for what is not [settled]; one try waits at a time. A sign-out or another server ends it. */
    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        val wait = retryWait(retryAttempt++)
        Log.i(TAG, "home: asked again in ${wait / 1000}s")
        retryJob = viewModelScope.launch {
            delay(wait)
            // Screensaver, standby, another app: wait until the TV is in use again instead of polling all night.
            snapshotFlow { foreground }.first { it }
            retryJob = null // what follows may set the next one
            askForMissing()
        }
    }

    /** A list or page on screen did not load: the server is asked again as for Home, and its answer brings [serverBack]. */
    fun loadFailed() {
        if (server == null) return // the connect under way, or its next try, brings it
        loadMissed = true
        scheduleRetry()
    }

    private fun askForMissing() {
        if (!signedIn()) return
        val s = server
        if (s != null && (refreshFailed || loadMissed)) askServerAgain()
        if ((s == null || lookupFailed || isStandIn(s, prefs.serverId)) && connectJob?.isActive != true) startConnect(quiet = true)
    }

    /** Back in use: what the last tries did not get is asked for now, not at the next step of the wait. */
    private fun askAfterWake() {
        wokeAt = uptime()
        if (health.trouble != null) {
            health = health.copy(said = false)
            tellTrouble()
        }
        if (!settled) { cancelRetry(); askForMissing() }
        if (changedWhileAway) scheduleLiveRefresh()
    }

    private fun cancelRetry() {
        retryJob?.cancel(); retryJob = null
        retryAttempt = 0
    }

    private fun connect() {
        cancelRetry()
        startConnect(quiet = false)
    }

    /** [quiet]: an automatic retry, which leaves the visible state (an error with its Retry button) alone until it has an answer. */
    private fun startConnect(quiet: Boolean) {
        if (prefs.activeBackend == ServerKind.JELLYFIN) { startJellyfinConnect(quiet); return }
        val token = prefs.plexToken
        if (token == null) {
            plexState = PlexState.SignedOut
            // First run: the servers on the LAN first, so the user can pick Jellyfin or Plex (an install from before signs in to Plex as it did).
            if (!prefs.plexSkipped && screen != Screen.Login && screen != Screen.ServerPick) push(if (prefs.backend == null) Screen.ServerPick else Screen.Login)
            return
        }
        if (!quiet && plexState !is PlexState.Ready) plexState = PlexState.Connecting
        connectJob?.cancel()
        lastLookup = uptime()
        connectJob = viewModelScope.launch {
            try {
                servers = plex.discoverServers(token)
                // The saved server wins whenever it answers. Another one may stand in for this session only (see selectServer).
                val saved = prefs.serverId
                val preferred = servers.firstOrNull { it.id == saved }
                val chosen = preferred ?: servers.firstOrNull()
                val shown = server
                if (chosen == null) {
                    lookupFailed = true
                    if (plexState !is PlexState.Ready) plexState = PlexState.Error("No reachable Plex server found")
                } else if (shown != null && chosen.id != shown.id && screen is Screen.Player) {
                    // The film playing, its position and its marks are [shown]'s: the other server waits until it is over.
                    lookupFailed = true
                } else {
                    lookupFailed = false
                    // Another one than the saved server is a stand-in: the retries go on looking for the saved one (settled).
                    if (chosen != shown) selectServer(chosen, persist = saved == null || preferred != null)
                    else {
                        openNotifications(chosen)
                        if (refreshFailed) askServerAgain()
                    }
                    serverBack++
                }
                settleRetries()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launch // superseded by a newer connect
                // The kind only: a decoder's message would quote plex.tv's resources answer, every server's token in it.
                Log.w(TAG, "connect: ${safeError(e)}")
                if (e is dev.shelf.tv.plex.PlexHttpException && e.code == 401) {
                    // Token revoked or expired: ask to link again.
                    prefs.signOut()
                    watchlist.reset()
                    signedOut()
                    push(Screen.Login)
                } else {
                    lookupFailed = true
                    if (plexState !is PlexState.Ready) plexState = PlexState.Error(connectFailureText("Plex", e))
                    settleRetries()
                }
            }
        }
    }

    /** The saved Jellyfin sign-in, checked once (an invalid token signs out), then the server is selected as a Plex one is. */
    private fun startJellyfinConnect(quiet: Boolean) {
        val login = prefs.jellyfin
        if (login == null) {
            plexState = PlexState.SignedOut
            if (!prefs.plexSkipped && screen != Screen.JellyfinLogin && screen != Screen.ServerPick) push(Screen.JellyfinLogin)
            return
        }
        val saved = JellyfinClient.server(login.url, login.serverId, login.name, login.token, login.userId)
        if (!quiet && plexState !is PlexState.Ready) plexState = PlexState.Connecting
        connectJob?.cancel()
        lastLookup = uptime()
        connectJob = viewModelScope.launch {
            try {
                val s = saved.copy(owned = jellyfin.validate(saved).isAdmin)
                servers = listOf(s)
                lookupFailed = false
                if (s != server) selectServer(s) else if (refreshFailed) askServerAgain()
                serverBack++
                settleRetries()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launch
                Log.w(TAG, "connect jellyfin: ${safeError(e)}")
                if (e is dev.shelf.tv.plex.PlexHttpException && e.code == 401) {
                    prefs.jellyfin = null
                    signedOut()
                    push(Screen.JellyfinLogin)
                } else {
                    lookupFailed = true
                    if (plexState !is PlexState.Ready) plexState = PlexState.Error(connectFailureText("Jellyfin", e, "Check that it is on."))
                    settleRetries()
                }
            }
        }
    }

    /** Retry, and OK on Settings' Account: the saved address at once, the lookup beside it. */
    fun retry() {
        refreshServer(force = true)
        connect()
    }

    // ---------------- server choice ----------------

    /** The servers the LAN scan found (see Discovery); null while it runs. */
    var discovered by mutableStateOf<List<FoundServer>?>(null); private set
    private var scanJob: Job? = null
    private var pickJob: Job? = null

    /** Scans the LAN for Plex and Jellyfin servers. At the first run ([firstRun]) a single server found is taken as the choice at once. */
    fun scanServers(firstRun: Boolean) {
        // One scan at a time: the one before is cancelled and waited for (its probes in flight end within their timeouts),
        // so two never compete for the network and the CPU (Search Again while the screen's own scan runs).
        val before = scanJob
        before?.cancel()
        discovered = null
        scanJob = viewModelScope.launch {
            before?.join()
            val found = runCatchingIo { Discovery.scan() } ?: emptyList()
            discovered = found
            val only = discoveryChoice(found) as? DiscoveryChoice.Only
            if (firstRun && only != null && screen == Screen.ServerPick) pickFound(only.server)
        }
    }

    /** True at the first run: no server kind was ever chosen and nothing is signed in. */
    val firstRun: Boolean get() = prefs.backend == null && prefs.plexToken == null

    /**
     * A server from the scan: its sign-in, or, when already signed in to it, straight to it. Signed in to it at another
     * address (the server moved: a new DHCP lease) and the saved address no longer answers as that server: its sign-in at
     * the address found, since a token only ever goes to the address it was issued for.
     */
    fun pickFound(f: FoundServer) {
        if (f.kind == ServerKind.JELLYFIN) {
            val login = prefs.jellyfin?.takeIf { l -> l.serverId == f.id }
            prefs.jellyfinAddress = f.address
            pickJob?.cancel()
            pickJob = viewModelScope.launch {
                val useSaved = login != null && (sameAddress(login.url, f.address) ||
                    runCatchingIo { jellyfin.publicInfo(login.url) }?.id == login.serverId)
                if (screen != Screen.ServerPick && screen != Screen.JellyfinLogin) return@launch // left meanwhile
                if (useSaved) { leaveServerScreens(); useBackend(ServerKind.JELLYFIN); return@launch }
                if (login != null) Log.i(TAG, "jellyfin server found at another address than the sign-in's, which does not answer: sign-in there")
                jfSignIn = JellyfinSignIn.Address()
                if (screen == Screen.ServerPick) replaceTop(Screen.JellyfinLogin) else if (screen != Screen.JellyfinLogin) push(Screen.JellyfinLogin)
                jellyfinConnectTo(f.address)
            }
        } else {
            prefs.serverId = f.id // the server picked is the one chosen once the account is linked (and whenever it answers)
            leaveServerScreens()
            useBackend(ServerKind.PLEX)
        }
    }

    /** Plex by its account (plex.tv/link), whatever the scan found. */
    fun usePlexAccount() { leaveServerScreens(); useBackend(ServerKind.PLEX) }

    /** The Jellyfin sign-in with an address to type. */
    fun typeJellyfinAddress() {
        jfSignIn = JellyfinSignIn.Address()
        if (screen == Screen.ServerPick) replaceTop(Screen.JellyfinLogin) else push(Screen.JellyfinLogin)
    }

    private fun leaveServerScreens() {
        while (screen == Screen.ServerPick || screen == Screen.JellyfinLogin || screen == Screen.Login) if (!back()) break
    }

    /**
     * Makes [kind] the server Shelf shows. The other kind's Home goes, its sign-in stays (switching back needs none); with
     * no sign-in for [kind] its sign-in screen opens (connect). [force]: connect again even if [kind] is showing already.
     */
    fun useBackend(kind: String, force: Boolean = false) {
        val same = prefs.backend == kind
        prefs.backend = kind
        if (kind == ServerKind.PLEX) prefs.plexSkipped = false
        if (!force && same && plexState is PlexState.Ready && server?.kind == kind) return
        connectJob?.cancel(); linkJob?.cancel()
        relink = null
        forgetServer()
        forgetSignIn()
        servers = emptyList()
        plexState = PlexState.Unknown
        connect()
    }

    // ---------------- jellyfin sign-in ----------------

    var jfSignIn by mutableStateOf<JellyfinSignIn>(JellyfinSignIn.Address()); private set
    private var jfJob: Job? = null

    /** Asks the server at [typed] who it is, then starts Quick Connect when the server has it on. */
    fun jellyfinConnectTo(typed: String) {
        val base = dev.shelf.tv.jellyfin.normalizeJellyfinAddress(typed)
        if (base == null) { jfSignIn = JellyfinSignIn.Address("Enter the server's address"); return }
        jfJob?.cancel()
        jfSignIn = JellyfinSignIn.Checking
        jfJob = viewModelScope.launch {
            val info = try {
                jellyfin.publicInfo(base)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "jellyfin probe $base: ${safeError(e)}")
                jfSignIn = JellyfinSignIn.Address("No Jellyfin server answered at ${base.substringAfter("://")}")
                return@launch
            }
            prefs.jellyfinAddress = base
            val qc = jellyfin.quickConnectEnabled(base)
            var state = JellyfinSignIn.Server(base, info.serverName.ifBlank { "Jellyfin" }, qc)
            jfSignIn = state
            if (!qc) return@launch
            try {
                var started = System.currentTimeMillis()
                var request = jellyfin.quickConnectInitiate(base)
                state = state.copy(code = request.code); jfSignIn = state
                while (isActive) {
                    delay(2000)
                    // A code lasts a few minutes on the server: a fresh one before it runs out.
                    if (System.currentTimeMillis() - started > 4 * 60_000) {
                        request = jellyfin.quickConnectInitiate(base); started = System.currentTimeMillis()
                        state = state.copy(code = request.code); jfSignIn = state
                    }
                    val checked = runCatching { jellyfin.quickConnectState(base, request.secret) }.getOrNull() ?: continue
                    if (checked.authenticated) {
                        jfSignIn = JellyfinSignIn.SigningIn
                        val auth = jellyfin.authenticateQuickConnect(base, request.secret)
                        finishJellyfinSignIn(base, auth.serverId.ifBlank { info.id }, state.name, auth.accessToken, auth.user.id, auth.user.name)
                        break
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "jellyfin quick connect: ${safeError(e)}")
                jfSignIn = state.copy(quickConnect = false, code = null, error = "Quick Connect failed: sign in with your user name and password")
            }
        }
    }

    /** Signs in with [user] and [password] on the server the screen shows. */
    fun jellyfinPassword(user: String, password: String) {
        val at = jfSignIn as? JellyfinSignIn.Server ?: return
        if (user.isBlank()) { jfSignIn = at.copy(error = "Enter your user name"); return }
        jfJob?.cancel()
        jfSignIn = JellyfinSignIn.SigningIn
        jfJob = viewModelScope.launch {
            try {
                val auth = jellyfin.authenticateByName(at.baseUrl, user.trim(), password)
                finishJellyfinSignIn(at.baseUrl, auth.serverId, at.name, auth.accessToken, auth.user.id, auth.user.name)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "jellyfin sign-in: ${safeError(e)}")
                val wrong = e is dev.shelf.tv.plex.PlexHttpException && e.code == 401
                jfSignIn = at.copy(quickConnect = false, code = null, error = if (wrong) "Wrong user name or password" else connectFailureText("Jellyfin", e, "Check that it is on."))
            }
        }
    }

    /** Leaving the sign-in screen: Quick Connect stops asking. */
    fun stopJellyfinSignIn() {
        jfJob?.cancel()
        if (jfSignIn !is JellyfinSignIn.Address) jfSignIn = JellyfinSignIn.Address()
    }

    private fun finishJellyfinSignIn(base: String, serverId: String, name: String, token: String, userId: String, userName: String?) {
        prefs.jellyfin = dev.shelf.tv.data.JellyfinLogin(base, token, userId, serverId, name, userName)
        jfSignIn = JellyfinSignIn.Address()
        leaveServerScreens()
        useBackend(ServerKind.JELLYFIN, force = true) // a new sign-in: connect with it even if Jellyfin was showing

    }

    /**
     * [persist] = false uses [s] for this session only: a stand-in while the saved server is unreachable must not
     * replace the saved choice. Only an explicit pick (Settings) or the first link saves it.
     */
    fun selectServer(s: PlexServer, persist: Boolean = true) {
        if (persist && !s.isJellyfin) prefs.serverId = s.id
        val shown = server
        if (shown != null && shown.id != s.id) {
            Log.i(TAG, "home: ${shown.name} left for ${s.name}" + if (isStandIn(s, prefs.serverId)) " (a stand-in)" else "")
            forgetServer()
        } else {
            // The same server, maybe at another address: what is on screen stays until it has answered.
            forgetLibraryTrailers()
            libraryLoads.clear()
        }
        plexState = PlexState.Ready(s)
        refresh(force = true)
        openNotifications(s)
    }

    /** Live updates: Plex pushes an event when playback stops or the library changes. */
    private fun openNotifications(s: PlexServer) {
        // Plex's socket only (Jellyfin's own is not used yet: Home refreshes on resume and after playback).
        if (s.isJellyfin) { socket?.cancel(); socket = null; socketServerId = null; return }
        if (socketServerId == s.id && socketUrl == s.baseUrl && socket != null) return
        socket?.cancel()
        socketServerId = s.id
        socketUrl = s.baseUrl
        sessionStates.clear()
        var me: okhttp3.WebSocket? = null
        me = plex.notifications(
            s,
            onOpen = {
                viewModelScope.launch {
                    if (socket === me && socketMissed) { socketMissed = false; scheduleLiveRefresh() }
                }
            },
            onEvent = { type, raw ->
                // A paused client keeps re-sending "paused" every few seconds: only a *change*
                // of a session's state to paused/stopped means Up Next may have moved.
                val stopped = type == "playing" && sessionStateChanged(raw)
                if (stopped || libraryChanged(type, raw)) viewModelScope.launch { if (socket === me) scheduleLiveRefresh() }
            },
            onClosed = {
                viewModelScope.launch {
                    // Only the socket that is current may clear itself (a replaced one must not
                    // wipe the reference to its successor).
                    if (socket !== me) return@launch
                    socket = null
                    socketMissed = true
                    delay(15_000)
                    snapshotFlow { foreground }.first { it } // not all night against a server that sleeps too
                    server?.takeIf { it.id == s.id }?.let { openNotifications(it) }
                }
            },
        )
        socket = me
    }

    private val sessionStates = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val sessionRe = Regex("\"sessionKey\"\\s*:\\s*\"?([^\",]+)\"?[^}]*?\"state\"\\s*:\\s*\"(\\w+)\"")

    /** True when some session newly became paused or stopped. */
    private fun sessionStateChanged(raw: String): Boolean {
        var changed = false
        for (m in sessionRe.findAll(raw)) {
            val (key, state) = m.destructured
            val before = if (state == "stopped") sessionStates.remove(key) else sessionStates.put(key, state)
            if ((state == "stopped" || state == "paused") && before != state) changed = true
        }
        return changed
    }

    /**
     * Home once more, a moment after a change the server told of. Changes that come while this one waits are covered by it; a
     * refresh under way is left to finish and this one follows, so a long library scan neither starves Home nor piles up.
     */
    private fun scheduleLiveRefresh() {
        if (!foreground) { changedWhileAway = true; return }
        if (screen is Screen.Player) return // reportStopped() refreshes when playback ends
        if (liveRefreshJob?.isActive == true) return
        changedWhileAway = false
        liveRefreshJob = viewModelScope.launch {
            delay(1500)
            while (true) refreshJob?.takeIf { it.isActive }?.join() ?: break
            if (foreground) refreshServer(force = true) else changedWhileAway = true
        }
    }

    /** The code's state while signing in again beside a running server (see [startLinking]). */
    private var relink by mutableStateOf<PlexState?>(null)
    /** What the Plex sign-in screen shows. */
    val linkState: PlexState get() = relink ?: plexState

    fun startLinking() {
        linkJob?.cancel()
        // Signing in again while a server is shown (the Watchlist's token was refused): the code is shown beside it, so
        // leaving the screen leaves the server as it was.
        val aside = prefs.activeBackend == ServerKind.JELLYFIN || plexState is PlexState.Ready
        fun show(s: PlexState) { if (aside) relink = s else plexState = s }
        linkJob = viewModelScope.launch {
            try {
                var pin = plex.createPin()
                show(PlexState.Linking(pin.code))
                var started = System.currentTimeMillis()
                while (isActive) {
                    delay(2000)
                    // PINs expire after ~15 minutes; mint a fresh one.
                    if (System.currentTimeMillis() - started > 14 * 60_000) {
                        pin = plex.createPin(); started = System.currentTimeMillis()
                        show(PlexState.Linking(pin.code))
                    }
                    val checked = runCatching { plex.checkPin(pin.id) }.getOrNull() ?: continue
                    val token = checked.authToken
                    if (!token.isNullOrBlank()) {
                        prefs.plexToken = token
                        prefs.plexSkipped = false
                        watchlist.reset()
                        reports.forget(jellyfin = false) // it may be another account
                        relink = null
                        if (screen == Screen.Login) back()
                        connect()
                        watchlist.refresh(force = true)
                        break
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // The kind only: a PIN answer carries the account's token.
                Log.w(TAG, "link: ${safeError(e)}")
                show(PlexState.Error(connectFailureText("plex.tv", e)))
            }
        }
    }

    fun stopLinking() {
        linkJob?.cancel()
        relink = null
        if (prefs.activeBackend != ServerKind.JELLYFIN && prefs.plexToken == null && plexState !is PlexState.SignedOut) plexState = PlexState.SignedOut
    }

    fun skipPlex() {
        stopLinking()
        prefs.plexSkipped = true
        if (screen == Screen.Login || screen == Screen.ServerPick) back()
    }

    /** Sign Out on Settings' row [tile] asks first: what goes with it needs a phone to come back. Then the row [after] takes the focus. */
    fun askSignOut(tile: String, after: String) {
        val jf = prefs.activeBackend == ServerKind.JELLYFIN
        openChoices(
            PlexItem(ratingKey = "sign-out", title = if (jf) "Sign Out of Jellyfin" else "Sign Out of Plex"),
            listOf(
                MenuAction("Cancel") { menuFor = null },
                MenuAction("Sign Out") { menuFor = null; focus.gone(focus.current, tile, after); signOut() },
            ),
            signOutQuestion(jf, downloads = watchlist.session != null),
        )
    }

    fun signOut() {
        connectJob?.cancel()
        if (prefs.activeBackend == ServerKind.JELLYFIN) {
            server?.takeIf { s -> s.isJellyfin }?.let { s -> viewModelScope.launch { val _ = runCatching { jellyfin.logout(s) } } }
            prefs.jellyfin = null
        } else {
            prefs.signOut()
            watchlist.reset()
        }
        signedOut()
    }

    /** What every sign-out ends with, the user's own and one the server or plex.tv forced (its sign-in is already gone from Prefs). */
    private fun signedOut() {
        cache.clear()
        val jf = prefs.activeBackend == ServerKind.JELLYFIN
        deletedFilms.forget(jf); deletion.forget(jf); reports.forget(jf)
        forgetServer()
        forgetSignIn()
        servers = emptyList()
        plexState = PlexState.SignedOut
    }

    /**
     * Everything of the server shown: its rows and lists, every cache kept by its bare keys (another server gives the same key
     * to another title), the pages open on its titles, what was still being asked of it, and how it answered. Called whenever
     * another server, another kind or no server takes its place; what stays belongs to no server (the Watchlist, the apps).
     */
    private fun forgetServer() {
        cancelRetry(); refreshJob?.cancel(); liveRefreshJob?.cancel(); troubleJob?.cancel()
        metaWorker?.cancel(); episodeWorker?.cancel()
        socket?.cancel(); socket = null; socketServerId = null; socketMissed = false
        refreshFailed = false; lookupFailed = false; loadMissed = false; changedWhileAway = false
        health = HomeHealth()
        loadedOnce = false
        savedSnapshot = null
        continueWatching = emptyList(); recent = emptyList(); sections = emptyList()
        libraryCache.clear(); libraryLoads.clear()
        playableCache.clear()
        logos.clear(); imdbScores.clear(); episodeScores.clear(); logoRequests.clear(); metaQueue.clear()
        forgetLibraryTrailers()
        lastSearch = null
        untold = null; watchedShow = null; finishedKey = null; homeTile = null
        engine?.drop()
        if (stack.any { it is Screen.Detail && !isCatalogKey(it.ratingKey) } || trailer?.item?.isCatalog == false) {
            menuFor = null
            dropTrailer()
            goHome()
        }
        detailSeeds.keys.removeAll { !isCatalogKey(it) }
        spotlight = null
    }

    /** The server's own trailers, whose URLs hold its address and token. An online title's is not the server's. */
    private fun forgetLibraryTrailers() = trailerCache.keys.filter { !isCatalogKey(it) }.forEach { trailerCache.remove(it) }

    /**
     * What a sign-in gave beyond its server: online trailers, and the Plex stand-in and its twins behind a Jellyfin server.
     * A twin lookup still running is cancelled, so it cannot put its server back.
     */
    private fun forgetSignIn() {
        trailerCache.clear()
        plexStandby = null
        twins.values.forEach { d -> d.cancel() }
        twins.clear()
    }

    // ---------------- plex content ----------------

    /** Reads Home and the Watchlist again. [force]: however recent the last time, in place of a reading under way (it may be from before a change made here). */
    fun refresh(force: Boolean = false) {
        watchlist.refresh(force) // plex.tv's: needs no server, and has its own throttle
        refreshServer(force)
    }

    /** Asks the server again now, unless it was asked a moment ago and has yet to answer. */
    private fun askServerAgain() {
        if (refreshJob?.isActive != true || uptime() - lastRefresh >= REFRESH_GAP_MS) refreshServer(force = true)
    }

    private fun refreshServer(force: Boolean) {
        val s = server ?: return
        val asked = uptime()
        if (!force && asked - lastRefresh < REFRESH_GAP_MS) return
        lastRefresh = asked
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                // A failing request is thrown here and caught below instead of crashing the process (a launcher must
                // survive a sleeping/offline server); one that fails for a part of Home only leaves that part as it was.
                val left = untold
                val answer = readHome(clientFor(s), s)
                if (server?.id != s.id) return@launch // signed out or switched server meanwhile
                val shown = HomeContent(continueWatching, recent, sections)
                var home = homeAfter(shown, answer)
                // Read before the server was told where the player was left: that comes first all the same, it must not go back and forth.
                (untold ?: left)?.let { home = home.copy(upNext = upNextAfterPlaying(home.upNext, it.item, it.atMs, manyOfAShow = s.isJellyfin)) }
                home = withoutDeleted(s, home) // one deleted while this was being read
                val changed = home != shown
                continueWatching = home.upNext
                sections = home.sections // the grids see by libraryStamp what to load anew, and show what they have until then
                recent = home.recent
                if (savesHome(answer, s, prefs.serverId)) saveHome(s, home)
                loadedOnce = true
                refreshFailed = !answer.complete
                val missed = loadMissed
                noteAnswer(if (answer.complete) null else HomeTrouble.PARTIAL, asked)
                // A list that fails again after this counts on from here: its waits grow like Home's.
                if (missed && settled) { retryJob?.cancel(); retryJob = null } else settleRetries()
                watchlist.match() // the library may have gained what Seerr downloaded, and marks have moved
                // Open screens reload on this: only when Home actually changed.
                if (changed) dataVersion++
                // A title Home no longer has is replaced once the focus has gone on (HomeHeroStays).
                if (spotlight == null) spotlight = continueWatching.firstOrNull() ?: recent.firstOrNull()?.items?.firstOrNull()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                loadedOnce = true
                refreshFailed = true
                Log.w(TAG, "refresh: ${safeError(e)}")
                noteAnswer(HomeTrouble.SILENT, asked)
                if (looksUpAfter(e, uptime() - lastLookup) && connectJob?.isActive != true) startConnect(quiet = true)
                settleRetries()
            }
        }
    }

    private fun saveHome(s: PlexServer, home: HomeContent) {
        val snap = dev.shelf.tv.data.HomeSnapshot(
            s, home.upNext, home.recent.map { dev.shelf.tv.data.CachedShelf(it.section, it.items) }, home.sections,
        )
        val same = snap == savedSnapshot
        savedSnapshot = snap
        val file = cacheFor(s.kind)
        val epoch = file.epoch
        // Not the refresh's own child: the next refresh cancels that one, and this Home would count as saved.
        viewModelScope.launch(saver) { if (same) file.stillTrue(epoch) else file.save(snap, epoch) }
    }

    private var troubleJob: Job? = null
    /** elapsedRealtime of the trouble's beginning and of the last wake: it is told 5 s after the later one. */
    private var troubleBegan = 0L
    private var wokeAt = 0L

    /** Keeps [health] after the refresh asked for at [asked]: [trouble] null = all of Home came. */
    private fun noteAnswer(trouble: HomeTrouble?, asked: Long) {
        val before = health
        val now = System.currentTimeMillis()
        health = before.after(trouble, asked = now - (uptime() - asked), now = now)
        if (loadsAgain(before.trouble, trouble, loadMissed)) { loadMissed = false; serverBack++ }
        if (trouble != HomeTrouble.SILENT) sendOwedReports()
        if (trouble == before.trouble) return
        Log.i(TAG, "home: " + when (trouble) { null -> "all read again"; HomeTrouble.PARTIAL -> "only a part read"; HomeTrouble.SILENT -> "no answer" })
        if (trouble == null) { troubleJob?.cancel(); return }
        troubleBegan = asked
        tellTrouble()
    }

    /** Says the trouble once it has lasted (see [troubleWait]): most are over a second after a wake. */
    private fun tellTrouble() {
        if (health.said) return
        troubleJob?.cancel()
        troubleJob = viewModelScope.launch {
            delay(troubleWait(troubleBegan, wokeAt, uptime()))
            if (health.trouble != null) health = health.copy(said = true)
        }
    }

    private fun uptime() = android.os.SystemClock.elapsedRealtime()

    /** Like runCatching, but never swallows coroutine cancellation. Logs the failure's kind only (safeError: no answer quoted). */
    private suspend fun <T> runCatchingIo(block: suspend () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "request: ${safeError(e)}"); null
    }

    /** What a cached library grid was loaded for: [stamp] = content signature, [version] = dataVersion of its watched marks. */
    class LibraryLoad(val stamp: String, var version: Int)
    val libraryLoads = HashMap<String, LibraryLoad>()

    /**
     * Changes only when the section's content changed (Plex bumps updatedAt/contentChangedAt),
     * not on every refresh. Without those fields it falls back to the refresh counter.
     */
    fun libraryStamp(type: String): String {
        val secs = sections.filter { it.type == type }
        val head = server?.id.orEmpty()
        if (secs.all { it.updatedAt == null && it.contentChangedAt == null }) return "$head|v$dataVersion"
        return secs.joinToString("|", prefix = "$head|") { "${it.key}:${it.updatedAt}:${it.contentChangedAt}" }
    }

    /** Loads a library grid in pages (see [readLibrary]): the first screenful can show while the rest is still coming. */
    suspend fun loadLibrary(type: String, sort: String, onPage: (List<PlexItem>) -> Unit = {}): List<PlexItem> {
        val s = server ?: return emptyList()
        // Once more without what was deleted while the pages came.
        return readLibrary(clientFor(s), s, sections.filter { it.type == type }, sort, current = { server?.id == s.id }) { onPage(it.filterNot(::isDeleted)) }
            .filterNot(::isDeleted)
    }

    /** Fresh copy of items [from, from + count) of a single-section grid (watched marks, progress); null if not applicable. */
    suspend fun loadLibraryWindow(type: String, sort: String, from: Int, count: Int): List<PlexItem>? {
        val s = server ?: return null
        val sec = sections.filter { it.type == type }.singleOrNull() ?: return null
        return clientFor(s).allPage(s, sec, sort, from, count).items
    }

    suspend fun loadItem(ratingKey: String): PlexItem? = server?.let { clientFor(it).metadata(it, ratingKey) }
    suspend fun loadChildren(ratingKey: String): List<PlexItem> = server?.let { clientFor(it).children(it, ratingKey) } ?: emptyList()

    fun image(path: String?, w: Int, h: Int, png: Boolean = false): String? =
        // An absolute URL is online art (a Watchlist title's): resized by Plex, with or without a server.
        if (path?.startsWith("http") == true) catalogImageUrl(path, w, h)
        else server?.let { clientFor(it).imageUrl(it, path, w, h, png) }

    /** The item Play was pressed on: the player shows its artwork and title while the full metadata loads. */
    var playPreview: PlexItem? = null
    /** elapsedRealtime of the Play press; the player's start timing counts from it (0 = none). */
    var playPressedAt = 0L

    private var playKeyAt = 0L

    /** The remote's Play pressed on a tile or a page. The second half of a double press counts for nothing, here and in the player it opened. */
    fun playKey(run: () -> Unit) {
        if (justAfterPlayKey()) return
        playKeyAt = android.os.SystemClock.uptimeMillis()
        run()
    }

    fun justAfterPlayKey(): Boolean = android.os.SystemClock.uptimeMillis() - playKeyAt < DOUBLE_PRESS_MS

    private var musicUnderTrailer = false

    /** Starts [url] muted behind the screen. The system counts its silent track as music too: whether another app was playing is asked before. */
    fun startAmbientTrailer(url: String?) {
        musicUnderTrailer = soundPlays()
        ambientTrailer = url
    }

    /** The TV plays some sound: another app's, or a player's here. */
    fun soundPlays(): Boolean = getApplication<Application>().getSystemService(android.media.AudioManager::class.java)?.isMusicActive == true

    /** Another app plays in the background (music): Play/Pause is that app's key, whatever has the focus here. */
    fun musicElsewhere(): Boolean = if (ambientTrailer != null) musicUnderTrailer else soundPlays()

    fun play(item: PlexItem, fromStart: Boolean = false) {
        if (item.isCatalog) return details(item)
        val s = server ?: return
        ambientTrailer = null
        playerFolded = false
        playPreview = item
        playPressedAt = android.os.SystemClock.elapsedRealtime()
        // The Plex app may be gone since it was chosen: the title plays here then, OK never does nothing.
        if (prefs.playWithPlexApp && !s.isJellyfin && apps.playInPlex(s, item)) return
        prefetchPlayable(item) // no-op when Home's dwell already did it
        prefetchPlexTwin(item)
        push(Screen.Player(item.ratingKey, fromStart))
    }

    private var owedJob: Job? = null

    /** Tells the server where [item] stands while the player shows it: [state] "playing" or "paused". */
    fun report(item: PlexItem, state: String, atMs: Long, durationMs: Long, stream: String?) {
        val s = server ?: return
        val r = reports.next(s, item, state, atMs, durationMs, stream)
        // Not said to be missing while it plays: the next report comes in seconds.
        viewModelScope.launch { if (!reports.send(clientFor(s), s, r) && sendsLate(r)) loadFailed() }
    }

    /** Reports the final position (and what follows from it: [PlaybackReports.send]). One the server does not answer to is sent when it does. */
    fun reportStopped(item: PlexItem, atMs: Long, durationMs: Long) {
        val s = server ?: return
        watchedShow = showOf(item)
        playableCache.remove(item.ratingKey) // its viewOffset is about to change; the next episode's prefetch stays good
        val r = reports.next(s, item, "stopped", atMs, durationMs)
        viewModelScope.launch {
            if (!reports.send(clientFor(s), s, r)) loadFailed()
            playableCache.remove(item.ratingKey) // one fetched again meanwhile (the player's Previous) may still have the old one
            delay(600)
            told(item.ratingKey)
            refresh(force = true)
        }
    }

    /** The server answers: the reports it missed, then Home as they leave it. Not in the background: the wake asks again. */
    private fun sendOwedReports() {
        val to = server ?: return
        if (owedJob?.isActive == true || reports.due(to).isEmpty()) return
        if (!foreground) { loadMissed = true; return }
        owedJob = viewModelScope.launch {
            val ended = ArrayList<String>()
            for (r in reports.due(to)) {
                if (server?.id != to.id) break
                val end = reports.sendLate(clientFor(to), to, r)
                if (end == Late.NOT_THIS) continue // a newer one came meanwhile
                if (end == Late.REFUSED_NOW || end == Late.AWAY) loadFailed()
                if (end == Late.AWAY) break
                if (end == Late.REFUSED_NOW) continue // trouble with this title keeps no other from being told
                val how = if (end == Late.SENT) "sent late" else "dropped, watched elsewhere since"
                Log.i("ShelfPlayer", "report $how key=${r.item.ratingKey} state=${r.state} at=${r.atMs}ms")
                playableCache.remove(r.item.ratingKey)
                ended += r.item.ratingKey
            }
            if (ended.isNotEmpty()) { delay(600); ended.forEach(::told); refresh(force = true) }
        }
    }

    /** Stops a server transcode session the player has left, on [on] (the session's server; default the one shown). Fire and forget: nothing waits for it. */
    fun stopTranscode(session: String, on: PlexServer? = null) {
        val s = on ?: server ?: return
        viewModelScope.launch { val _ = runCatching { clientFor(s).stopTranscode(s, session) } }
    }

    /**
     * Stops a server transcode session and waits for the server's answer, at most [timeoutMs] (suspends, blocks nothing): the
     * next session of the same title starts only after the old one is gone, so the two do not race on the server. Runs in the
     * caller's coroutine: when that is cancelled the request is too (the caller stops the session again or leaves).
     */
    suspend fun stopTranscodeAndWait(session: String, on: PlexServer? = null, timeoutMs: Long = 1000) {
        val s = on ?: server ?: return
        try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { clientFor(s).stopTranscode(s, session) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed stop is no reason not to go on (the server drops an idle session by itself).
        }
    }

    /** Swap the running player for another title without stacking screens. */
    fun replacePlayer(next: PlexItem) {
        if (screen is Screen.Player) stack[stack.lastIndex] = Screen.Player(next.ratingKey)
    }

    /** The episode after [ep], over the season's edge too; null when it is the last one. Throws when the server did not answer (see [found]). */
    suspend fun nextEpisode(ep: PlexItem): PlexItem? {
        val s = server ?: throw java.io.IOException("no server")
        val season = ep.parentRatingKey ?: return null
        val c = clientFor(s)
        c.children(s, season).firstOrNull { (it.index ?: 0) > (ep.index ?: 0) }?.let { return it }
        val show = ep.grandparentRatingKey ?: return null
        val nextSeason = c.children(s, show)
            .filter { it.isSeason }
            .firstOrNull { (it.index ?: 0) > (ep.parentIndex ?: 0) } ?: return null
        return c.children(s, nextSeason.ratingKey).firstOrNull()
    }

    /** The episode before [ep], as [nextEpisode]. */
    suspend fun previousEpisode(ep: PlexItem): PlexItem? {
        val s = server ?: throw java.io.IOException("no server")
        val season = ep.parentRatingKey ?: return null
        val c = clientFor(s)
        c.children(s, season).lastOrNull { (it.index ?: 0) < (ep.index ?: 0) }?.let { return it }
        val show = ep.grandparentRatingKey ?: return null
        // Season 0 is Specials: never step back into it from Season 1.
        val prevSeason = c.children(s, show)
            .filter { it.isSeason && (it.index ?: 0) > 0 }
            .lastOrNull { (it.index ?: 0) < (ep.parentIndex ?: 0) } ?: return null
        return c.children(s, prevSeason.ratingKey).lastOrNull()
    }

    /** The last search's results: Back from a title's page finds them (and its tile) at once. */
    var lastSearch: SearchResults? = null

    suspend fun search(query: String): List<PlexItem> {
        val s = server ?: return emptyList()
        return clientFor(s).search(s, query)
    }

    /** Which of [online] titles the library in use has (key to its own item); null when it could not be asked. */
    suspend fun heldAmong(online: List<PlexItem>): Map<String, PlexItem>? {
        val s = server ?: return null
        return runCatchingIo { clientFor(s).findHeld(s, online, maxAgeMs = 60_000) }
    }

    /** Titles Plex knows online that match [query]; none without a Plex sign-in. */
    suspend fun searchCatalog(query: String): List<PlexItem> = prefs.plexToken?.let { plex.catalogSearch(it, query) } ?: emptyList()

    // ---------------- title logos ----------------

    /** Transcoded clearLogo URL for the item's show/movie, fetching it once if needed. */
    fun logo(item: PlexItem): String? {
        if (item.isCatalog) return logoIfKnown(item) // its own, never asked of a server
        val owner = item.titleOwnerKey
        if (owner == item.ratingKey && item.clearLogo != null) return image(item.clearLogo, 900, 360, png = true)
        val known = logos[owner]
        if (!stillKnown(known, uptime())) ensureOwnerMeta(owner)
        return known?.value?.let { image(it, 900, 360, png = true) }
    }

    /** The logo URL if already known; never starts a lookup (for warming caches). */
    fun logoIfKnown(item: PlexItem): String? {
        if (item.isCatalog) return (item.clearLogo ?: watchlist.title(item.ratingKey)?.clearLogo)?.let { image(it, 900, 360, png = true) }
        val owner = item.titleOwnerKey
        if (owner == item.ratingKey && item.clearLogo != null) return image(item.clearLogo, 900, 360, png = true)
        return logos[owner]?.value?.let { image(it, 900, 360, png = true) }
    }

    private val metaQueue = ArrayDeque<String>()
    private var metaWorker: Job? = null
    /** Episodes' own scores for the rows (Up Next etc.), one batch run after another. */
    private var episodeWorker: Job? = null

    /**
     * Looks up logo + IMDb for the titles of loaded rows ahead of time, three at a time and in
     * row order, so the hero finds them ready on first focus. A title focused before its turn is
     * fetched at once by [logo]/[imdb] and skipped here.
     */
    fun prefetchTitleMeta(items: List<PlexItem>) {
        for (item in items) {
            if (item.isCatalog) continue
            val owner = item.titleOwnerKey
            val known = (owner == item.ratingKey && item.clearLogo != null) || stillKnown(logos[owner], uptime())
            if (!known && owner !in logoRequests && owner !in metaQueue) metaQueue.addLast(owner)
        }
        val eps = items.filter { it.isEpisode }
        if (eps.isNotEmpty()) {
            val prev = episodeWorker
            episodeWorker = viewModelScope.launch { prev?.join(); loadEpisodeScores(eps) }
        }
        if (metaWorker?.isActive == true) return
        metaWorker = viewModelScope.launch {
            while (metaQueue.isNotEmpty()) {
                val batch = List(minOf(3, metaQueue.size)) { metaQueue.removeFirst() }
                batch.mapNotNull { ensureOwnerMeta(it) }.forEach { it.join() }
            }
        }
    }

    /** One metadata lookup per show/movie fills both the logo and IMDb caches. */
    private fun ensureOwnerMeta(owner: String): Job? {
        val s = server ?: return null
        if (isCatalogKey(owner) || (stillKnown(logos[owner], uptime()) && stillKnown(imdbScores[owner], uptime()))) return null
        if (!logoRequests.add(owner)) return null
        return viewModelScope.launch {
            try {
                val meta = clientFor(s).metadata(s, owner)
                if (server?.id != s.id) return@launch // the key is another title's on the server shown now
                imdbScores[owner] = Looked(meta?.imdbRating, uptime())
                logos[owner] = Looked(meta?.clearLogo, uptime())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // No answer: asked again the next time it is shown.
            } finally {
                if (server?.id == s.id) logoRequests.remove(owner)
            }
        }
    }

    /** IMDb score: an episode's own once known (see [prefetchTitleMeta]), else its series'; a show's or movie's own. */
    fun imdb(item: PlexItem): Double? {
        if (item.isCatalog) return item.imdbRating ?: watchlist.title(item.ratingKey)?.imdbRating
        if (item.isEpisode) episodeImdb(item)?.let { return it }
        val owner = item.titleOwnerKey
        if (owner == item.ratingKey) item.imdbRating?.let { return it }
        val known = imdbScores[owner]
        if (!stillKnown(known, uptime())) ensureOwnerMeta(owner)
        return known?.value
    }

    /** The episode's own IMDb score (unlike [imdb]), from the list itself or from [loadEpisodeScores]; never starts a lookup. */
    fun episodeImdb(episode: PlexItem): Double? =
        episode.imdbRating ?: episodeScores[episode.ratingKey]?.value

    /**
     * Fills the episode score cache for one season's list, [EPISODE_SCORE_BATCH] episodes per request and one
     * request at a time. Children lists may omit the ratings, so the full metadata is asked for. Runs in the
     * caller's scope: leaving the page or the season cancels it. A failed request leaves its episodes unknown.
     */
    suspend fun loadEpisodeScores(episodes: List<PlexItem>) {
        val s = server ?: return
        val todo = episodes.filter { it.imdbRating == null && !stillKnown(episodeScores[it.ratingKey], uptime()) }
        for (chunk in todo.chunked(EPISODE_SCORE_BATCH)) {
            val byKey = try {
                clientFor(s).metadataBatch(s, chunk.map { it.ratingKey }).associateBy { it.ratingKey }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Shelf", "episode scores: batch failed: ${safeError(e)}")
                continue
            }
            if (server?.id != s.id) return
            for (e in chunk) episodeScores[e.ratingKey] = Looked(byKey[e.ratingKey]?.imdbRating, uptime())
        }
    }

    // ---------------- the same title on Plex (7.1 for a Jellyfin title) ----------------

    /**
     * A Jellyfin title's copy on Plex: [server] is the Plex server, [item] its full metadata (media, streams), [mediaIndex]
     * the one of its copies that is the Jellyfin file (the same length: see twinMediaIndex).
     */
    class PlexTwin(val server: PlexServer, val item: PlexItem, val mediaIndex: Int) {
        val part: PlexPart get() = item.media[mediaIndex].parts.first()
    }

    /** The Plex server a stream comes from while Jellyfin is shown (the saved one, else the first plex.tv lists): found once. */
    private var plexStandby: PlexServer? = null
    private val twins = HashMap<String, kotlinx.coroutines.Deferred<PlexTwin?>>()

    /** True when [item] (Jellyfin's, its full metadata) has a track a twin is for: above 5.1 and not playable on the TV as it is. */
    fun wantsPlexTwin(item: PlexItem): Boolean =
        server?.isJellyfin == true && item.media.firstOrNull()?.parts?.firstOrNull()?.streams.orEmpty()
            .any { s -> needsPlexForSurround(s) && sameCodecName(s.codec) !in TV_PASSTHROUGH }

    /**
     * [item]'s copy on Plex (looked up once per title, in the background), for a 7.1 track Jellyfin would convert to 5.1:
     * null when Jellyfin is not shown, Plex is not signed in or "7.1 from Plex" is off (the default). Plex is only the
     * stream's source: nothing is reported to it, and a stream choice it needs set on its part is put back (selectPlexStreams).
     */
    fun plexTwin(item: PlexItem): kotlinx.coroutines.Deferred<PlexTwin?>? {
        if (server?.isJellyfin != true || prefs.plexToken == null || !prefs.surroundFromPlex) return null
        twins[item.ratingKey]?.let { return it }
        val d = viewModelScope.async { runCatchingIo { findPlexTwin(item) } }
        twins[item.ratingKey] = d
        d.invokeOnCompletion { viewModelScope.launch { if (twins[item.ratingKey] === d && d.await() == null) twins.remove(item.ratingKey) } } // none found: asked again next time
        return d
    }

    private suspend fun findPlexTwin(item: PlexItem): PlexTwin? {
        val jf = server?.takeIf { s -> s.isJellyfin } ?: return null
        val ps = plexStandby ?: run {
            val token = prefs.plexToken ?: return null
            val list = plex.discoverServers(token)
            (list.firstOrNull { s -> s.id == prefs.serverId } ?: list.firstOrNull())?.also { s -> plexStandby = s }
        } ?: return null
        val found = if (item.isEpisode) {
            val show = item.grandparentRatingKey?.let { k -> jellyfin.metadata(jf, k) } ?: return null
            val plexShow = plexTitle(ps, show) ?: return null
            val season = plex.children(ps, plexShow.ratingKey).firstOrNull { x -> x.index == item.parentIndex } ?: return null
            sameEpisode(item, plex.children(ps, season.ratingKey))?.let { e -> plex.playable(ps, e.ratingKey) }
        } else plexTitle(ps, item)
        // The copy that is this file: the same length (another cut would put the resume point, subtitles and markers off).
        val file = item.media.firstOrNull()
        val at = found?.let { f -> file?.let { m -> twinMediaIndex(m, f.media) } }
        Log.i(
            TAG,
            "plex twin key=${item.ratingKey}: " + when {
                found == null -> "none"
                at == null -> "${found.ratingKey} on ${ps.name} has no copy of ${file?.parts?.firstOrNull()?.duration ?: "-"}ms " +
                    "(${found.media.joinToString { m -> "${m.parts.firstOrNull()?.duration ?: "-"}ms" }}): none"
                else -> "${found.ratingKey} media=$at of ${found.media.size} on ${ps.name}"
            },
        )
        return if (found != null && at != null) PlexTwin(ps, found, at) else null
    }

    // Plex converts its part's selected streams: a twin's stream may need its tracks selected there. Whatever was set is put
    // back once Plex has started the session (restorePlexStreams), so the user's other Plex apps keep their choice.
    /** Parts whose selection a twin's stream changed: part id → the selection to put back and the server. */
    private val plexRestores = HashMap<Long, Pair<PlexServer, StreamSelection>>()
    /** What a part with a restore pending has selected now (Shelf set it); without one, the part's selection is read fresh. */
    private val plexSelected = HashMap<Long, StreamSelection>()
    /** One selection request at a time, in order: a restore never overtakes the next session's selection, or the reverse. */
    private val plexSelectLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Selects [want] on [twin]'s part for the next session, when Plex has something else selected (read fresh first). Runs to
     * the end even if the caller is cancelled. False when it could not be set; true when set or already so.
     */
    suspend fun selectPlexStreams(twin: PlexTwin, want: StreamSelection): Boolean = viewModelScope.async {
        plexSelectLock.withLock {
            val partId = twin.part.id
            val now = plexSelected[partId] ?: runCatchingIo { plex.playable(twin.server, twin.item.ratingKey) }
                ?.media?.getOrNull(twin.mediaIndex)?.parts?.firstOrNull()?.let(::selectionOf)
                ?: selectionOf(twin.part)
            val change = selectionChange(now, want) ?: return@withLock true
            val ok = runCatchingIo { plex.setStreams(twin.server, partId, change.audio, change.subtitle) } != null
            Log.i(TAG, "plex streams part=$partId audio=${change.audio ?: "-"} subtitle=${change.subtitle ?: "-"} for a stream: ${if (ok) "set, to be put back to audio=${now.audio ?: "-"} subtitle=${now.subtitle ?: "-"}" else "failed"}")
            if (ok) {
                if (partId !in plexRestores) plexRestores[partId] = twin.server to now
                plexSelected[partId] = StreamSelection(change.audio ?: now.audio, change.subtitle ?: now.subtitle)
            }
            ok
        }
    }.await()

    val hasPlexStreamsToRestore: Boolean get() = plexRestores.isNotEmpty()

    /** Puts back every part selection a twin's stream changed (once Plex has started that session, or the player left). Fire and forget. */
    fun restorePlexStreams() {
        if (plexRestores.isEmpty()) return
        viewModelScope.launch {
            plexSelectLock.withLock {
                for ((partId, entry) in plexRestores.toList()) {
                    val (ps, before) = entry
                    val set = plexSelected[partId] ?: before
                    val back = selectionRestore(before, set)
                    val ok = back == null || runCatchingIo { plex.setStreams(ps, partId, back.audio, back.subtitle) } != null
                    Log.i(TAG, "plex streams part=$partId put back audio=${back?.audio ?: "-"} subtitle=${back?.subtitle ?: "-"}: ${if (ok) "done" else "failed, again later"}")
                    if (ok) { plexRestores.remove(partId); plexSelected.remove(partId) } // read fresh next time: the user may change it elsewhere
                }
            }
        }
    }

    /** The movie or show on [ps] that is [like] (by its IMDb/TMDB/TVDB ids), from a search for its title; null when there is none. */
    private suspend fun plexTitle(ps: PlexServer, like: PlexItem): PlexItem? {
        if (externalIds(like).isEmpty()) return null
        for (c in twinCandidates(like, plex.search(ps, like.title)).take(4)) {
            val full = plex.playable(ps, c.ratingKey) ?: continue
            if (sameTitle(like, full)) return full
        }
        return null
    }

    // ---------------- trailers ----------------

    /** What is known of [item]'s trailer without asking: its URL, "" for none, null for not looked up yet (or a day ago: see [stillKnown]). */
    fun knownTrailer(item: PlexItem): String? = trailerCache[item.titleOwnerKey]?.let { it.value ?: if (stillKnown(it, uptime())) "" else null }

    suspend fun trailerUrl(item: PlexItem): String? {
        val key = item.titleOwnerKey
        trailerCache[key]?.let { if (stillKnown(it, uptime())) return it.value }
        if (item.isCatalog) {
            val token = prefs.plexToken ?: return null
            val guid = item.guid ?: return null
            val url = try {
                plex.onlineTrailer(token, guid)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "trailer: ${safeError(e)}")
                return null // not "has none": asked again next time
            }
            trailerCache[key] = Looked(url, uptime())
            return url
        }
        val s = server ?: return null
        var failed = false
        suspend fun ask(block: suspend () -> String?): String? = try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "trailer: ${safeError(e)}")
            failed = true
            null
        }
        val url = ask {
            val extras = clientFor(s).extras(s, key)
            val t = extras.firstOrNull { it.subtype == "trailer" || it.extraType == 1 } ?: extras.firstOrNull()
            val part = t?.media?.firstOrNull()?.parts?.firstOrNull()
            when {
                part == null -> null
                part.key.startsWith("http") -> part.key
                else -> clientFor(s).directPlayUrl(s, part)
            }
        }
            ?: ask {
                // No trailer files on the server: use Plex's online trailer for this title (Jellyfin's: when it is on the Watchlist).
                val guid = if (s.isJellyfin) watchlist.listedAs(item)?.guid
                else (if (key == item.ratingKey) item.guid else null) ?: plex.metadata(s, key)?.guid
                val token = prefs.plexToken ?: s.token.takeIf { !s.isJellyfin }
                if (guid == null || token == null) null else plex.onlineTrailer(token, guid)
            }
        // No answer is not "has none": asked again the next time.
        if (server != s) return null // the URL is the server's that was left (its address, its token)
        if (url != null || !failed) trailerCache[key] = Looked(url, uptime())
        return url
    }

    /** The trailer on screen with sound; null = none. */
    var trailer by mutableStateOf<TrailerShow?>(null); private set
    private var trailerJob: Job? = null
    /** The press [pressTrailer] is looking up: its title, and the screen and the tile it was made on. */
    private var trailerPress: Triple<String, Screen, String?>? = null

    /** The title whose trailer was just watched: its page does not start it muted again, and ignores a first quick OK. */
    var afterTrailer by mutableStateOf<String?>(null)
    private var afterTrailerAt = 0L

    /** An OK on [key]'s page this soon after its trailer was meant for the trailer: it must start nothing. */
    fun justAfterTrailer(key: String): Boolean =
        afterTrailer == key && android.os.SystemClock.elapsedRealtime() - afterTrailerAt < DOUBLE_PRESS_MS

    /** The trailer of [item] (an online title) and its button's words, for its page and its menu alike. */
    fun trailerWay(item: PlexItem): TrailerWay =
        trailerWay(knownTrailer(item), watchlist.youtubeTrailer(item.ratingKey), item.title, item.year)

    /**
     * Trailer on the page or in the menu of a title that is not in the library: Plex's own, else the one Seerr names, else
     * YouTube's search ([trailerWay]). What was not heard yet is waited for.
     */
    fun playTrailer(item: PlexItem, fromPage: Boolean) {
        if (fromPage && youtubeJustLeft(item.ratingKey)) return
        pressTrailer(item) { stillHere ->
            val slow = viewModelScope.launch { delay(SAY_LOOKING_MS); if (stillHere()) say("Looking for the trailer of ${item.title}") }
            try {
                val url = trailerUrl(item)
                if (url != null || knownTrailer(item) != "") {
                    if (stillHere()) openPlexTrailer(item, url, fromPage)
                    return@pressTrailer
                }
                val id = youtubeTrailer(item.ratingKey)
                if (!stillHere()) return@pressTrailer
                if (id != "") openYoutube(item, id, fromPage)
                else (trailerWay("", "", item.title, item.year).from as? TrailerFrom.Search)?.let { openInYoutubeApp(it.url) }
            } finally {
                slow.cancel()
            }
        }
    }

    /** The video Seerr names for [key], "" for none (or no Seerr, or none that answers in time). */
    private suspend fun youtubeTrailer(key: String): String {
        watchlist.forgetFailedRead(key)
        watchlist.youtubeTrailer(key)?.let { return it }
        // The page may have asked already: whichever answer comes first. This one goes on after the wait: the page shows what it brings.
        viewModelScope.launch { watchlist.askTrailer(key) }
        return withTimeoutOrNull(SEERR_WAIT_MS) { snapshotFlow { watchlist.youtubeTrailer(key) }.filterNotNull().first() }.orEmpty()
    }

    private fun openInYoutubeApp(url: String) {
        if (!apps.openUrl(url, "com.google.android.youtube.tv")) say("No app on this TV can open YouTube")
    }

    private fun openYoutube(item: PlexItem, id: String, fromPage: Boolean) {
        if (!YoutubePlayer.available()) return openInYoutubeApp(youtubeWatchUrl(id))
        ambientTrailer = null // one decoder at a time
        spotlight = item
        show(TrailerShow(item.ratingKey, item, url = null, fromPage, hops = false, youtube = id))
        push(Screen.Trailer)
    }

    /** YouTube's player is (or is about to be) on screen: nothing of Shelf's is drawn over it, that is YouTube's condition. */
    val youtubeOnScreen: Boolean get() = screen == Screen.Trailer && trailer?.youtube != null

    /** An OK this soon after a YouTube trailer closed was meant for it (pause, as it ended): it must not start it again. */
    private fun youtubeJustLeft(key: String): Boolean = afterYoutube && justAfterTrailer(key)
    private var afterYoutube = false

    /** [show] cannot be played here. [toApp]: YouTube's own app has it, and opens unless the person has left meanwhile. */
    fun youtubeFailed(show: TrailerShow, toApp: Boolean) {
        val id = show.youtube ?: return
        if (trailer !== show || screen != Screen.Trailer || !foreground) return
        closeTrailer() // first: Back from the YouTube app then comes to where the trailer was opened
        if (toApp) openInYoutubeApp(youtubeWatchUrl(id)) else say("This trailer can't be played")
    }

    fun openTrailer(item: PlexItem, fromPage: Boolean) = pressTrailer(item) { stillHere ->
        val url = trailerUrl(item)
        if (stillHere()) openPlexTrailer(item, url, fromPage)
    }

    /**
     * A press on a trailer: [open] looks it up and opens it, unless the person has moved on, or the TV went to sleep,
     * meanwhile (its argument then says false): nothing starts playing by itself later.
     */
    private fun pressTrailer(item: PlexItem, open: suspend (stillHere: () -> Boolean) -> Unit) {
        val from = screen
        val tile = focus.place()
        val press = Triple(item.ratingKey, from, tile)
        if (trailerJob?.isActive == true && trailerPress == press) return
        trailerJob?.cancel() // another title's, slow to answer, or made elsewhere, where it no longer opens: the last press counts
        trailerPress = press
        trailerJob = viewModelScope.launch { open { foreground && screen == from && menuFor == null && focus.place() == tile } }
    }

    private fun openPlexTrailer(item: PlexItem, url: String?, fromPage: Boolean) {
        if (url == null) {
            // "" is an answer (none there); anything else is none yet.
            say(if (knownTrailer(item) == "") "Plex has no trailer for ${item.title}" else "The trailer of ${item.title} did not load. Try again.")
            return
        }
        spotlight = item
        val listed = if (item.isCatalog) item.takeIf { watchlist.onList(it.ratingKey) } else watchlist.listedAs(item)
        show(TrailerShow(listed?.ratingKey ?: item.ratingKey, item, url, fromPage, hops = listed != null))
        push(Screen.Trailer)
    }

    private var aheadJob: Job? = null

    /** Puts [show] on, and looks for the next title that has a trailer: what the screen says of it is true, and Right starts it at once. */
    private fun show(show: TrailerShow) {
        trailer = show
        aheadJob?.cancel()
        if (!show.hops) return
        aheadJob = viewModelScope.launch {
            val list = watchlist.items
            val at = list.indexOfFirst { it.ratingKey == show.key }
            if (at >= 0) show.next = list.drop(at + 1).any { trailerUrl(watchlist.heldItem(it.ratingKey) ?: it) != null }
        }
    }

    /** Right / Left: the next or previous title of the Watchlist that has a trailer; no wrap. */
    fun hopTrailer(step: Int) {
        val show = trailer ?: return
        if (!show.hops || trailerJob?.isActive == true) return
        val list = watchlist.items
        val at = list.indexOfFirst { it.ratingKey == show.key }
        if (at < 0) return
        trailerJob = viewModelScope.launch {
            var i = at + step
            while (i in list.indices) {
                val title = list[i]
                val item = watchlist.heldItem(title.ratingKey) ?: title
                val url = trailerUrl(item)
                if (trailer !== show) return@launch
                if (url != null) {
                    spotlight = item
                    show(TrailerShow(title.ratingKey, item, url, show.fromPage, hops = true))
                    // Home's row goes along, so leaving lands on the title watched last (a tile of another row keeps its place).
                    if (focus.lastKey(Screen.Home.toString())?.startsWith("wl:") == true) {
                        focus.remember(Screen.Home.toString(), watchlistTile(title.ratingKey))
                        revealInWatchlist = title.ratingKey
                    }
                    // Back goes to the title playing now.
                    if (show.fromPage && stack.getOrNull(stack.lastIndex - 1) is Screen.Detail) {
                        seed(item)
                        val page = Screen.Detail(item.ratingKey)
                        focus.forget(page.toString())
                        stack[stack.lastIndex - 1] = page
                    }
                    return@launch
                }
                i += step
            }
        }
    }

    /** The trailer would not play: looked up once more, then said and left. */
    fun trailerFailed() {
        val show = trailer ?: return
        trailerCache.remove(show.item.titleOwnerKey)
        fun giveUp() { say("This trailer can't be played"); closeTrailer() }
        if (show.attempt > 0) return giveUp()
        viewModelScope.launch {
            val url = trailerUrl(show.item)
            if (trailer !== show) return@launch
            if (url == null) giveUp()
            else show(TrailerShow(show.key, show.item, url, show.fromPage, show.hops, attempt = 1))
        }
    }

    /**
     * Leaves the trailer: Back goes where it was opened from (the title's page, or Home on its tile); its own end
     * ([ended]) always to the title's page.
     */
    fun closeTrailer(ended: Boolean = false) {
        trailerJob?.cancel() // one still being looked up must not open later
        val show = trailer ?: return
        dropTrailer()
        if (screen != Screen.Trailer) return
        // Deleted meanwhile: what lies under the trailer took the place of its page ([filmGone]), and that one must not come back.
        if (isDeleted(show.item)) {
            stack.removeAt(stack.lastIndex)
            return enterNew(screen)
        }
        val page = Screen.Detail(show.item.ratingKey)
        val under = stack.getOrNull(stack.lastIndex - 1)
        if (show.fromPage || ended) {
            afterTrailer = show.item.ratingKey
            afterTrailerAt = android.os.SystemClock.elapsedRealtime()
            afterYoutube = show.youtube != null
            seed(show.item, overwrite = false)
            if (under == page) back() else replaceTop(page)
        } else {
            back()
        }
    }

    private fun dropTrailer() {
        trailerJob?.cancel()
        aheadJob?.cancel()
        trailer = null
        ambientTrailer = null
    }

    /** A title the Watchlist row is to scroll to (Back from its trailer, opened from Home's menu). */
    var revealInWatchlist by mutableStateOf<String?>(null)

    // ---------------- download ----------------

    /** The shows whose seasons are being read. */
    private val asking = HashSet<String>()

    /** Download (or Undo) on a title's page: a movie counts down at once, a show asks which seasons first. */
    fun download(item: PlexItem) = download(item, screen, focus.place())

    /** [from] and [tile]: where Download was pressed. The question opens there only; a press that leads nowhere is said. */
    private fun download(item: PlexItem, from: Screen, tile: String?) {
        val key = item.ratingKey
        // The second half of a double press, also when the first has opened the question already.
        if (watchlist.justPressed(key) || (menuChoices != null && menuFor?.ratingKey == key)) return
        if (watchlist.isCounting(key) || !item.isShow) return watchlist.press(key)
        if (!asking.add(key)) return
        viewModelScope.launch {
            try {
                val choices = watchlist.seasonsFor(key) ?: return@launch
                when {
                    choices.isEmpty() -> say("Every season of ${item.title} is there or already requested")
                    choices.size == 1 -> watchlist.press(key, choices[0].seasons)
                    screen == from && menuFor == null && foreground && focus.place() == tile -> openChoices(
                        item, choices.map { c -> MenuAction(c.label) { menuFor = null; watchlist.press(key, c.seasons) } },
                    )
                    // Moved on while Seerr was asked: a question about another title would only get in the way.
                    else -> say("Nothing requested yet: choose the seasons of ${item.title} on its page")
                }
            } finally {
                asking.remove(key)
            }
        }
    }

    private fun downloadFromMenu(item: PlexItem) {
        val key = item.ratingKey
        // Not signed in yet: the title's page names the host before anything is sent there.
        if (watchlist.link != SeerrLink.CONNECTED) return details(item)
        val from = screen
        val tile = focus.place()
        viewModelScope.launch {
            watchlist.prepare(key)
            val state = watchlist.downloadState(key)
            if (state != DownloadState.CanAsk && state !is DownloadState.Failed) {
                val why = when (state) {
                    DownloadState.InLibrary -> "is already in your library"
                    DownloadState.Sending, DownloadState.WaitingForApproval, DownloadState.Requested -> "is already requested"
                    is DownloadState.Counting -> "downloads in ${counted(state.secondsLeft, "second")}"
                    is DownloadState.Downloading -> "is already downloading"
                    DownloadState.Downloaded -> "is already downloaded"
                    DownloadState.DeleteOpen -> "may have been deleted a moment ago. Shelf is finding out"
                    DownloadState.Checking -> "cannot be checked against your library right now"
                    else -> "cannot be downloaded from here"
                }
                say("${item.title} $why")
                return@launch
            }
            download(item, from, tile)
        }
    }

    // ---------------- delete a film ----------------

    /** [item] of the library shown is a film Shelf had deleted. */
    fun isDeleted(item: PlexItem): Boolean = server?.let { deletedFilms.of(it, item) } != null

    private fun withoutDeleted(s: PlexServer, home: HomeContent): HomeContent {
        fun List<PlexItem>.left() = filter { deletedFilms.of(s, it) == null }
        return home.copy(upNext = home.upNext.left(), recent = home.recent.mapNotNull { r -> r.items.left().takeIf { it.isNotEmpty() }?.let { LibraryShelf(r.section, it) } })
    }

    /** [home] with every title where it was left, also where [s] does not know it yet. */
    private fun asLeft(s: PlexServer, home: HomeContent): HomeContent {
        val owed = reports.owedTo(s).takeIf { it.isNotEmpty() } ?: return home
        val of = owed.associateBy { it.item.ratingKey }
        return home.copy(
            upNext = upNextOwed(home.upNext, owed, manyOfAShow = s.isJellyfin),
            recent = home.recent.map { r -> LibraryShelf(r.section, r.items.map { withOwed(it, of[it.ratingKey]) }) },
        )
    }

    fun mayDelete(item: PlexItem): Boolean = mayDelete(item, server, prefs.serverId, watchlist.signedIn)

    /** True while the card opened by [openChoices] as number [seq] is still the one on screen. */
    private fun stillAsked(item: PlexItem, seq: Int) = menuFor === item && menuSeq == seq

    /** The film whose page is on screen, and what came of its delete: there until the next press on Delete, or until the page is left. */
    private var deleteSaid by mutableStateOf<Pair<Screen, String>?>(null)

    /** [text] about the delete of [item]: on its page while that is on screen, anywhere else in a notice. Never a card. */
    private fun tellDelete(s: PlexServer, item: PlexItem, text: String) {
        val page = Screen.Detail(item.ratingKey)
        if (screen == page && server?.id == s.id) deleteSaid = page to text else say(text)
    }

    fun isDeleting(item: PlexItem): Boolean = server?.let { deletion.isDeleting(it, item) } == true

    /** The line about its delete on the page of [item]. */
    fun deleteLine(item: PlexItem): String =
        if (isDeleting(item)) deletingLine(item) else deleteSaid?.takeIf { it.first == Screen.Detail(item.ratingKey) }?.second.orEmpty()

    /** A card that closes by itself: an OK meant for it must not press what has the focus then, nor one that is down already ([pressedBeforeClose]). */
    private fun closeMenuUnasked() {
        menuFor = null
        menuRunAt = android.os.SystemClock.uptimeMillis()
        unaskedAt = menuRunAt
    }

    private var unaskedAt = -1L

    /** The key that went down at [downTime] was meant for a card that has closed by itself since. */
    fun pressedBeforeClose(downTime: Long): Boolean = downTime <= unaskedAt

    /**
     * Delete was pressed on [item], in its menu or on its page. It never deletes: it opens a card, or turns the open menu into
     * one, that asks Seerr about the film and then puts the question. Every step's first answer changes nothing.
     */
    fun askDelete(item: PlexItem) {
        val s = server ?: return
        if (!mayDelete(item)) return
        deleteSaid = null
        deletion.busyLine(s, item)?.let { menuFor = null; tellDelete(s, item, it); return }
        val cancel = MenuAction("Cancel") { menuFor = null }
        when (watchlist.link) {
            SeerrLink.CONNECTED -> askSeerr(item)
            // The Plex token goes to the host the card names, after a press on it.
            SeerrLink.FOUND -> {
                val base = watchlist.found?.base ?: return
                openChoices(item, listOf(cancel, MenuAction("Connect") { connectToDelete(item, base) }), connectToDeleteLine(watchlist.host))
            }
            SeerrLink.NONE -> openChoices(item, listOf(cancel, MenuAction("Connect Seerr") { menuFor = null; push(Screen.Seerr) }), NO_SEERR_TO_DELETE)
        }
    }

    private fun connectToDelete(item: PlexItem, base: String) {
        val s = server ?: return
        openChoices(item, listOf(MenuAction("Cancel") { menuFor = null }), "Signing in to Seerr")
        val seq = menuSeq
        viewModelScope.launch {
            val ok = watchlist.connect(base)
            if (!stillAsked(item, seq)) return@launch
            if (ok) return@launch askSeerr(item)
            closeMenuUnasked()
            tellDelete(s, item, watchlist.seerrError ?: "Seerr did not answer. Check that it is on.")
        }
    }

    private fun askSeerr(item: PlexItem) {
        val s = server ?: return
        openChoices(item, listOf(MenuAction("Cancel") { menuFor = null }), "Asking Seerr about this film")
        val seq = menuSeq
        viewModelScope.launch {
            val answer = deletion.ask(s, item)
            if (!stillAsked(item, seq)) return@launch // closed meanwhile: that was a no
            when (answer) {
                is DeleteAsked.No -> { closeMenuUnasked(); tellDelete(s, item, answer.why) }
                is DeleteAsked.Question -> openChoices(
                    item, listOf(MenuAction("Cancel") { menuFor = null }, MenuAction("Delete") { menuFor = null; delete(answer.plan) }), answer.text,
                )
            }
        }
    }

    /** The question was answered. It goes on whatever the person does meanwhile, and says how it ended. */
    private fun delete(plan: DeletePlan) {
        viewModelScope.launch {
            val done = deletion.delete(plan)
            if (done is DeleteDone.Open) tellDelete(plan.server, plan.film, done.why) else deleteSettled(plan, done)
            if (done is DeleteDone.No) refresh(force = true)
        }
    }

    /** How a delete ended, at once or minutes later: nobody may be at its page any more. */
    private fun deleteSettled(plan: DeletePlan, done: DeleteDone) {
        when (done) {
            is DeleteDone.Done -> {
                if (server?.id == plan.server.id) filmGone(plan.film, done.guid)
                say(deletedLine(plan.film))
            }
            is DeleteDone.No -> tellDelete(plan.server, plan.film, done.why)
            is DeleteDone.Open -> {}
        }
    }

    /**
     * [film] was deleted: it leaves everything that shows it now, not with the next answer of a server that has yet to notice.
     * Its page becomes the page of a title that is not in the library ([guid]: what Plex online calls it), or closes.
     */
    private fun filmGone(film: PlexItem, guid: String?) {
        val s = server ?: return
        val key = film.ratingKey
        if (menuFor?.ratingKey == key) closeMenuUnasked()
        val home = withoutDeleted(s, HomeContent(continueWatching, recent, sections))
        continueWatching = home.upNext
        recent = home.recent
        // The file for the next start: only a whole Home of this server is ever in it, less this film.
        savedSnapshot?.takeIf { it.server?.id == s.id }?.let { saved ->
            saveHome(s, withoutDeleted(s, HomeContent(saved.continueWatching, saved.recent.map { LibraryShelf(it.section, it.items) }, saved.sections)))
        }
        for ((grid, titles) in libraryCache.toMap()) titles.filterNot(::isDeleted).let { if (it.size != titles.size) libraryCache[grid] = it }
        lastSearch?.let { found ->
            val before = (found.library + found.online).map { "q" + it.ratingKey }
            val left = SearchResults(found.query, found.library.filterNot(::isDeleted), found.online, found.whole)
            // Search under this page is not composed: its focus is handed on here.
            focusAfterRemoval(before, "q$key", (left.library + left.online).map { "q" + it.ratingKey })?.let { focus.gone(Screen.Search.toString(), "q$key", it) }
            lastSearch = left
        }
        playableCache.remove(key); detailSeeds.remove(key)
        if (engine?.holds(key) == true) engine?.drop()
        val page = watchlist.catalogFor(film.copy(guid = guid))?.copy(
            thumb = film.thumb, art = film.art, summary = film.summary, tagline = film.tagline, contentRating = film.contentRating, duration = film.duration,
            genres = film.genres, roles = film.roles, directors = film.directors, images = film.images, ratings = film.ratings,
        )?.also(watchlist::seed)
        if (page != null) headerRoom[key]?.let { headerRoom[page.ratingKey] = it }
        closePage(Screen.Detail(key), page?.let { Screen.Detail(it.ratingKey) })
        dataVersion++
        refresh(force = true)
    }

    /** [page] leaves the back stack, with [instead] in its place unless that is what lies next to it. */
    private fun closePage(page: Screen, instead: Screen?) {
        val top = screen
        for (i in stack.indices.reversed()) {
            if (stack[i] != page) continue
            if (instead == null || stack.getOrNull(i - 1) == instead || stack.getOrNull(i + 1) == instead) stack.removeAt(i) else stack[i] = instead
        }
        if (screen != top) { if (screen == instead) enterNew(screen) else focus.enter(screen) }
    }

    /** A film that was taken for deleted is there: the lists are read again, with it. */
    private fun filmIsBack(s: PlexServer, item: PlexItem, told: Boolean) {
        if (server?.id != s.id) return
        if (told) say(stillThereLine(item))
        libraryLoads.clear()
        dataVersion++
        serverBack++
        refresh(force = true)
    }

    // ---------------- hold-OK menu ----------------

    /** Said by name: on a tile little or nothing shows it, and the wrong title may have had the focus. */
    private fun setListedFromMenu(item: PlexItem, on: Boolean) {
        menuFor = null
        say(if (on) "${item.title} added to the Watchlist" else "${item.title} removed from the Watchlist")
        watchlist.setListed(item, on)
    }

    private fun catalogActions(item: PlexItem): List<MenuAction> {
        if (!watchlist.signedIn) return emptyList()
        val key = item.ratingKey
        val list = mutableListOf<MenuAction>()
        val way = trailerWay(item)
        list += MenuAction(if (way.from is TrailerFrom.Search) way.label else "Play Trailer") { menuFor = null; playTrailer(item, fromPage = screen == Screen.Detail(key)) }
        if (watchlist.isCounting(key)) list += MenuAction("Undo Download") {
            menuFor = null
            if (!watchlist.undo(key)) say("Too late to undo ${item.title}. Cancel it in Seerr.")
        }
        else if (watchlist.mayDownload(key)) list += MenuAction("Download") { menuFor = null; downloadFromMenu(item) }
        val add = !watchlist.onList(key)
        list += MenuAction(if (add) "Add to Watchlist" else "Remove from Watchlist") { setListedFromMenu(item, add) }
        return list
    }

    fun menuActions(item: PlexItem): List<MenuAction> {
        if (item.isCatalog) return catalogActions(item)
        val s = server ?: return emptyList()
        fun act(block: suspend () -> Unit) {
            menuFor = null
            watchedShow = null; untold = null // what is marked now counts, and the person stays where they are
            viewModelScope.launch {
                runCatching { block() }
                    .onSuccess {
                        reports.drop(s, item) // newer than where it was left
                        // Open pages and grids reload on dataVersion, but the refresh below only bumps it when Home's own rows changed:
                        // a title outside them (an old movie, an episode on its show's page) would keep its old mark.
                        playableCache.clear()
                        dataVersion++
                    }
                    .onFailure {
                        Log.w(TAG, "menu action: ${safeError(it)}")
                        say("${item.headline} was not changed. Try again.")
                    }
                refresh(force = true)
            }
        }
        val list = mutableListOf<MenuAction>()
        val playable = !item.isShow && !item.isSeason
        val resume = playable && (item.viewOffset ?: 0L) > 0L
        // The menu never repeats what a plain OK does on the tile (see openMenu), and leads with the likeliest other step:
        // where OK plays, the way to the page (on Home) or Play from Beginning (on a title page); where OK opens the page, Play.
        if (menuOkPlays) {
            // On a title page the item is already shown there (or is one of its episodes): no way-there action.
            if (screen !is Screen.Detail) {
                list += if (item.isEpisode) MenuAction("Go to Show") { menuFor = null; details(item) }
                else MenuAction("Details") { menuFor = null; details(item) }
            }
        } else if (playable) {
            list += MenuAction(if (resume) "Resume" else "Play") { menuFor = null; play(item) }
        }
        if (resume) list += MenuAction("Play from Beginning") { menuFor = null; play(item, fromStart = true) }
        val c = clientFor(s)
        val mark = if (item.watched) MenuAction("Mark as Unwatched") { act { c.markUnwatched(s, item.ratingKey) } }
        else MenuAction("Mark as Watched") { act { c.markWatched(s, item.ratingKey) } }
        // A show or a season is many episodes, and the place in the series goes with them: asked first, the harmless answer first.
        list += if (playable) mark else MenuAction(mark.label) {
            openChoices(item, listOf(MenuAction("Cancel") { menuFor = null }, mark), markAllQuestion(item, watched = !item.watched))
        }
        if (continueWatching.any { it.ratingKey == item.ratingKey } && c.canRemoveFromContinueWatching(item)) {
            list += MenuAction("Remove from Up Next") { act { c.removeFromContinueWatching(s, item.ratingKey) } }
        }
        // With the row off (or no Plex sign-in) the menu is as it was.
        if (watchlist.visible && (item.isMovie || item.isShow)) {
            val listed = watchlist.listedAs(item)
            if (listed != null) {
                if (knownTrailer(item) != "") list += MenuAction("Play Trailer") { menuFor = null; openTrailer(item, fromPage = screen is Screen.Detail) }
                list += MenuAction("Remove from Watchlist") { setListedFromMenu(listed, false) }
            } else if (!menuOkPlays && watchlist.catalogFor(item) != null) {
                list += MenuAction("Add to Watchlist") {
                    menuFor = null
                    say("${item.title} added to the Watchlist")
                    watchlist.addFromLibrary(item)
                }
            }
        }
        // The last one: it only asks.
        if (mayDelete(item)) list += MenuAction("Delete") { askDelete(item) }
        return list
    }

    override fun onCleared() {
        val _ = runCatching { getApplication<Application>().getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) }
        socket?.cancel()
        engine?.release()
        super.onCleared()
    }

    /** Select on a content tile: episodes/movies play, shows/seasons open details. */
    fun open(item: PlexItem) {
        when {
            item.isCatalog -> details(item)
            item.isShow -> { seed(item); push(Screen.Detail(item.ratingKey)) }
            item.isSeason -> {
                seedFromSeason(item)
                push(Screen.Detail(item.parentRatingKey ?: item.ratingKey))
            }
            else -> play(item)
        }
    }

    private val detailSeeds = HashMap<String, PlexItem>()
    fun seedFor(ratingKey: String): PlexItem? = detailSeeds[ratingKey]

    /** Every detail page starts from some item so its header is there on the first frame; a fuller seed is never replaced by a thinner one. */
    private fun seed(item: PlexItem, overwrite: Boolean = true) {
        if (overwrite || item.ratingKey !in detailSeeds) detailSeeds[item.ratingKey] = item
    }

    private fun seedFromSeason(season: PlexItem) {
        val show = season.parentRatingKey ?: return
        seed(PlexItem(ratingKey = show, type = "show", title = season.parentTitle ?: "", thumb = season.parentThumb), overwrite = false)
    }

    /** Long-press on a content tile: always go to details (show for episodes). */
    fun details(item: PlexItem) {
        if (item.isCatalog) watchlist.seed(item)
        val key = when {
            item.isEpisode -> item.grandparentRatingKey ?: item.ratingKey
            item.isSeason -> item.parentRatingKey ?: item.ratingKey
            else -> item.ratingKey
        }
        when {
            item.isEpisode -> item.grandparentRatingKey?.let { show ->
                // The episode's show, as far as the episode knows it.
                seed(
                    PlexItem(
                        ratingKey = show, type = "show", title = item.grandparentTitle ?: "",
                        thumb = item.grandparentThumb, art = item.grandparentArt,
                    ),
                    overwrite = false,
                )
            }
            item.isSeason -> seedFromSeason(item)
            else -> seed(item)
        }
        if (key == item.ratingKey) seed(item, overwrite = false) // an episode or a season that names no show: its page is its own
        push(Screen.Detail(key))
    }

    // Must stay below every property declaration: initializers run in source order.
    init {
        loadApps()
        restoreSnapshot()
        viewModelScope.launch { dev.shelf.tv.data.DebugProps.refresh() } // the adb test hooks (debug.shelf.noaudio)
        // Focus resting on a movie/episode warms the metadata the player would wait for.
        viewModelScope.launch {
            snapshotFlow { spotlight }.collectLatest { s ->
                delay(500)
                // A title that is not in the library has a trailer to know of instead of metadata to play.
                if (s != null) { if (s.isCatalog) trailerUrl(s) else prefetchPlayable(s) }
            }
        }
        viewModelScope.launch { snapshotFlow { server }.collect { watchlist.onServer(it) } }
        // While Home is open the Watchlist is read again every minute (further apart after failures).
        viewModelScope.launch {
            snapshotFlow { screen == Screen.Home && foreground }.collectLatest { active ->
                if (!active) return@collectLatest
                while (true) { delay(watchlist.pollDelay()); watchlist.refresh() }
            }
        }
        // What Seerr is working on: asked on Home and on a title's page, again only while something is on its way.
        viewModelScope.launch {
            snapshotFlow { SeerrWatch(foreground, screen, watchlist.hasInFlight, watchlist.session != null) }.collectLatest { w ->
                val onTitle = w.screen is Screen.Detail && isCatalogKey(w.screen.ratingKey)
                if (!w.foreground || !w.connected || (w.screen != Screen.Home && !onTitle)) return@collectLatest
                watchlist.loadInfo()
                watchlist.readInFlight()
                while (watchlist.hasInFlight) {
                    delay(if (onTitle) SEERR_POLL_PAGE_MS else SEERR_POLL_HOME_MS)
                    watchlist.readInFlight()
                }
            }
        }
        // Focus resting on a Home tile preloads what OK would start. The dwell restarts on every focus move, so key repeat across a row starts nothing.
        viewModelScope.launch {
            snapshotFlow { Triple(spotlight, screen == Screen.Home && foreground, dataVersion) }.collectLatest { (s, active, _) ->
                if (s == null || !active) return@collectLatest
                delay(HOME_PRELOAD_DWELL_MS)
                preloadHome(s)
            }
        }
        // A preload lives only while its owner is the top screen (or the player it hands over to): Home for a tile's,
        // its page for a title page's. A page that opens from a Home tile gets a moment to adopt that tile's preload.
        viewModelScope.launch {
            snapshotFlow { screen }.collectLatest { s ->
                when (s) {
                    is Screen.Player -> {}
                    Screen.Home -> engine?.drop(HOME_PRELOAD)
                    is Screen.Detail -> {
                        engine?.drop(s.ratingKey, HOME_PRELOAD)
                        delay(ADOPT_WINDOW_MS)
                        engine?.drop(s.ratingKey)
                    }
                    else -> engine?.drop()
                }
            }
        }
        // What a film's page said of its delete goes when the page is left.
        viewModelScope.launch { snapshotFlow { screen }.collect { if (deleteSaid?.first != it) deleteSaid = null } }
        // A deleted film whose file is there after all: looked for at the start, and whenever the server is back.
        viewModelScope.launch {
            snapshotFlow { (plexState as? PlexState.Ready)?.server to serverBack }.collect { (s, _) -> s?.let(deletion::lookAt) }
        }
        connect()
        watchNetwork()
    }

    companion object {
        private const val TAG = "Shelf"
        /** A refresh nobody forced comes this long after the last one at the earliest. */
        private const val REFRESH_GAP_MS = 15_000L
        /** A time before any elapsedRealtime. */
        private const val NEVER = Long.MIN_VALUE / 2
        /** Resting this long on a Home tile starts its preload. */
        private const val HOME_PRELOAD_DWELL_MS = 1_000L
        /** How often what Seerr is downloading is asked about. */
        private const val SEERR_POLL_HOME_MS = 45_000L
        private const val SEERR_POLL_PAGE_MS = 15_000L
        /** How long a press on Trailer waits for Seerr's answer before it goes to YouTube's search; after a moment it is said. */
        private const val SEERR_WAIT_MS = 10_000L
        private const val SAY_LOOKING_MS = 1_000L
        /** How long a title page may take to decide whether its Play target is the preload it opened over. */
        private const val ADOPT_WINDOW_MS = 4_000L
        /** Episodes per metadata request when fetching their IMDb scores. */
        private const val EPISODE_SCORE_BATCH = 10
        private val NEVER_DEFAULT = setOf(
            "com.amazon.amazonvideo.livingroom",
            "com.google.android.play.games",
            "com.android.vending",
            "com.google.android.youtube.tvmusic",
            "com.google.android.katniss",
        )
    }
}
