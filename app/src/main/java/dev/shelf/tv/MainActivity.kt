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
import dev.shelf.tv.ui.HomeTab
import dev.shelf.tv.ui.HomeTopBar
import dev.shelf.tv.ui.Glide
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import dev.shelf.tv.ui.LibraryTab
import dev.shelf.tv.ui.LoginScreen
import dev.shelf.tv.ui.ManageAppsScreen
import dev.shelf.tv.ui.Screen
import dev.shelf.tv.ui.SettingsScreen
import dev.shelf.tv.ui.SearchScreen
import dev.shelf.tv.ui.PlayerScreen
import dev.shelf.tv.ui.ContextMenu
import androidx.compose.runtime.LaunchedEffect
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
            vm.menuFor = null
            vm.tab = 0
            vm.goHome()
            vm.homeReset++
            // Home button = start over: first Up Next card, header showing it.
            vm.focus.pending = dev.shelf.tv.ui.FocusMemory.DEFAULT
            vm.continueWatching.firstOrNull()?.let { vm.spotlight = it }
        }
    }

    private companion object {
        const val FIRST_FRAME_HOLD_MS = 400L
    }
}

private fun MainActivity.debugHook(intent: Intent?) {
    if (!BuildConfig.DEBUG) return
    val url = intent?.getStringExtra("debug_server") ?: return
    val vm: ShelfViewModel by viewModels()
    vm.debugConnect(url, intent.getStringExtra("debug_token") ?: "debug")
}

@Composable
private fun Root(vm: ShelfViewModel) {
    val holder = rememberSaveableStateHolder()
    val screen = vm.screen

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.loadApps()
        vm.refresh()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.ambientTrailer = null }

    // Power-on / wake: replay the rows' rise-in when the TV comes back after a while.
    val stoppedAt = androidx.compose.runtime.remember { longArrayOf(0L) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stoppedAt[0] = System.currentTimeMillis() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stoppedAt[0] != 0L && System.currentTimeMillis() - stoppedAt[0] > 60_000 && vm.screen == Screen.Home) {
            vm.introKey++
            vm.introPlaying = true
        }
    }
    LaunchedEffect(vm.introKey, vm.contentSettled) {
        if (vm.introPlaying && vm.contentSettled) { delay(1600); vm.introPlaying = false }
    }

    // A launcher never exits on Back: close overlays, pop screens, then fall back to the Home tab.
    BackHandler {
        when {
            vm.menuFor != null -> vm.menuFor = null
            !vm.back() && vm.tab != 0 -> vm.tab = 0
        }
    }

    // Muted trailer after the spotlight rests on a title for a few seconds.
    val spot = vm.spotlight
    val trailerAllowed = screen == Screen.Home || screen is Screen.Detail
    LaunchedEffect(spot?.titleOwnerKey, trailerAllowed, vm.menuFor) {
        vm.ambientTrailer = null
        if (spot == null || !trailerAllowed || vm.menuFor != null || !vm.prefs.backgroundTrailers) return@LaunchedEffect
        delay(if (screen is Screen.Detail) 3500 else 6000)
        vm.ambientTrailer = vm.trailerUrl(spot)
    }

    Box(
        Modifier
            .fillMaxSize()
            // window background is already black; a second full-screen fill costs GPU time on TV
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && e.key == Key.Search && screen !is Screen.Player && screen != Screen.Search) {
                    vm.push(Screen.Search); true
                } else false
            }
    ) {
        // Home and its backdrop stay composed and recorded under the player at alpha 0 (the GPU
        // skips alpha-0 layers), so Back from a movie has nothing to build or record.
        val underPlayer = screen is Screen.Player && !vm.playerExiting
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (underPlayer) 0f else 1f }) {
            val dim = when (screen) {
                Screen.Home, is Screen.Detail, is Screen.Player -> 0f
                else -> 0.3f
            }
            Backdrop(vm.image(spot?.backdrop, 1920, 1080), dim, trailer = if (trailerAllowed) vm.ambientTrailer else null)
        }
        // Home stays alive underneath everything except the player: opening a title is a layer
        // that rises over it (Apple TV style) and Back simply lowers that layer again.
        val homeVisible = screen == Screen.Home
        if (vm.stack.firstOrNull() == Screen.Home) {
            val homeAlpha by animateFloatAsState(
                if (homeVisible || vm.playerExiting) 1f else 0f, tween(if (homeVisible) 380 else 260), label = "homeAlpha",
            )
            val homeScale by animateFloatAsState(
                if (homeVisible || screen is Screen.Detail || vm.playerExiting) 1f else 0.94f, tween(520, easing = Glide), label = "homeScale",
            )
            Column(
                Modifier
                    .fillMaxSize()
                    // ModulateAlpha: fade without a full-screen offscreen buffer (fill-rate bound GPU).
                    .graphicsLayer {
                        val a = if (underPlayer) 0f else if (vm.playerExiting) 1f else homeAlpha
                        alpha = a; scaleX = homeScale * vm.homeZoom; scaleY = homeScale * vm.homeZoom
                        // Mid-fade: ModulateAlpha (no full-screen offscreen buffer). At 0: a plain
                        // layer alpha, which the GPU skips entirely.
                        compositingStrategy = if (a == 0f) androidx.compose.ui.graphics.CompositingStrategy.Auto
                        else androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    }
                    // Evaluated when focus moves, so it always reflects the current top layer.
                    .focusProperties { enter = { if (vm.screen == Screen.Home) FocusRequester.Default else FocusRequester.Cancel } }
                    .focusGroup()
            ) {
                // Bar sits *above* the content area: if the content were full-screen behind it,
                // D-pad Down from the bar would find nothing "below" and focus would be stuck.
                androidx.compose.runtime.CompositionLocalProvider(dev.shelf.tv.ui.LocalFocusScope provides Screen.Home.toString()) {
                    HomeTopBar(vm)
                    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                        holder.SaveableStateProvider("home${vm.tab}") {
                            when (vm.tab) {
                                1 -> LibraryTab(vm, "movie")
                                2 -> LibraryTab(vm, "show")
                                else -> HomeTab(vm)
                            }
                        }
                    }
                }
            }
        }
        AnimatedContent(
            targetState = if (homeVisible) null else screen,
            // Full size always: otherwise an empty target shrinks the layer (and a video
            // surface inside it, which ignores fades) towards the top-left corner.
            modifier = Modifier.fillMaxSize(),
            contentKey = { it?.toString() },
            transitionSpec = {
                val toPlayer = targetState is Screen.Player || initialState is Screen.Player
                val pageInPlace = (targetState is Screen.Detail && initialState == null) || (initialState is Screen.Detail && targetState == null)
                // The movie already folded into its card: the card is underneath, just let go.
                if (initialState is Screen.Player && targetState == null && vm.playerFolded) (EnterTransition.None togetherWith ExitTransition.None).using(null)
                else if (toPlayer) (fadeIn(tween(300)) togetherWith fadeOut(tween(200))).using(null)
                // A title's page grows out of the Home header: same title spot, rows swap for details.
                else if (pageInPlace) (fadeIn(tween(240)) togetherWith fadeOut(tween(200))).using(null)
                else ((fadeIn(tween(340, delayMillis = 60)) + scaleIn(tween(560, easing = Glide), initialScale = 1.06f)) togetherWith
                    (fadeOut(tween(220)) + scaleOut(tween(420, easing = Glide), targetScale = 1.04f))).using(null)
            },
            label = "layers",
        ) { s ->
            if (s == null) { Box(Modifier.fillMaxSize()); return@AnimatedContent }
            Box(
                Modifier
                    .fillMaxSize()
                    // Only the layer on top traps focus; a layer animating away must let it go home.
                    .focusProperties { exit = { if (vm.screen.toString() == s.toString()) FocusRequester.Cancel else FocusRequester.Default } }
                    .focusGroup()
            ) {
                androidx.compose.runtime.CompositionLocalProvider(dev.shelf.tv.ui.LocalFocusScope provides s.toString()) {
                holder.SaveableStateProvider(s.toString()) {
                    when (s) {
                        Screen.Home -> Unit
                        is Screen.Detail -> DetailScreen(vm, s.ratingKey)
                        is Screen.Player -> key(s.ratingKey) { PlayerScreen(vm, s.ratingKey, s.fromStart) }
                        Screen.Login -> LoginScreen(vm)
                        Screen.Settings -> SettingsScreen(vm)
                        Screen.ManageApps -> ManageAppsScreen(vm)
                        Screen.Search -> SearchScreen(vm)
                    }
                }
                }
            }
        }
        vm.menuFor?.let { ContextMenu(vm, it) }
        FocusFallback(vm.focus)
    }
}
