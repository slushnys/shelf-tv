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
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data class Detail(val ratingKey: String) : Screen
    data object Login : Screen
    data object Settings : Screen
    data object ManageApps : Screen
    data object Search : Screen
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

data class LibraryShelf(val section: PlexSection, val items: List<PlexItem>)


/** Hold-OK menu entry. */
data class MenuAction(val label: String, val run: () -> Unit)

class ShelfViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val plex = PlexClient(prefs.clientId)
    val apps = AppsRepo(app)
    private val cache = dev.shelf.tv.data.HomeCache(app)

    // navigation: simple back stack
    val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen: Screen get() = stack.last()
    fun push(s: Screen) { stack.add(s); focus.enter(s) }
    fun back(): Boolean = if (stack.size > 1) {
        stack.removeAt(stack.lastIndex); focus.enter(screen); true
    } else false
    fun goHome() {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        focus.enter(screen)
    }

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

    /** Bumped after a refresh that changed the content, so open screens can reload their data. */
    var dataVersion by mutableStateOf(0); private set


    /** True while the player is leaving towards Home (Home is drawn underneath). */
    var playerExiting by mutableStateOf(false)

    /** Set when the player already revealed Home: the layer then leaves without a fade. */
    var playerFolded = false

    /** Bumped when the player returns to Home: Up Next jumps back to its first card. */
    var upNextToStart by mutableStateOf(0)

    /** Extra zoom on Home while it settles in after the player (1 = none). */
    var homeZoom by androidx.compose.runtime.mutableFloatStateOf(1f)

    /**
     * Plex orders Up Next by last watched: move the title just watched to the front now (with
     * its new position) so Home already shows the order the next refresh will bring.
     */
    fun promoteInUpNext(item: PlexItem, atMs: Long) {
        val i = continueWatching.indexOfFirst { it.ratingKey == item.ratingKey }
        if (i < 0) return
        val moved = continueWatching[i].copy(viewOffset = atMs)
        continueWatching = listOf(moved) + continueWatching.filterIndexed { j, _ -> j != i }
        upNextToStart++
    }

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
        tab = 0
        goHome()
        homeReset++
        focus.pending = FocusMemory.DEFAULT
        continueWatching.firstOrNull()?.let { spotlight = it }
    }

    // playable() prefetch: focus dwelling on a title warms the metadata the player waits for.
    private class PrefetchedPlayable(val at: Long, val version: Int, val result: kotlinx.coroutines.Deferred<PlexItem?>)
    private val playableCache = HashMap<String, PrefetchedPlayable>()
    private val playableTtlMs = 60_000L

    private fun PrefetchedPlayable.fresh() =
        android.os.SystemClock.elapsedRealtime() - at <= playableTtlMs && version == dataVersion

    /** Starts fetching [item]'s playback metadata (movies/episodes only); [playable] picks it up while fresh. */
    fun prefetchPlayable(item: PlexItem) {
        if (!item.isMovie && !item.isEpisode) return
        val s = server ?: return
        playableCache.entries.removeAll { !it.value.fresh() }
        if (playableCache.containsKey(item.ratingKey)) return
        if (playableCache.size >= 4) playableCache.entries.minByOrNull { it.value.at }?.let { playableCache.remove(it.key) }
        playableCache[item.ratingKey] = PrefetchedPlayable(
            android.os.SystemClock.elapsedRealtime(), dataVersion,
            viewModelScope.async { runCatchingIo { plex.playable(s, item.ratingKey) } },
        )
    }

    /** True while a fresh prefetch of [ratingKey] is waiting for [playable] (the player's start timing logs it). */
    fun hasPrefetched(ratingKey: String): Boolean = playableCache[ratingKey]?.fresh() == true

    /**
     * Metadata for playback. A fresh prefetch is used once (never a stale viewOffset: entries die
     * after a minute, on every refresh and every playback report); otherwise a plain fetch.
     */
    suspend fun playable(ratingKey: String): PlexItem? {
        val s = server ?: return null
        val hit = playableCache.remove(ratingKey)
        if (hit != null && hit.fresh()) hit.result.await()?.let { return it }
        return plex.playable(s, ratingKey)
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
        foreground = on
        if (!on) engine?.drop()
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
        if (!target.isMovie && !target.isEpisode) return
        preload(HOME_PRELOAD, target) { screen == Screen.Home }
    }

    private suspend fun preload(owner: String, target: PlexItem, stillWanted: () -> Boolean) {
        if (!prefs.preload || prefs.playWithPlexApp || !foreground || !stillWanted()) return
        val s = server ?: return
        // Same metadata (not consumed) and same start the player will use: it takes the prefetch afterwards.
        prefetchPlayable(target)
        val item = playableCache[target.ratingKey]?.takeIf { it.fresh() }?.result?.await() ?: return
        val part = item.media.firstOrNull()?.parts?.firstOrNull() ?: return
        val mediaItem = directMediaItem(plex, s, part)
        val e = withContext(Dispatchers.Default) { playEngine() } // the first build probes the codecs: not on the main thread
        if (!stillWanted() || !foreground) return // moved on meanwhile
        e.preload(owner, item, mediaItem, item.viewOffset ?: 0L)
    }

    /** Rows rise in one after another at power-on / wake; bumped to replay. */
    var introKey by mutableStateOf(1)
    var introPlaying by mutableStateOf(true)

    /** Hold-OK menu target; null = closed. Open it with [openMenu]. */
    var menuFor by mutableStateOf<PlexItem?>(null)
    /** What a plain OK does on the tile the menu came from: plays it (true) or opens its page. The menu never repeats it. */
    private var menuOkPlays = false

    fun openMenu(item: PlexItem, okPlays: Boolean) {
        menuOkPlays = okPlays
        menuFor = item
    }

    /** clearLogo path per title owner ("" = known to have none). */
    private val logos = androidx.compose.runtime.mutableStateMapOf<String, String>()
    /** IMDb score per title owner (NaN = known to have none). */
    private val imdbScores = androidx.compose.runtime.mutableStateMapOf<String, Double>()
    /** An episode's own IMDb score per episode ratingKey (NaN = known to have none). */
    private val episodeScores = androidx.compose.runtime.mutableStateMapOf<String, Double>()
    private val logoRequests = HashSet<String>()

    /** Muted background trailer currently playing (direct URL), if any. */
    var ambientTrailer by mutableStateOf<String?>(null)
    private val trailerCache = HashMap<String, String>() // ratingKey -> url or ""

    private var socket: okhttp3.WebSocket? = null
    private var socketServerId: String? = null
    private var socketUrl: String? = null
    private var liveRefreshJob: Job? = null
    private var refreshJob: Job? = null
    private var refocusAfterRefresh = false

    /** The item whose art currently fills the background. */
    var spotlight by mutableStateOf<PlexItem?>(null)

    val server: PlexServer? get() = (plexState as? PlexState.Ready)?.server

    private var loadedOnce by mutableStateOf(false)

    /**
     * True from creation until the cached Home was read off the main thread and applied (or
     * found unusable); MainActivity holds the first frame while this is set.
     */
    var restoringSnapshot = false; private set

    /** What home.json currently holds, so an unchanged refresh doesn't rewrite it. */
    private var savedSnapshot: dev.shelf.tv.data.HomeSnapshot? = null

    /** True once we know whether there is anything to continue watching. */
    val contentSettled: Boolean
        get() = when (plexState) {
            is PlexState.Ready -> loadedOnce
            PlexState.Connecting, PlexState.Unknown -> false
            else -> true
        }

    private var linkJob: Job? = null
    private var connectJob: Job? = null
    private var lastRefresh = 0L

    // ---------------- apps ----------------

    fun loadApps() {
        viewModelScope.launch {
            val list = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { apps.installedApps() }.getOrNull() }
                ?: return@launch
            applyApps(list)
        }
    }

    private fun applyApps(list: List<TvApp>) {
        installed = list
        val byPkg = installed.associateBy { it.packageName }
        val saved = prefs.pinnedApps
        val order = saved ?: defaultPins().also { prefs.pinnedApps = it }
        pinned = order.mapNotNull { byPkg[it] }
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

    fun togglePin(app: TvApp) {
        val order = pinned.map { it.packageName }.toMutableList()
        if (!order.remove(app.packageName)) order.add(app.packageName)
        savePins(order)
    }

    fun movePin(pkg: String, delta: Int) {
        val order = pinned.map { it.packageName }.toMutableList()
        val i = order.indexOf(pkg)
        val j = i + delta
        if (i < 0 || j !in order.indices) return
        order.add(j, order.removeAt(i))
        savePins(order)
    }

    private fun savePins(order: List<String>) {
        prefs.pinnedApps = order
        val byPkg = installed.associateBy { it.packageName }
        pinned = order.mapNotNull { byPkg[it] }
    }

    /** Paint the last known home immediately; the network refresh replaces it moments later. */
    private fun restoreSnapshot() {
        if (prefs.plexToken == null || !cache.exists()) return
        restoringSnapshot = true
        viewModelScope.launch {
            try {
                // Reading and decoding the file is the slow part: keep it off the main thread.
                val snap = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    // A start that follows a crash seconds after launch may be crashing on the cached Home: drop it, rebuild from the network.
                    if (dev.shelf.tv.data.CrashLog.previousRunCrashedEarly()) { cache.clear(); null } else cache.load()
                }
                val s = snap?.server ?: return@launch
                // A connect/sign-out that finished meanwhile knows better than the file.
                if (plexState is PlexState.Ready || prefs.plexToken == null) return@launch
                savedSnapshot = snap
                continueWatching = snap.continueWatching
                recent = snap.recent.map { LibraryShelf(it.section, it.items) }
                sections = snap.sections
                spotlight = continueWatching.firstOrNull() ?: recent.firstOrNull()?.items?.firstOrNull()
                plexState = PlexState.Ready(s)
                loadedOnce = true
                // Root's ON_RESUME refresh bailed out while the server was unknown.
                refresh()
            } finally {
                restoringSnapshot = false
            }
        }
    }

    // ---------------- plex auth ----------------

    /** Debug builds: point straight at a server, skipping plex.tv (used for UI testing). */
    fun debugConnect(url: String, token: String) {
        cancelReconnect(); connectJob?.cancel()
        prefs.plexToken = token
        servers = listOf(PlexServer("debug", "Debug Server", url.trimEnd('/'), token))
        if (screen == Screen.Login) back()
        selectServer(servers.first())
    }

    private var lastDiscovery = 0L

    /** Pending automatic reconnect (see [scheduleReconnect]); null when none is waiting. */
    private var retryJob: Job? = null
    private var retryAttempt = 0

    /** True after a refresh failed: the next successful connect refreshes at once instead of waiting for the throttle. */
    private var refreshFailed = false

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
        if (prefs.plexToken == null) return
        // The callback also fires for the network already up when it is registered: that connect is under way.
        if (System.currentTimeMillis() - lastDiscovery < 3_000) return
        if (plexState is PlexState.Ready && retryJob?.isActive != true && !refreshFailed) refresh() else connect()
    }

    /** Tries [connect] again later, backing off 4 s, 8 s ... capped at 60 s. Started by [connect]'s outcome; cancelled by a sign-out. */
    private fun scheduleReconnect() {
        val wait = minOf(RETRY_MAX_MS, RETRY_BASE_MS shl minOf(retryAttempt, 4))
        retryAttempt++
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            delay(wait)
            // Screensaver, standby, another app: wait until the TV is in use again instead of polling plex.tv all night.
            snapshotFlow { foreground }.first { it }
            if (prefs.plexToken != null) startConnect(quiet = true)
        }
    }

    private fun cancelReconnect() {
        retryJob?.cancel(); retryJob = null
        retryAttempt = 0
    }

    private fun connect() {
        cancelReconnect()
        startConnect(quiet = false)
    }

    /** [quiet]: an automatic retry, which leaves the visible state (an error with its Retry button) alone until it has an answer. */
    private fun startConnect(quiet: Boolean) {
        val token = prefs.plexToken
        if (token == null) {
            plexState = PlexState.SignedOut
            if (!prefs.plexSkipped) push(Screen.Login)
            return
        }
        if (!quiet && plexState !is PlexState.Ready) plexState = PlexState.Connecting
        connectJob?.cancel()
        lastDiscovery = System.currentTimeMillis()
        connectJob = viewModelScope.launch {
            try {
                servers = plex.discoverServers(token)
                // The saved server wins whenever it answers. Another one may stand in for this session only (see selectServer).
                val saved = prefs.serverId
                val preferred = servers.firstOrNull { it.id == saved }
                val chosen = preferred ?: servers.firstOrNull()
                if (chosen == null) {
                    if (plexState !is PlexState.Ready) plexState = PlexState.Error("No reachable Plex server found")
                    scheduleReconnect()
                } else {
                    if (chosen != server) {
                        selectServer(chosen, persist = saved == null || preferred != null)
                    } else {
                        openNotifications(chosen)
                        if (refreshFailed) refresh(force = true)
                    }
                    if (saved != null && preferred == null) scheduleReconnect() // on a stand-in: look for the saved server again
                    else cancelReconnect()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launch // superseded by a newer connect
                Log.w(TAG, "connect", e)
                if (e is dev.shelf.tv.plex.PlexHttpException && e.code == 401) {
                    // Token revoked or expired: ask to link again.
                    cancelReconnect()
                    prefs.signOut()
                    cache.clear()
                    savedSnapshot = null
                    plexState = PlexState.SignedOut
                    push(Screen.Login)
                } else {
                    if (plexState !is PlexState.Ready) plexState = PlexState.Error(e.message ?: "Could not reach Plex")
                    scheduleReconnect()
                }
            }
        }
    }

    fun retry() = connect()

    /**
     * [persist] = false uses [s] for this session only: a stand-in while the saved server is unreachable must not
     * replace the saved choice. Only an explicit pick (Settings) or the first link saves it.
     */
    fun selectServer(s: PlexServer, persist: Boolean = true) {
        if (persist) prefs.serverId = s.id
        plexState = PlexState.Ready(s)
        libraryCache.clear()
        refresh(force = true)
        openNotifications(s)
    }

    /** Live updates: Plex pushes an event when playback stops or the library changes. */
    private fun openNotifications(s: PlexServer) {
        if (socketServerId == s.id && socketUrl == s.baseUrl && socket != null) return
        socket?.cancel()
        socketServerId = s.id
        socketUrl = s.baseUrl
        sessionStates.clear()
        var me: okhttp3.WebSocket? = null
        me = plex.notifications(
            s,
            onEvent = { type, raw ->
                // A paused client keeps re-sending "paused" every few seconds: only a *change*
                // of a session's state to paused/stopped means Up Next may have moved.
                val stopped = type == "playing" && sessionStateChanged(raw)
                val changed = type == "timeline" && raw.contains("\"metadataState\":\"deleted\"").not() && raw.contains("\"state\":5")
                if (stopped || changed) scheduleLiveRefresh()
            },
            onClosed = {
                viewModelScope.launch {
                    // Only the socket that is current may clear itself (a replaced one must not
                    // wipe the reference to its successor).
                    if (socket !== me) return@launch
                    socket = null
                    delay(15_000)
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

    private fun scheduleLiveRefresh() {
        if (screen is Screen.Player) return // reportStopped() refreshes when playback ends
        liveRefreshJob?.cancel()
        liveRefreshJob = viewModelScope.launch { delay(1500); refresh(force = true) }
    }

    fun startLinking() {
        linkJob?.cancel()
        linkJob = viewModelScope.launch {
            try {
                var pin = plex.createPin()
                plexState = PlexState.Linking(pin.code)
                var started = System.currentTimeMillis()
                while (isActive) {
                    delay(2000)
                    // PINs expire after ~15 minutes; mint a fresh one.
                    if (System.currentTimeMillis() - started > 14 * 60_000) {
                        pin = plex.createPin(); started = System.currentTimeMillis()
                        plexState = PlexState.Linking(pin.code)
                    }
                    val checked = runCatching { plex.checkPin(pin.id) }.getOrNull() ?: continue
                    val token = checked.authToken
                    if (!token.isNullOrBlank()) {
                        prefs.plexToken = token
                        prefs.plexSkipped = false
                        if (screen == Screen.Login) back()
                        connect()
                        break
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "link", e)
                plexState = PlexState.Error(e.message ?: "Could not reach plex.tv")
            }
        }
    }

    fun stopLinking() {
        linkJob?.cancel()
        if (prefs.plexToken == null && plexState !is PlexState.SignedOut) plexState = PlexState.SignedOut
    }

    fun skipPlex() {
        stopLinking()
        prefs.plexSkipped = true
        if (screen == Screen.Login) back()
    }

    fun signOut() {
        cancelReconnect(); connectJob?.cancel(); refreshJob?.cancel(); liveRefreshJob?.cancel()
        refreshFailed = false
        prefs.signOut()
        cache.clear()
        savedSnapshot = null
        socket?.cancel(); socket = null; socketServerId = null
        continueWatching = emptyList(); recent = emptyList(); sections = emptyList(); servers = emptyList()
        spotlight = null
        plexState = PlexState.SignedOut
    }

    // ---------------- plex content ----------------

    fun refresh(force: Boolean = false) {
        val s = server ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastRefresh < 15_000) return
        lastRefresh = now
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                // coroutineScope: a failing child is rethrown here and caught below instead of
                // crashing the process (a launcher must survive a sleeping/offline server).
                val (cw, secs, shelves) = kotlinx.coroutines.coroutineScope {
                    val cw = async { plex.continueWatching(s) }
                    val secs = plex.sections(s)
                    val shelves = secs.map { sec ->
                        async { LibraryShelf(sec, runCatchingIo { plex.recentlyAdded(s, sec) } ?: emptyList()) }
                    }
                    Triple(cw.await(), secs, shelves.awaitAll())
                }
                if (server?.id != s.id) return@launch // signed out or switched server meanwhile
                val newRecent = shelves.filter { it.items.isNotEmpty() }
                val changed = cw != continueWatching || secs != sections || newRecent != recent
                continueWatching = cw
                if (secs != sections) libraryCache.clear()
                sections = secs
                recent = newRecent
                val snap = dev.shelf.tv.data.HomeSnapshot(
                    s, continueWatching, recent.map { dev.shelf.tv.data.CachedShelf(it.section, it.items) }, sections,
                )
                if (snap != savedSnapshot) {
                    savedSnapshot = snap
                    launch(kotlinx.coroutines.Dispatchers.IO) { cache.save(snap) }
                }
                loadedOnce = true
                refreshFailed = false
                // Open screens reload on this: only when Home actually changed.
                if (changed) dataVersion++
                // The tile acted on may be gone now; land on the row's first tile, not the top bar.
                if (refocusAfterRefresh && screen == Screen.Home) focus.pending = FocusMemory.DEFAULT
                refocusAfterRefresh = false
                val known = continueWatching + recent.flatMap { it.items }
                if (screen == Screen.Home && known.none { it.ratingKey == spotlight?.ratingKey }) spotlight = null
                if (spotlight == null) spotlight = continueWatching.firstOrNull() ?: recent.firstOrNull()?.items?.firstOrNull()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                loadedOnce = true
                refreshFailed = true
                Log.w(TAG, "refresh", e)
                // Server unreachable at its saved address (IP changed, or a relay was picked
                // while the LAN probe timed out): look it up again, at most once a minute.
                if (e !is dev.shelf.tv.plex.PlexHttpException && now - lastDiscovery > 60_000) connect()
            }
        }
    }

    /** Like runCatching, but never swallows coroutine cancellation. */
    private suspend fun <T> runCatchingIo(block: suspend () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "request", e); null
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

    /**
     * Loads a library grid in pages: [onPage] gets the list so far after each page, so the first
     * screenful can show while the rest is still coming. Returns the complete list.
     */
    suspend fun loadLibrary(type: String, sort: String, onPage: (List<PlexItem>) -> Unit = {}): List<PlexItem> {
        val s = server ?: return emptyList()
        val out = ArrayList<PlexItem>()
        val seen = HashSet<String>() // a rescan between pages can repeat an item; grid keys must be unique
        for (sec in sections.filter { it.type == type }) {
            var start = 0
            var total = Int.MAX_VALUE
            while (start < total) {
                val page = plex.allPage(s, sec, sort, start, if (start == 0) 70 else 500) // small first page: the grid shows fast
                if (page.items.isEmpty()) break
                page.items.filterTo(out) { seen.add(it.ratingKey) }
                start += page.items.size
                total = page.total
                onPage(out.toList())
            }
        }
        return out
    }

    /** Fresh copy of items [from, from + count) of a single-section grid (watched marks, progress); null if not applicable. */
    suspend fun loadLibraryWindow(type: String, sort: String, from: Int, count: Int): List<PlexItem>? {
        val s = server ?: return null
        val sec = sections.filter { it.type == type }.singleOrNull() ?: return null
        return plex.allPage(s, sec, sort, from, count).items
    }

    suspend fun loadItem(ratingKey: String): PlexItem? = server?.let { plex.metadata(it, ratingKey) }
    suspend fun loadChildren(ratingKey: String): List<PlexItem> = server?.let { plex.children(it, ratingKey) } ?: emptyList()

    fun image(path: String?, w: Int, h: Int, png: Boolean = false): String? =
        server?.let { plex.imageUrl(it, path, w, h, png) }

    /** The item Play was pressed on: the player shows its artwork and title while the full metadata loads. */
    var playPreview: PlexItem? = null
    /** elapsedRealtime of the Play press; the player's start timing counts from it (0 = none). */
    var playPressedAt = 0L

    fun play(item: PlexItem, fromStart: Boolean = false) {
        val s = server ?: return
        ambientTrailer = null
        playerFolded = false
        playPreview = item
        playPressedAt = android.os.SystemClock.elapsedRealtime()
        if (prefs.playWithPlexApp) apps.playInPlex(s, item) else {
            prefetchPlayable(item) // no-op when Home's dwell already did it
            push(Screen.Player(item.ratingKey, fromStart))
        }
    }

    /** Reports the final position; Plex marks the title watched past ~90%. */
    fun reportStopped(item: PlexItem, atMs: Long, durationMs: Long) {
        val s = server ?: return
        playableCache.clear() // viewOffset is about to change
        viewModelScope.launch {
            val _ = runCatching { plex.timeline(s, item, "stopped", atMs, durationMs) }
            delay(600)
            refresh(force = true)
        }
    }

    /** Stops a server transcode session the player has left. Fire and forget: nothing waits for it. */
    fun stopTranscode(session: String) {
        val s = server ?: return
        viewModelScope.launch { val _ = runCatching { plex.stopTranscode(s, session) } }
    }

    /**
     * Stops a server transcode session and waits for the server's answer, at most [timeoutMs] (suspends, blocks nothing): the
     * next session of the same title starts only after the old one is gone, so the two do not race on the server. Runs in the
     * caller's coroutine: when that is cancelled the request is too (the caller stops the session again or leaves).
     */
    suspend fun stopTranscodeAndWait(session: String, timeoutMs: Long = 1000) {
        val s = server ?: return
        try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { plex.stopTranscode(s, session) }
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

    suspend fun nextEpisode(ep: PlexItem): PlexItem? {
        val s = server ?: return null
        return runCatching {
            val season = ep.parentRatingKey ?: return null
            val eps = plex.children(s, season)
            eps.firstOrNull { (it.index ?: 0) > (ep.index ?: 0) } ?: run {
                val show = ep.grandparentRatingKey ?: return null
                val nextSeason = plex.children(s, show)
                    .filter { it.isSeason }
                    .firstOrNull { (it.index ?: 0) > (ep.parentIndex ?: 0) } ?: return null
                plex.children(s, nextSeason.ratingKey).firstOrNull()
            }
        }.getOrNull()
    }

    suspend fun previousEpisode(ep: PlexItem): PlexItem? {
        val s = server ?: return null
        return runCatching {
            val season = ep.parentRatingKey ?: return null
            val eps = plex.children(s, season)
            eps.lastOrNull { (it.index ?: 0) < (ep.index ?: 0) } ?: run {
                val show = ep.grandparentRatingKey ?: return null
                // Season 0 is Specials: never step back into it from Season 1.
                val prevSeason = plex.children(s, show)
                    .filter { it.isSeason && (it.index ?: 0) > 0 }
                    .lastOrNull { (it.index ?: 0) < (ep.parentIndex ?: 0) } ?: return null
                plex.children(s, prevSeason.ratingKey).lastOrNull()
            }
        }.getOrNull()
    }

    suspend fun search(query: String): List<PlexItem> {
        val s = server ?: return emptyList()
        return plex.search(s, query)
    }

    // ---------------- title logos ----------------

    /** Transcoded clearLogo URL for the item's show/movie, fetching it once if needed. */
    fun logo(item: PlexItem): String? {
        val owner = item.titleOwnerKey
        if (owner == item.ratingKey && item.clearLogo != null) return image(item.clearLogo, 900, 360, png = true)
        logos[owner]?.let { return if (it.isEmpty()) null else image(it, 900, 360, png = true) }
        ensureOwnerMeta(owner)
        return null
    }

    /** The logo URL if already known; never starts a lookup (for warming caches). */
    fun logoIfKnown(item: PlexItem): String? {
        val owner = item.titleOwnerKey
        if (owner == item.ratingKey && item.clearLogo != null) return image(item.clearLogo, 900, 360, png = true)
        return logos[owner]?.takeIf { it.isNotEmpty() }?.let { image(it, 900, 360, png = true) }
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
            val owner = item.titleOwnerKey
            val known = (owner == item.ratingKey && item.clearLogo != null) || logos.containsKey(owner)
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
        if (!logoRequests.add(owner)) return null
        return viewModelScope.launch {
            try {
                val meta = plex.metadata(s, owner)
                imdbScores[owner] = meta?.imdbRating ?: Double.NaN
                logos[owner] = meta?.clearLogo ?: ""
            } catch (e: kotlinx.coroutines.CancellationException) {
                logoRequests.remove(owner); throw e
            } catch (e: Exception) {
                logoRequests.remove(owner) // retry next time it's shown
            }
        }
    }

    /** IMDb score: an episode's own once known (see [prefetchTitleMeta]), else its series'; a show's or movie's own. */
    fun imdb(item: PlexItem): Double? {
        if (item.isEpisode) episodeImdb(item)?.let { return it }
        val owner = item.titleOwnerKey
        if (owner == item.ratingKey) item.imdbRating?.let { return it }
        imdbScores[owner]?.let { return if (it.isNaN()) null else it }
        ensureOwnerMeta(owner)
        return null
    }

    /** The episode's own IMDb score (unlike [imdb]), from the list itself or from [loadEpisodeScores]; never starts a lookup. */
    fun episodeImdb(episode: PlexItem): Double? =
        episode.imdbRating ?: episodeScores[episode.ratingKey]?.takeUnless { it.isNaN() }

    /**
     * Fills the episode score cache for one season's list, [EPISODE_SCORE_BATCH] episodes per request and one
     * request at a time. Children lists may omit the ratings, so the full metadata is asked for. Runs in the
     * caller's scope: leaving the page or the season cancels it. A failed request leaves its episodes unknown.
     */
    suspend fun loadEpisodeScores(episodes: List<PlexItem>) {
        val s = server ?: return
        val todo = episodes.filter { it.imdbRating == null && !episodeScores.containsKey(it.ratingKey) }
        for (chunk in todo.chunked(EPISODE_SCORE_BATCH)) {
            val byKey = try {
                plex.metadataBatch(s, chunk.map { it.ratingKey }).associateBy { it.ratingKey }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Shelf", "episode scores: batch failed: ${e.javaClass.simpleName}: ${e.message}")
                continue
            }
            for (e in chunk) episodeScores[e.ratingKey] = byKey[e.ratingKey]?.imdbRating ?: Double.NaN
        }
    }

    // ---------------- trailers ----------------

    suspend fun trailerUrl(item: PlexItem): String? {
        val s = server ?: return null
        val key = item.titleOwnerKey
        trailerCache[key]?.let { return it.ifEmpty { null } }
        val url = runCatchingIo {
            val extras = plex.extras(s, key)
            val t = extras.firstOrNull { it.subtype == "trailer" || it.extraType == 1 } ?: extras.firstOrNull()
            val part = t?.media?.firstOrNull()?.parts?.firstOrNull()
            when {
                part == null -> null
                part.key.startsWith("http") -> part.key
                else -> plex.directPlayUrl(s, part)
            }
        }
            ?: runCatchingIo {
                // No trailer files on the server: use Plex's online trailer for this title.
                val guid = (if (key == item.ratingKey) item.guid else null) ?: plex.metadata(s, key)?.guid
                val token = prefs.plexToken ?: s.token
                guid?.let { plex.onlineTrailer(token, it) }
            }
        trailerCache[key] = url ?: ""
        return url
    }

    // ---------------- hold-OK menu ----------------

    fun menuActions(item: PlexItem): List<MenuAction> {
        val s = server ?: return emptyList()
        fun act(block: suspend () -> Unit) {
            menuFor = null
            viewModelScope.launch {
                runCatching { block() }
                    .onSuccess {
                        // Open pages and grids reload on dataVersion, but the refresh below only bumps it when Home's own rows changed:
                        // a title outside them (an old movie, an episode on its show's page) would keep its old mark.
                        playableCache.clear()
                        dataVersion++
                    }
                    .onFailure { Log.w(TAG, "menu action", it) }
                refocusAfterRefresh = true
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
        list += if (item.watched) MenuAction("Mark as Unwatched") { act { plex.markUnwatched(s, item.ratingKey) } }
        else MenuAction("Mark as Watched") { act { plex.markWatched(s, item.ratingKey) } }
        if (continueWatching.any { it.ratingKey == item.ratingKey }) {
            list += MenuAction("Remove from Up Next") { act { plex.removeFromContinueWatching(s, item.ratingKey) } }
        }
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
        push(Screen.Detail(key))
    }

    // Must stay below every property declaration: initializers run in source order.
    init {
        loadApps()
        restoreSnapshot()
        // Focus resting on a movie/episode warms the metadata the player would wait for.
        viewModelScope.launch {
            snapshotFlow { spotlight }.collectLatest { s -> delay(500); if (s != null) prefetchPlayable(s) }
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
        connect()
        watchNetwork()
    }

    companion object {
        private const val TAG = "Shelf"
        /** Automatic reconnect backoff: first wait, and the cap it doubles up to. */
        private const val RETRY_BASE_MS = 4_000L
        private const val RETRY_MAX_MS = 60_000L
        /** Resting this long on a Home tile starts its preload. */
        private const val HOME_PRELOAD_DWELL_MS = 1_000L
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
