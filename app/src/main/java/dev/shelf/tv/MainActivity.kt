@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.shelf.tv

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import dev.shelf.tv.ui.Backdrop
import dev.shelf.tv.ui.DetailScreen
import dev.shelf.tv.ui.FocusFallback
import dev.shelf.tv.ui.focusCovered
import dev.shelf.tv.ui.focusLost
import dev.shelf.tv.ui.HomeTab
import dev.shelf.tv.ui.HomeTopBar
import dev.shelf.tv.ui.Glide
import dev.shelf.tv.ui.fadeWithoutBuffer
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import dev.shelf.tv.ui.LibraryTab
import dev.shelf.tv.ui.JellyfinLoginScreen
import dev.shelf.tv.ui.LoginScreen
import dev.shelf.tv.ui.ManageAppsScreen
import dev.shelf.tv.ui.Screen
import dev.shelf.tv.ui.ServerPickScreen
import dev.shelf.tv.ui.SettingsScreen
import dev.shelf.tv.ui.SearchScreen
import dev.shelf.tv.ui.PlayerScreen
import dev.shelf.tv.ui.ContextMenuHost
import dev.shelf.tv.ui.NoticeHost
import dev.shelf.tv.ui.SeerrScreen
import dev.shelf.tv.ui.TrailerScreen
import dev.shelf.tv.ui.Arrival
import dev.shelf.tv.ui.BackToTop
import dev.shelf.tv.ui.HeroHandoff
import dev.shelf.tv.ui.PLAY_KEYS
import dev.shelf.tv.ui.TABS
import dev.shelf.tv.ui.strayBack
import dev.shelf.tv.ui.strayOk
import dev.shelf.tv.ui.tabOfTile
import dev.shelf.tv.ui.tabOpened
import dev.shelf.tv.ui.tabTile
import dev.shelf.tv.ui.LocalHeroHandoff
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import android.os.SystemClock
import kotlinx.coroutines.launch
import androidx.compose.runtime.key
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.delay
import dev.shelf.tv.ui.ShelfViewModel

class MainActivity : ComponentActivity() {
    private val vm: ShelfViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        debugHook(intent)
        holdFirstFrameForCachedHome()
        setContent {
            // Lay out on a fixed 1280-wide canvas so the design is identical on every TV,
            // whatever density the manufacturer picked.
            val base = LocalDensity.current
            val widthPx = LocalConfiguration.current.screenWidthDp * base.density
            CompositionLocalProvider(LocalDensity provides Density(widthPx / 1280f, base.fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Color.Black)) {
                    Root(vm)
                }
            }
        }
    }

    /**
     * As an activity comes back to the front, Android takes its window's flags of that moment for its own wish, with the "keep the
     * screen on" a film asks for while it plays: that then stayed for good, and the screensaver never came again. Shelf asks for it
     * through its views only, so it comes off the window right after (posted: it happens after this call).
     */
    override fun onPostResume() {
        super.onPostResume()
        window.decorView.post { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    /**
     * The cached Home is decoded off the main thread; hold the first draw (at most
     * [FIRST_FRAME_HOLD_MS]) until it is applied so Home never shows empty and then pops.
     */
    private fun holdFirstFrameForCachedHome() {
        if (!vm.restoringSnapshot) return
        val content = findViewById<android.view.View>(android.R.id.content)
        val deadline = android.os.SystemClock.uptimeMillis() + FIRST_FRAME_HOLD_MS
        var settledFrames = 0
        content.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                // One extra frame after the apply: Compose recomposes on the next frame callback.
                if (vm.restoringSnapshot) settledFrames = 0 else settledFrames++
                if (settledFrames <= 1 && android.os.SystemClock.uptimeMillis() < deadline) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    /** HOME pressed while we're already running: return to the top of Home. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugHook(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            // Player on top (and on screen): it leaves through its own exit, which then does goHomeFresh.
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && vm.requestHomeFromPlayer()) return
            // Home button = start over: Home tab, top, first Up Next card focused, header showing it.
            vm.goHomeFresh()
        }
    }

    private companion object {
        const val FIRST_FRAME_HOLD_MS = 400L
    }
}

private fun MainActivity.debugHook(intent: Intent?) {
    if (!BuildConfig.DEBUG) return
    // `--es debug_cloud http://host:port`: a pretend plex.tv for this process. Set before anything else, so a pretend
    // token never reaches the real one; it may come with a server's sign-in in the same intent.
    val cloud = intent?.getStringExtra("debug_cloud")
    cloud?.let { dev.shelf.tv.plex.PlexCloud.debugUse(it) }
    val vm: ShelfViewModel by viewModels()
    debugSignIn(vm, intent)
    if (cloud != null) vm.watchlist.refresh(force = true)
}

private fun debugSignIn(vm: ShelfViewModel, intent: Intent?) {
    // Jellyfin: `--es debug_jellyfin http://host:8096 --es debug_token <token or API key> [--es debug_user <userId>]`.
    intent?.getStringExtra("debug_jellyfin")?.let { url ->
        vm.debugConnectJellyfin(url, intent.getStringExtra("debug_token") ?: return, intent.getStringExtra("debug_user"))
        return
    }
    val url = intent?.getStringExtra("debug_server") ?: return
    vm.debugConnect(url, intent.getStringExtra("debug_token") ?: "debug")
}

/** How a full-screen layer enters/leaves, derived from the screens on either side of the swap. */
private enum class Layer {
    /** The movie already folded into its card: nothing to animate. */
    Cut,
    /** To or from the player. */
    Player,
    /** Detail <-> Home header: the title is the same on both layers, so the layer never fades. */
    Page,
    /** Any other screen: fade + scale. */
    Push,
}

private fun layerOf(from: Screen?, to: Screen?, folded: Boolean): Layer = when {
    from is Screen.Player && to == null && folded -> Layer.Cut
    from is Screen.Player || to is Screen.Player -> Layer.Player
    (to is Screen.Detail && from == null) || (from is Screen.Detail && to == null) -> Layer.Page
    else -> Layer.Push
}

/** Backdrop and ambient trailer: the only place that reads vm.spotlight, so Root doesn't recompose per focus move. */
@Composable
private fun SpotlightBackdrop(vm: ShelfViewModel, screen: Screen, underPlayer: Boolean) {
    val spot = vm.spotlight
    // Muted trailer after the spotlight rests on a title for a few seconds.
    val trailerAllowed = screen == Screen.Home || screen is Screen.Detail
    // A trailer being watched is the trailer screen's own: the effect below leaves it alone. YouTube's is not played here.
    val watched = vm.trailer?.takeIf { screen == Screen.Trailer && it.youtube == null }
    LaunchedEffect(spot?.titleOwnerKey, trailerAllowed, vm.menuFor) {
        vm.ambientTrailer = null
        // The one just watched with sound does not start again muted behind its page.
        if (spot != null && vm.afterTrailer != null && screen != Screen.Trailer) {
            if (spot.ratingKey == vm.afterTrailer) return@LaunchedEffect
            vm.afterTrailer = null
        }
        if (spot == null || !trailerAllowed || vm.menuFor != null || !vm.prefs.backgroundTrailers) return@LaunchedEffect
        delay(if (screen is Screen.Detail) 3500 else 6000)
        val url = vm.trailerUrl(spot)
        if (vm.foreground) vm.startAmbientTrailer(url) // looked up into standby: nothing plays in the dark
    }
    // Home and its backdrop stay composed and recorded under the player at alpha 0 (the GPU
    // skips alpha-0 layers), so Back from a movie has nothing to build or record.
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (underPlayer) 0f else 1f }) {
        // The screens no longer paint their own black fill: each dim is the backdrop's 0.3 combined
        // with the old fill alpha, 1 - (1 - 0.3)(1 - a), baked into the one scrim bitmap.
        val dim = when (screen) {
            Screen.Home, is Screen.Detail, is Screen.Player, Screen.Trailer -> 0f
            Screen.Search -> 0.685f
            Screen.Login, Screen.ServerPick, Screen.JellyfinLogin -> 0.72f
            Screen.Settings, Screen.Seerr -> 0.79f
            Screen.ManageApps -> 0.825f
        }
        Backdrop(
            vm.image(spot?.backdrop, 1920, 1080), dim,
            trailer = watched?.url ?: if (trailerAllowed) vm.ambientTrailer else null,
            tintUrl = vm.image(spot?.backdrop, 64, 36),
            full = watched,
            onTrailerEnded = { vm.closeTrailer(ended = true) },
            onTrailerError = { vm.trailerFailed() },
        )
    }
}

private val DPad = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** Held D-pad: at most one move per this many ms, so queued repeats can't run on after release. */
private const val REPEAT_GAP_MS = 90L

@Composable
private fun Root(vm: ShelfViewModel) {
    val holder = rememberSaveableStateHolder()
    val screen = vm.screen
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.loadApps()
        vm.refresh()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.ambientTrailer = null }

    // Power-on / wake: replay the rows' rise-in when the TV comes back after a while.
    val stoppedAt = androidx.compose.runtime.remember { longArrayOf(0L) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stoppedAt[0] = System.currentTimeMillis(); vm.onForeground(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        vm.onForeground(true)
        if (stoppedAt[0] != 0L && System.currentTimeMillis() - stoppedAt[0] > 60_000 && vm.screen == Screen.Home) {
            vm.introKey++
            vm.introPlaying = true
        }
    }
    LaunchedEffect(vm.introKey, vm.contentSettled) {
        if (vm.introPlaying && vm.contentSettled) { delay(1600); vm.introPlaying = false }
    }

    // A pill opens its tab once focus has rested on it (TopBar), so moving across tabs opens none on the way. OK, Down, Back and
    // the HOME button open one at once.
    val backToTop = remember { List(TABS.size) { BackToTop() } }
    val arrival = remember { Arrival(vm.stack.size, vm.screen) }
    arrival.at(vm.stack.size, screen, SystemClock.uptimeMillis())

    // A launcher never exits on Back: close overlays, pop screens, go to the top of the tab, then fall back to the Home tab.
    // The second half of a quick double one does none of it (strayBack): it would leave the place just come back to.
    BackHandler {
        val now = SystemClock.uptimeMillis()
        arrival.at(vm.stack.size, vm.screen, now) // a screen that went since the last frame
        when {
            strayBack(arrival.sinceLeft(now), closes = vm.menuFor != null || vm.screen == Screen.Trailer || vm.stack.size > 1) -> Unit
            vm.menuFor != null -> { vm.menuFor = null; arrival.left(now) }
            vm.screen == Screen.Trailer -> { vm.closeTrailer(); arrival.at(vm.stack.size, vm.screen, now); arrival.left(now) }
            vm.back() -> arrival.at(vm.stack.size, vm.screen, now)
            backToTop[vm.tab].go() -> Unit
            // The tile under the focus goes with its tab (or the pill is not the open one's): the focus goes to the open tab.
            vm.tab != 0 || tabOfTile(vm.focus.place()).let { it != null && it != 0 } -> { vm.tab = 0; vm.focus.pending = tabTile(0) }
        }
    }

    // Something on screen always has the focus. Back from a screensaver, standby or another app Compose's own pick can land
    // nowhere (a layer refusing entry), and so can a tile that leaves with nobody to hand the focus on: every key is dead then.
    // They are as dead while a screen on top leaves it on Home's tile (focusLost). The remembered tile gets it, and when neither
    // that nor the default one is there, whatever comes first in the top layer. The player screen does the same for itself,
    // the menu holds the focus by itself.
    val windowInfo = LocalWindowInfo.current
    val anyFocus = remember { mutableStateOf(false) }
    val homeFocused = remember { mutableStateOf(false) }
    val topLayer = remember { FocusRequester() }
    LaunchedEffect(windowInfo) {
        // The screen itself, not a yes: another one that opens meanwhile gets the whole of the waits.
        snapshotFlow {
            vm.screen.takeIf { focusLost(it, windowInfo.isWindowFocused, vm.menuFor != null, anyFocus.value, homeFocused.value) }
        }.collectLatest { lost ->
            if (lost == null) return@collectLatest
            delay(150) // Compose's own pick, and whoever hands the focus on, first
            if (vm.focus.pending == null) vm.focus.restore()
            delay(1_200) // the remembered tile, then the default one (FocusFallback)
            vm.focus.restore()
            delay(1_200)
            val _ = runCatching { topLayer.requestFocus() }
        }
    }

    val lastMove = androidx.compose.runtime.remember { longArrayOf(0L) }
    /** The OK being pressed counts for nothing ([strayOk]). */
    val stray = remember { booleanArrayOf(false) }
    Box(
        Modifier
            .fillMaxSize()
            .onFocusChanged { anyFocus.value = it.hasFocus }
            // window background is already black; a second full-screen fill costs GPU time on TV
            .onPreviewKeyEvent { e ->
                // Until a new screen has taken the focus it is still on Home's tile: the keys must not move or open what is covered.
                val hidden = focusCovered(vm.screen, homeFocused.value)
                if (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter) {
                    // The player and the trailer decide for themselves; a menu's card does too (its question waits for a press of its own).
                    val guarded = vm.menuFor == null && vm.screen !is Screen.Player && vm.screen != Screen.Trailer
                    if (e.type == KeyEventType.KeyDown) stray[0] = strayOk(
                        held = e.nativeKeyEvent.repeatCount > 0, hidden = hidden, afterMenu = vm.justAfterMenu(),
                        sinceChangeMs = if (guarded) arrival.sinceChange(SystemClock.uptimeMillis()) else null,
                    )
                    // A tile clicks on the release alone, whoever had the press.
                    if (e.type == KeyEventType.KeyUp && vm.pressedBeforeClose(e.nativeKeyEvent.downTime)) stray[0] = true
                    val swallow = stray[0]
                    if (!swallow && e.type == KeyEventType.KeyUp) arrival.ok(SystemClock.uptimeMillis())
                    if (e.type == KeyEventType.KeyUp) stray[0] = false
                    if (swallow) return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val cur = vm.screen
                when {
                    e.key == Key.Search && cur !is Screen.Player && cur != Screen.Search && cur != Screen.Trailer -> {
                        // From a pill only passed over: Back comes in on the open tab.
                        if (cur == Screen.Home && tabOfTile(vm.focus.place()) != null) vm.focus.remember(cur.toString(), tabTile(vm.tab))
                        vm.push(Screen.Search); true
                    }
                    // Nor the page behind a menu that is about to take the focus.
                    (e.key in DPad || (e.key in PLAY_KEYS && !vm.musicElsewhere())) && (hidden || (homeFocused.value && vm.menuFor != null)) -> true
                    e.key in DPad -> {
                        val now = SystemClock.uptimeMillis()
                        val pill = tabOfTile(vm.focus.place())
                        if (cur !is Screen.Player && e.nativeKeyEvent.repeatCount > 0 && now - lastMove[0] < REPEAT_GAP_MS) true
                        else if (e.key == Key.DirectionDown && cur == Screen.Home && vm.menuFor == null && pill != null && pill != vm.tab) {
                            // Down from a pill whose tab is not open yet: swap the content in first,
                            // then move into it (the old content is about to go).
                            val tab = tabOpened(vm.tab, pill, 0, entered = true)
                            vm.tab = tab
                            scope.launch {
                                androidx.compose.runtime.withFrameNanos { }
                                androidx.compose.runtime.withFrameNanos { }
                                // The outgoing tab can't take focus, so a move that fails just means the new tab's
                                // tiles aren't composed yet: retry for a few frames while the user hasn't moved on.
                                var tries = 0
                                while (!focusManager.moveFocus(FocusDirection.Down) && ++tries < 8 &&
                                    vm.screen == Screen.Home && vm.tab == tab
                                ) androidx.compose.runtime.withFrameNanos { }
                            }
                            true
                        } else { lastMove[0] = now; false }
                    }
                    else -> false
                }
            }
    ) {
        SpotlightBackdrop(vm, screen, underPlayer = screen is Screen.Player && !vm.playerExiting)
        val underPlayer = screen is Screen.Player && !vm.playerExiting
        // Home stays alive underneath everything except the player: opening a title is a layer
        // that rises over it (Apple TV style) and Back simply lowers that layer again.
        val homeVisible = screen == Screen.Home
        if (vm.stack.firstOrNull() == Screen.Home) {
            val homeAlpha by animateFloatAsState(
                if (homeVisible || vm.playerExiting) 1f else 0f, tween(if (homeVisible) 380 else 260), label = "homeAlpha",
            )
            val homeScale by animateFloatAsState(
                if (homeVisible || screen is Screen.Detail || screen == Screen.Trailer || vm.playerExiting) 1f else 0.94f, tween(520, easing = Glide), label = "homeScale",
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val a = if (underPlayer) 0f else if (vm.playerExiting) 1f else homeAlpha
                        scaleX = homeScale * vm.homeZoom; scaleY = homeScale * vm.homeZoom
                        fadeWithoutBuffer(a)
                    }
                    // Evaluated when focus moves, so it always reflects the current top layer.
                    .focusProperties { onEnter = { if (vm.screen != Screen.Home) cancelFocusChange() } }
                    .onFocusChanged { homeFocused.value = it.hasFocus }
                    .then(if (homeVisible) Modifier.focusRequester(topLayer) else Modifier)
                    .focusGroup()
            ) {
                // Bar sits *above* the content area: if the content were full-screen behind it,
                // D-pad Down from the bar would find nothing "below" and focus would be stuck.
                androidx.compose.runtime.CompositionLocalProvider(dev.shelf.tv.ui.LocalFocusScope provides Screen.Home.toString()) {
                    HomeTopBar(vm)
                    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                        AnimatedContent(
                            targetState = vm.tab,
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.KeepUntilTransitionsFinished).using(null) },
                            label = "tabs",
                        ) { tab ->
                            val fade = transition.animateFloat(
                                transitionSpec = { tween(if (targetState == EnterExitState.Visible) 200 else 120) },
                                label = "tabFade",
                            ) { if (it == EnterExitState.Visible) 1f else 0f }
                            // The tab on its way out must not catch focus moves into the content. A focusProperties
                            // on this Box would stop at the rows' own focus groups, so every tile reads it instead.
                            val tilesFocusable = remember(transition) { { transition.targetState != EnterExitState.PostExit } }
                            CompositionLocalProvider(dev.shelf.tv.ui.LocalTilesFocusable provides tilesFocusable) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .graphicsLayer { fadeWithoutBuffer(fade.value) }
                                        // Only ever false: an outer canFocus = true would turn the rows' focus groups into targets.
                                        .focusProperties { if (!tilesFocusable()) canFocus = false }
                                ) {
                                    holder.SaveableStateProvider("home$tab") {
                                        when (tab) {
                                            1 -> LibraryTab(vm, "movie", backToTop[1])
                                            2 -> LibraryTab(vm, "show", backToTop[2])
                                            else -> HomeTab(vm, backToTop[0]) { arrival.left(SystemClock.uptimeMillis()) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        val layers = updateTransition(if (homeVisible) null else screen, label = "layers")
        layers.AnimatedContent(
            // Full size always: otherwise an empty target shrinks the layer (and a video
            // surface inside it, which ignores fades) towards the top-left corner.
            modifier = Modifier.fillMaxSize(),
            contentKey = { it?.toString() },
            // The motion lives in the layer itself (below) so every fade can be a ModulateAlpha one.
            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.KeepUntilTransitionsFinished).using(null) },
        ) { s ->
            if (s == null) { Box(Modifier.fillMaxSize()); return@AnimatedContent }
            val layer = { layerOf(layers.segment.initialState, layers.segment.targetState, vm.playerFolded) }
            val presence = transition.animateFloat(
                transitionSpec = {
                    val entering = targetState == EnterExitState.Visible
                    when (layer()) {
                        Layer.Cut -> snap()
                        // Artwork Dissolve: the title's artwork is on screen at once; Cut to Black fades up from black.
                        Layer.Player -> if (entering && vm.prefs.playDissolve) snap() else tween(if (entering) 300 else 200)
                        // Never visible as a fade; on the way out it just keeps the layer (and its title)
                        // on top until Home has finished fading in beneath it.
                        Layer.Page -> if (entering) snap() else tween(380)
                        Layer.Push -> if (entering) tween(340, delayMillis = 60) else tween(220)
                    }
                },
                label = "layerAlpha",
            ) { if (it == EnterExitState.Visible) 1f else 0f }
            val zoom = transition.animateFloat(
                transitionSpec = { tween(if (targetState == EnterExitState.Visible) 560 else 420, easing = Glide) },
                label = "layerZoom",
            ) {
                if (layer() != Layer.Push) 1f
                else when (it) {
                    EnterExitState.PreEnter -> 1.06f
                    EnterExitState.Visible -> 1f
                    EnterExitState.PostExit -> 1.04f
                }
            }
            val handoff = androidx.compose.runtime.remember {
                HeroHandoff(
                    fromHome = layers.segment.initialState == null,
                    anew = arrival.openedAt != null,
                    leaving = { layers.targetState == null && transition.targetState == EnterExitState.PostExit },
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val l = layer()
                        scaleX = zoom.value; scaleY = zoom.value
                        fadeWithoutBuffer(if (l == Layer.Cut || l == Layer.Page) 1f else presence.value)
                    }
                    // Only the layer on top traps focus; a layer animating away must let it go home,
                    // and the hold-OK menu (drawn above every layer) must be able to take it.
                    .focusProperties { onExit = { if (vm.screen.toString() == s.toString() && vm.menuFor == null) cancelFocusChange() } }
                    .then(if (s == screen) Modifier.focusRequester(topLayer) else Modifier)
                    .focusGroup()
            ) {
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.shelf.tv.ui.LocalFocusScope provides s.toString(),
                    LocalHeroHandoff provides handoff,
                ) {
                holder.SaveableStateProvider(s.toString()) {
                    when (s) {
                        Screen.Home -> Unit
                        is Screen.Detail -> DetailScreen(vm, s.ratingKey)
                        is Screen.Player -> key(s.ratingKey) { PlayerScreen(vm, s.ratingKey, s.fromStart) }
                        Screen.Login -> LoginScreen(vm)
                        Screen.ServerPick -> ServerPickScreen(vm)
                        Screen.JellyfinLogin -> JellyfinLoginScreen(vm)
                        Screen.Settings -> SettingsScreen(vm)
                        Screen.ManageApps -> ManageAppsScreen(vm)
                        Screen.Search -> SearchScreen(vm) { arrival.left(SystemClock.uptimeMillis()) }
                        Screen.Trailer -> TrailerScreen(vm)
                        Screen.Seerr -> SeerrScreen(vm)
                    }
                }
                }
            }
        }
        ContextMenuHost(vm)
        NoticeHost(vm)
        FocusFallback(vm.focus)
    }
}
