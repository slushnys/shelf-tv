@file:OptIn(androidx.media3.common.util.UnstableApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.shelf.tv.ui

import android.util.Log
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.qualityBadges
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

private const val TAG = "ShelfPlayer"

/** What the panel on ↑ shows. */
private data class TrackChoice(val label: String, val selected: Boolean, val apply: () -> Unit)

@Composable
fun PlayerScreen(vm: ShelfViewModel, ratingKey: String, fromStart: Boolean) {
    val ctx = LocalContext.current
    val activity = ctx as? android.app.Activity
    val scope = rememberCoroutineScope()
    val server = vm.server
    var item by remember(ratingKey) { mutableStateOf<PlexItem?>(null) }
    var error by remember(ratingKey) { mutableStateOf<String?>(null) }

    LaunchedEffect(ratingKey) {
        if (server == null) { error = "Not connected to Plex"; return@LaunchedEffect }
        item = runCatching { vm.plex.playable(server, ratingKey) }.getOrNull()
        if (item == null) error = "Couldn't load this title."
    }

    val it = item
    if (it == null || server == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text(error ?: "", color = Tok.Text2, fontSize = 18.sp)
        }
        return
    }

    // ---------- player ----------
    val session = remember(ratingKey) { UUID.randomUUID().toString() }
    var transcoding by remember(ratingKey) { mutableStateOf(false) }
    /** Offset the HLS transcode was started at; Exo positions are relative to it. */
    var baseOffset by remember(ratingKey) { mutableLongStateOf(0L) }

    val rate = remember(ratingKey) { RateMeter() }
    val player = remember(ratingKey) {
        val renderers = DefaultRenderersFactory(ctx)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // 4K remuxes peak at 60-80 Mbps; Exo's default byte cap (~140 MB) holds only ~13 s of that,
        // so a Wi-Fi hiccup drains it. Buffer by bytes as much as the heap safely allows.
        val heap = Runtime.getRuntime().maxMemory()
        val targetBytes = (heap * 0.55).toLong().coerceIn(96L shl 20, 340L shl 20).toInt()
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            // 5 s after a stall: shorter thresholds just re-stall a moment later on a slow link.
            .setBufferDurationsMs(30_000, 180_000, 2_500, 5_000)
            .setTargetBufferBytes(targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val selector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(ctx).apply {
            // Tunneled playback hands frames straight to the TV's video pipeline: the panel
            // paces 23.976p itself (no 3:2 judder from the UI's 60 Hz clock) and CPU/GPU stay free.
            parameters = buildUponParameters().setTunnelingEnabled(vm.prefs.tunneling).build()
        }
        ExoPlayer.Builder(ctx, renderers)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    // Direct-play files come through several parallel range requests (much
                    // faster on lossy Wi-Fi); everything else (HLS, subtitles) uses the default.
                    PlexDataSourceFactory(ctx, rate)
                )
            )
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .build()
    }

    fun mediaItemFor(direct: Boolean, startMs: Long): MediaItem {
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        val subs = part?.streams.orEmpty().filter { s -> s.streamType == 3 && s.key != null }.mapNotNull { s ->
            val mime = when (s.codec?.lowercase()) {
                "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                "vtt", "webvtt" -> MimeTypes.TEXT_VTT
                else -> null
            } ?: return@mapNotNull null
            val url = vm.plex.subtitleUrl(server, s) ?: return@mapNotNull null
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(url))
                .setMimeType(mime)
                .setLanguage(s.languageCode ?: s.language)
                .setLabel(s.displayTitle)
                .setSelectionFlags(if (s.forced) C.SELECTION_FLAG_FORCED else 0)
                .build()
        }
        return if (direct && part != null) {
            MediaItem.Builder().setUri(vm.plex.directPlayUrl(server, part)).setSubtitleConfigurations(subs).build()
        } else {
            baseOffset = startMs / 1000 * 1000 // the transcoder starts on whole seconds
            MediaItem.Builder()
                .setUri(vm.plex.transcodeUrl(server, it, startMs, session))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setSubtitleConfigurations(subs)
                .build()
        }
    }

    // Absolute position in the title, regardless of transcode offset.
    fun position(): Long = baseOffset + player.currentPosition.coerceAtLeast(0)
    fun duration(): Long = it.duration ?: (baseOffset + player.duration.coerceAtLeast(0))

    LaunchedEffect(player) {
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        val selectedAudio = part?.streams?.firstOrNull { s -> s.streamType == 2 && s.selected }
        val selectedSub = part?.streams?.firstOrNull { s -> s.streamType == 3 && s.selected }
        val saved = vm.prefs.trackChoice(it.titleOwnerKey)
        val audioLang = saved?.first ?: selectedAudio?.languageCode
        val subLang = when {
            saved != null -> saved.second?.takeIf { l -> l != "off" }
            else -> selectedSub?.languageCode
        }
        val subsOn = if (saved != null) saved.second != "off" && saved.second != null else selectedSub != null
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(audioLang)
            .setPreferredTextLanguage(subLang)
            .setSelectUndeterminedTextLanguage(subsOn)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subsOn)
            .build()
        // Switch the panel to the film's frame rate before the first frame (24p without judder).
        if (vm.prefs.matchFrameRate) {
            part?.streams?.firstOrNull { s -> s.streamType == 1 }?.frameRate?.let { fps -> matchDisplayToFrameRate(activity, fps.toFloat()) }
        }
        val start = if (fromStart) 0L else (it.viewOffset ?: 0L)
        player.setMediaItem(mediaItemFor(direct = part != null, startMs = start), if (part != null) start else 0L)
        transcoding = part == null
        player.prepare()
        player.playWhenReady = true
    }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (!vm.prefs.matchFrameRate) return
                val known = it.media.firstOrNull()?.parts?.firstOrNull()?.streams?.firstOrNull { s -> s.streamType == 1 }?.frameRate
                val fps = player.videoFormat?.frameRate ?: -1f
                if (known == null && fps > 0f) matchDisplayToFrameRate(activity, fps)
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    // Scrub thumbnails (Plex BIF), loaded in the background.
    var bif by remember(ratingKey) { mutableStateOf<dev.shelf.tv.plex.BifIndex?>(null) }
    LaunchedEffect(ratingKey) {
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return@LaunchedEffect
        bif = vm.plex.scrubIndex(server, part)
    }

    // Network errors: retry the same stream (a Wi-Fi blip must not downgrade a 4K remux).
    // Anything else: fall back to a server transcode once if the TV can't play the file itself.
    var netRetries by remember(ratingKey) { mutableStateOf(0) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { if (playing) netRetries = 0 }
            override fun onPlayerError(e: PlaybackException) {
                Log.w(TAG, "playback error ${e.errorCodeName}", e)
                if (e.errorCode in 2000..2999 && netRetries < 4) {
                    netRetries++
                    scope.launch {
                        delay(1500L * netRetries)
                        player.prepare()
                        player.playWhenReady = true
                    }
                } else if (!transcoding) {
                    transcoding = true
                    val at = position()
                    player.setMediaItem(mediaItemFor(direct = false, startMs = at), 0L)
                    player.prepare()
                    player.playWhenReady = true
                } else {
                    error = "Can't play this file (${e.errorCodeName})."
                }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    // ---------- progress reporting ----------
    var isPlaying by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    var buffering by remember { mutableStateOf(true) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                scope.launch {
                    runCatching { vm.plex.timeline(server, it, if (playing) "playing" else "paused", position(), duration()) }
                }
            }
            override fun onPlaybackStateChanged(state: Int) { buffering = state == Player.STATE_BUFFERING }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(player) {
        var tick = 0
        while (isActive) {
            pos = position()
            if (++tick % 20 == 0 && player.isPlaying) {
                // Fire and forget: a slow server must not freeze the clock / skip-intro checks.
                val at = pos; val d = duration()
                scope.launch { runCatching { vm.plex.timeline(server, it, "playing", at, d) } }
            }
            delay(500)
        }
    }
    DisposableEffect(player) {
        onDispose {
            restoreDisplayMode(activity)
            val at = position(); val d = duration()
            // stop() hands codec/buffer teardown to the playback thread; release() (which blocks
            // the main thread up to 500 ms) runs a moment later, after the screen has settled.
            player.stop()
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ player.release() }, 1500)
            vm.reportStopped(it, at, d)
        }
    }

    // ---------- markers / next episode ----------
    val intro = it.markers.firstOrNull { m -> m.type == "intro" }
    val credits = it.markers.firstOrNull { m -> m.type == "credits" }
    val inIntro = intro != null && pos in intro.startTimeOffset until intro.endTimeOffset - 1000
    val inCredits = (credits != null && pos >= credits.startTimeOffset) ||
        (credits == null && duration() > 0 && pos > duration() - 30_000 && it.isEpisode)
    var nextEpisode by remember(ratingKey) { mutableStateOf<PlexItem?>(null) }
    LaunchedEffect(ratingKey) { if (it.isEpisode) nextEpisode = vm.nextEpisode(it) }
    var countdown by remember(ratingKey) { mutableStateOf<Int?>(null) }
    var dismissedNext by remember(ratingKey) { mutableStateOf(false) }
    val showNext = inCredits && nextEpisode != null && !dismissedNext
    LaunchedEffect(showNext) {
        if (!showNext) { countdown = null; return@LaunchedEffect }
        for (s in 10 downTo 1) { countdown = s; delay(1000) }
        nextEpisode?.let { n -> vm.replacePlayer(n) }
    }
    LaunchedEffect(player) {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    val n = nextEpisode
                    if (n != null && !dismissedNext) vm.replacePlayer(n) else vm.back()
                }
            }
        })
    }

    // Standby / another app on top: pause (reports "paused" to Plex) instead of playing on unseen.
    // Also stop(): frees the 4K decoder (other apps may need it) and the large video buffer.
    // Coming back re-prepares at the same position, paused.
    var stoppedInBackground by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        player.pause()
        if (player.playbackState != Player.STATE_IDLE && !exiting) { player.stop(); stoppedInBackground = true }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
        if (stoppedInBackground) {
            stoppedInBackground = false
            // A server transcode session may have been reaped meanwhile: start a fresh one here.
            if (transcoding) player.setMediaItem(mediaItemFor(direct = false, startMs = position()), 0L)
            player.prepare()
        }
    }

    // ---------- UI state ----------
    var controls by remember { mutableStateOf(true) }
    var scrubTarget by remember { mutableStateOf<Long?>(null) }
    var lastInput by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var panel by remember { mutableStateOf(false) }
    var panelInput by remember { mutableLongStateOf(0L) }
    // Back: the movie dissolves to black (a black veil drawn over the paused picture; the video
    // itself never moves - moving the hardware video layer costs 100-200 ms a frame on this TV).
    // On black, the video is parked out of sight and Home's first frames render; then the black
    // lifts and Home settles in with a slight zoom, the title first in Up Next. The decoder only
    // stops after that (on dispose), because the TV's HDR switch slows every frame for ~400 ms.
    val dip = remember { androidx.compose.animation.core.Animatable(0f) }
    val reveal = remember { androidx.compose.animation.core.Animatable(0f) }
    var videoParked by remember { mutableStateOf(false) }
    fun exit() {
        if (exiting) return
        exiting = true
        player.pause()
        controls = false
        panel = false
        scrubTarget = null
        val toHome = vm.stack.size >= 2 && vm.stack[vm.stack.lastIndex - 1] == Screen.Home
        if (toHome) {
            vm.promoteInUpNext(it, position())
            vm.playerExiting = true // Home draws underneath from now on (hidden by the black)
        }
        scope.launch { try {
            dip.animateTo(1f, tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            videoParked = true
            // Let the parked video and Home's first (expensive) frames pass while it's black.
            val start = androidx.compose.runtime.withFrameNanos { t -> t }
            var prev = start
            var steady = 0
            while (true) {
                val t = androidx.compose.runtime.withFrameNanos { f -> f }
                steady = if (t - prev < 22_000_000L) steady + 1 else 0
                prev = t
                if (steady >= 2 || t - start > 220_000_000L) break
            }
            if (toHome) {
                reveal.animateTo(1f, tween(480, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { vm.homeZoom = 1.04f - 0.04f * value }
                vm.playerFolded = true // already showing Home: the layer just goes
            }
            vm.back()
        } finally {
            // Also when Home/standby interrupts: never leave Home stuck "underneath".
            vm.playerExiting = false
            vm.homeZoom = 1f
        } }
    }
    var trackChoices by remember { mutableStateOf<Pair<List<TrackChoice>, List<TrackChoice>>>(emptyList<TrackChoice>() to emptyList()) }
    val rootFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }

    // Restarts on any input, and when the track panel closes, so the bar never sticks.
    LaunchedEffect(lastInput, isPlaying, panel, panelInput) {
        if (panel) return@LaunchedEffect
        delay(4000)
        if (isPlaying) controls = false
    }
    // The track panel quietly closes after a few seconds without input.
    LaunchedEffect(panel, panelInput) {
        if (!panel) return@LaunchedEffect
        delay(6000)
        panel = false
    }
    LaunchedEffect(Unit) { delay(50); runCatching { rootFocus.requestFocus() } }

    // ---------- network / buffer readout ----------
    // Only sampled while it's on screen: nothing ticks in the background during the movie.
    var stats by remember { mutableStateOf("") }
    val statsShown = vm.prefs.playbackStats && !exiting && (controls || !isPlaying || scrubTarget != null)
    LaunchedEffect(player, statsShown) {
        if (!statsShown) return@LaunchedEffect
        val fileMbps = it.media.firstOrNull()?.bitrate?.let { k -> k / 1000 }
        // Real bytes arriving per second, averaged over the last 4 seconds of actual downloading.
        val window = ArrayDeque<Long>()
        var last = rate.bytes.get()
        stats = "Buffer ${player.totalBufferedDuration / 1000}s  ·  Network measuring…"
        while (isActive) {
            delay(1000)
            val now = rate.bytes.get()
            val delta = now - last; last = now
            if (delta > 0) { window.addLast(delta); if (window.size > 4) window.removeFirst() }
            val ahead = player.totalBufferedDuration / 1000
            val net = when {
                delta == 0L && player.isLoading.not() -> "buffer full"
                window.isEmpty() -> "measuring…"
                else -> "${window.sum() * 8 / window.size / 1_000_000} Mbps"
            }
            stats = listOfNotNull("Buffer ${ahead}s", "Network $net", fileMbps?.let { m -> "Movie $m Mbps" })
                .joinToString("  ·  ")
        }
    }

    LaunchedEffect(panel) {
        if (panel) {
            trackChoices = buildTrackChoices(player) {
                panel = false
                // currentTracks only reflects the new choice after ExoPlayer re-selects; wait for it.
                scope.launch {
                    kotlinx.coroutines.withTimeoutOrNull(3000) {
                        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                            val l = object : Player.Listener {
                                override fun onTracksChanged(tracks: Tracks) {
                                    player.removeListener(this)
                                    if (cont.isActive) cont.resumeWith(Result.success(Unit))
                                }
                            }
                            player.addListener(l)
                            cont.invokeOnCancellation { player.removeListener(l) }
                        }
                    }
                    rememberTracks(vm, it, player, scope)
                }
            }
            delay(50); runCatching { panelFocus.requestFocus() }
        }
        else runCatching { rootFocus.requestFocus() }
    }

    fun scrub(deltaMs: Long) {
        scrubTarget = ((scrubTarget ?: position()) + deltaMs).coerceIn(0L, duration().coerceAtLeast(0L))
    }

    fun seekBy(ms: Long) {
        val target = (position() + ms).coerceIn(0L, duration().coerceAtLeast(0L))
        if (transcoding) {
            // The transcode only covers from baseOffset on; restart it for a jump backwards past that point.
            if (target < baseOffset) {
                player.setMediaItem(mediaItemFor(direct = false, startMs = target), 0L); player.prepare()
            } else player.seekTo(target - baseOffset)
        } else player.seekTo(target)
        pos = target
    }

    fun seekTo(targetMs: Long) { seekBy(targetMs - position()) }

    LaunchedEffect(scrubTarget) {
        val t = scrubTarget ?: return@LaunchedEffect
        delay(700) // commit once the remote goes quiet
        seekTo(t)
        scrubTarget = null
    }

    Box(
        Modifier
            .fillMaxSize()
            // Lifts to reveal Home; not drawn at all once gone (fill-rate is this TV's bottleneck).
            .drawBehind { val a = 1f - reveal.value; if (a > 0f) drawRect(Color.Black.copy(alpha = a)) }
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (panel) {
                    // The panel only owns Up/Down/OK (choosing a track). Everything else keeps
                    // controlling the movie, so you can scrub or pause with the panel open.
                    if (e.type == KeyEventType.KeyUp && (e.key == Key.Back || e.key == Key.Escape)) { panel = false; return@onPreviewKeyEvent true }
                    if (e.key == Key.Back || e.key == Key.Escape) return@onPreviewKeyEvent true
                    if (e.key == Key.DirectionUp || e.key == Key.DirectionDown || e.key == Key.DirectionCenter ||
                        e.key == Key.Enter || e.key == Key.NumPadEnter
                    ) {
                        if (e.type == KeyEventType.KeyDown) panelInput = System.currentTimeMillis()
                        return@onPreviewKeyEvent false
                    }
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                    panelInput = System.currentTimeMillis()
                    when (e.key) {
                        Key.DirectionLeft, Key.MediaRewind -> { scrub(scrubStep(e.nativeKeyEvent.repeatCount, -1)); controls = true }
                        Key.DirectionRight, Key.MediaFastForward -> { scrub(scrubStep(e.nativeKeyEvent.repeatCount, 1)); controls = true }
                        Key.MediaPlayPause -> { if (player.isPlaying) player.pause() else player.play(); controls = true }
                        Key.MediaPlay -> player.play()
                        Key.MediaPause -> { player.pause(); controls = true }
                        else -> return@onPreviewKeyEvent false
                    }
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent e.key == Key.Back // handled on KeyDown
                }
                lastInput = System.currentTimeMillis()
                val wasHidden = !controls
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        when {
                            scrubTarget != null -> { val t: Long = scrubTarget ?: 0L; seekTo(t); scrubTarget = null }
                            showNext -> nextEpisode?.let { n -> vm.replacePlayer(n) }
                            inIntro -> intro?.let { m -> seekBy(m.endTimeOffset - position()) }
                            inCredits && credits != null && nextEpisode == null -> seekBy(duration() - position())
                            else -> { if (player.isPlaying) player.pause() else player.play() }
                        }
                        controls = true
                    }
                    Key.MediaPlayPause -> { if (player.isPlaying) player.pause() else player.play(); controls = true }
                    Key.MediaPlay -> player.play()
                    Key.MediaPause -> { player.pause(); controls = true }
                    Key.DirectionLeft, Key.MediaRewind -> { scrub(scrubStep(e.nativeKeyEvent.repeatCount, -1)); controls = true }
                    Key.DirectionRight, Key.MediaFastForward -> { scrub(scrubStep(e.nativeKeyEvent.repeatCount, 1)); controls = true }
                    Key.MediaNext -> nextEpisode?.let { n -> vm.replacePlayer(n) }
                    Key.DirectionUp -> { if (wasHidden) controls = true else panel = true }
                    Key.DirectionDown -> controls = true
                    Key.Back, Key.Escape -> {
                        when {
                            scrubTarget != null -> scrubTarget = null
                            showNext -> dismissedNext = true
                            controls && player.isPlaying -> controls = false
                            else -> exit()
                        }
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
    ) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    keepScreenOn = true // updated below: only while actually playing
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    isFocusable = false
                    subtitleView?.apply {
                        setApplyEmbeddedStyles(false)
                        setApplyEmbeddedFontSizes(false)
                        setStyle(
                            androidx.media3.ui.CaptionStyleCompat(
                                android.graphics.Color.WHITE,
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                                androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                                android.graphics.Color.argb(220, 0, 0, 0),
                                android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL),
                            )
                        )
                        val scale = when (vm.prefs.subtitleSize) { 0 -> 0.85f; 2 -> 1.25f; else -> 1f }
                        setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.05f * scale)
                        setBottomPaddingFraction(0.075f)
                    }
                    this.player = player
                }
            },
            // Parked: the (still tunneled, paused) video shrinks to a few pixels in one step, on
            // black. The TV stays in its video mode, so its HDR/picture-engine switch happens
            // after the reveal, when the decoder stops, instead of stalling it.
            modifier = Modifier.fillMaxSize().graphicsLayer {
                if (videoParked) {
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    scaleX = 0.002f; scaleY = 0.002f
                }
            },
            update = { v ->
                v.keepScreenOn = isPlaying || buffering
                v.subtitleView?.visibility = if (exiting) android.view.View.GONE else android.view.View.VISIBLE
            },
        )
        // The veil the movie dissolves into (only needed until the video is parked).
        Box(Modifier.fillMaxSize().drawBehind { val a = if (videoParked) 0f else dip.value; if (a > 0f) drawRect(Color.Black.copy(alpha = a)) })

        var showSpinner by remember { mutableStateOf(false) }
        LaunchedEffect(buffering) { if (buffering) { delay(500); showSpinner = true } else showSpinner = false }
        AnimatedVisibility(showSpinner, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
            Spinner()
        }
        error?.let { msg ->
            Text(msg, color = Tok.Text, fontSize = 18.sp, modifier = Modifier.align(Alignment.Center))
        }

        // Controls: title top-left, scrubber at the bottom.
        AnimatedVisibility(!exiting && (controls || !isPlaying || scrubTarget != null), enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxWidth().height(200.dp).align(Alignment.TopStart)
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                )
                Box(
                    Modifier.fillMaxWidth().height(220.dp).align(Alignment.BottomStart)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                )
                Column(Modifier.padding(start = Tok.Edge, top = 40.dp)) {
                    TitleArt(it.headline, vm.logo(it), 32.sp, logoHeight = 64.dp, maxWidth = 360.dp)
                    if (it.isEpisode) {
                        Spacer(Modifier.height(6.dp))
                        Text(listOfNotNull(it.episodeLabel, it.title).joinToString("   "), color = Tok.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(10.dp))
                    QualityBadges(it.qualityBadges() + if (transcoding) "Converted by server" else "Original quality")
                }
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = Tok.Edge, vertical = 40.dp)) {
                    val d = duration().coerceAtLeast(1L)
                    val shown = scrubTarget ?: pos
                    ScrubPreview(bif, scrubTarget, d)
                    ProgressBar(shown.toFloat() / d, Modifier.height(6.dp))
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Text(clock(shown), color = Tok.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        Text(
                            buildString {
                                if (!isPlaying && !buffering) append("Paused  ·  ")
                                append("↑ Audio & Subtitles")
                                if (vm.prefs.playbackStats) {
                                    append("     ")
                                    append(stats)
                                }
                            },
                            color = Tok.Text3, fontSize = 13.sp,
                        )
                        Spacer(Modifier.weight(1f))
                        Text("-" + clock(d - shown), color = Tok.Text2, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // Skip Intro / Skip Credits / Next Episode — OK activates whichever is showing.
        val pill = when {
            scrubTarget != null -> null
            showNext -> "Next Episode" + (countdown?.let { s -> "  ·  $s" } ?: "")
            inIntro -> "Skip Intro"
            inCredits && credits != null && nextEpisode == null -> "Skip Credits"
            else -> null
        }
        AnimatedVisibility(pill != null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomEnd)) {
            Box(
                Modifier.padding(end = Tok.Edge, bottom = 110.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White)
                    .padding(horizontal = 24.dp, vertical = 13.dp)
            ) {
                Text(pill ?: "", color = Color.Black, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // Audio & subtitle panel.
        AnimatedVisibility(
            panel,
            enter = fadeIn(tween(180)) + androidx.compose.animation.slideInVertically(tween(260, easing = Glide)) { -it / 12 },
            exit = fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            LazyColumn(
                Modifier
                    .padding(top = 36.dp, end = Tok.Edge)
                    .width(280.dp)
                    .heightIn(max = 430.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE6232325))
                    .focusProperties { exit = { FocusRequester.Cancel } }
                    .focusGroup(),
                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item { TrackHeader("Audio") }
                items(trackChoices.first.size) { i ->
                    TrackRow(trackChoices.first[i], if (i == 0) Modifier.focusRequester(panelFocus) else Modifier)
                }
                item { TrackHeader("Subtitles", top = 10.dp) }
                items(trackChoices.second.size) { i -> TrackRow(trackChoices.second[i], Modifier) }
            }
        }
    }
}

@Composable
private fun TrackHeader(title: String, top: androidx.compose.ui.unit.Dp = 2.dp) {
    Text(
        title.uppercase(), color = Tok.Text3, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp,
        modifier = Modifier.padding(start = 12.dp, top = top, bottom = 4.dp),
    )
}

@Composable
private fun TrackRow(c: TrackChoice, modifier: Modifier) {
    Surface(
        onClick = c.apply,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(9.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent, contentColor = Tok.Text,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 0.96f),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(22.dp)) { if (c.selected) Icon(Icons.Filled.Check, null, modifier = Modifier.height(15.dp)) }
            Text(c.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Small, quiet loading ring (Apple-style) instead of a "Loading…" label. */
@Composable
private fun Spinner() {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "spin")
    val angle by t.animateFloat(
        0f, 360f, androidx.compose.animation.core.infiniteRepeatable(tween(900, easing = androidx.compose.animation.core.LinearEasing)), label = "angle",
    )
    androidx.compose.foundation.Canvas(Modifier.width(34.dp).height(34.dp)) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawCircle(Color.White.copy(alpha = 0.15f), style = stroke)
        drawArc(Color.White.copy(alpha = 0.85f), startAngle = angle, sweepAngle = 80f, useCenter = false, style = stroke)
    }
}

private fun buildTrackChoices(player: ExoPlayer, close: () -> Unit): Pair<List<TrackChoice>, List<TrackChoice>> {
    fun label(g: Tracks.Group, i: Int): String {
        val f = g.getTrackFormat(i)
        val lang = f.language?.takeIf { it != "und" && it != C.LANGUAGE_UNDETERMINED }
            ?.let { l -> Locale.forLanguageTag(l).displayLanguage.takeIf { it.isNotBlank() } ?: l }
        val ch = when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null }
        val codec = when (f.sampleMimeType) {
            MimeTypes.AUDIO_AAC, "audio/mp4a-latm" -> "AAC"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_E_AC3 -> "Dolby Digital+"
            MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Atmos"
            MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
            MimeTypes.AUDIO_DTS -> "DTS"
            MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_FLAC -> "FLAC"
            MimeTypes.AUDIO_MPEG -> "MP3"
            else -> null
        }
        val name = f.label ?: lang ?: if (g.type == C.TRACK_TYPE_AUDIO) "Track ${i + 1}" else "Subtitles"
        return listOfNotNull(name, codec?.takeIf { g.type == C.TRACK_TYPE_AUDIO }, ch).joinToString("  ·  ")
    }
    fun select(g: Tracks.Group, i: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(g.type, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
            .build()
        close()
    }
    val audio = mutableListOf<TrackChoice>()
    val text = mutableListOf<TrackChoice>()
    val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    text += TrackChoice("Off", textOff) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        close()
    }
    for (g in player.currentTracks.groups) {
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            when (g.type) {
                C.TRACK_TYPE_AUDIO -> audio += TrackChoice(label(g, i), g.isTrackSelected(i)) { select(g, i) }
                C.TRACK_TYPE_TEXT -> text += TrackChoice(label(g, i), g.isTrackSelected(i) && !textOff) { select(g, i) }
            }
        }
    }
    return audio to text
}

private fun clock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

private fun scrubStep(repeat: Int, dir: Int): Long = dir * when {
    repeat > 20 -> 120_000L
    repeat > 8 -> 60_000L
    repeat > 2 -> 30_000L
    else -> 10_000L
}

/** Thumbnail floating above the scrubber at the target position (only while scrubbing). */
@Composable
private fun ScrubPreview(bif: dev.shelf.tv.plex.BifIndex?, target: Long?, duration: Long) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(if (target != null && bif != null) 170.dp else 0.dp)) {
        if (target == null || bif == null) return@BoxWithConstraints
        val idx = bif.indexAt(target)
        val img = remember(idx) {
            bif.jpeg(idx)?.let { b -> android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }
        } ?: return@BoxWithConstraints
        val w = 256.dp
        val x = (maxWidth * (target.toFloat() / duration) - w / 2).coerceIn(0.dp, maxWidth - w)
        Column(Modifier.padding(start = x).width(w), horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.foundation.Image(
                img, null,
                modifier = Modifier.width(w).height(144.dp).clip(RoundedCornerShape(10.dp)),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
            Spacer(Modifier.height(4.dp))
            Text(clock(target), color = Tok.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}



@Composable
fun QualityBadges(badges: List<String>) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        badges.forEach { b ->
            Box(
                Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(b, color = Tok.Text2, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.3.sp)
            }
        }
    }
}

/**
 * Remember the chosen audio/subtitle languages for this show/movie (applies to its next
 * episodes too) and save the matching streams in Plex so other devices follow.
 */
private fun rememberTracks(vm: ShelfViewModel, item: PlexItem, player: ExoPlayer, scope: kotlinx.coroutines.CoroutineScope) {
    val params = player.trackSelectionParameters
    val subsOff = params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    var audio: androidx.media3.common.Format? = null
    var text: androidx.media3.common.Format? = null
    for (g in player.currentTracks.groups) for (i in 0 until g.length) if (g.isTrackSelected(i)) {
        if (g.type == C.TRACK_TYPE_AUDIO) audio = g.getTrackFormat(i)
        if (g.type == C.TRACK_TYPE_TEXT) text = g.getTrackFormat(i)
    }
    vm.prefs.saveTrackChoice(item.titleOwnerKey, audio?.language, if (subsOff) "off" else text?.language)

    val server = vm.server ?: return
    val part = item.media.firstOrNull()?.parts?.firstOrNull() ?: return
    fun norm(l: String?) = l?.let { androidx.media3.common.util.Util.normalizeLanguageCode(it) }
    fun match(type: Int, f: androidx.media3.common.Format?): Long? {
        f ?: return null
        val candidates = part.streams.filter { s -> s.streamType == type }
        return (candidates.firstOrNull { s -> f.label != null && s.displayTitle == f.label }
            ?: candidates.firstOrNull { s -> norm(s.languageCode) == norm(f.language) && (type != 2 || s.channels == f.channelCount) }
            ?: candidates.firstOrNull { s -> norm(s.languageCode) == norm(f.language) })?.id
    }
    val audioId = match(2, audio)
    val subId = if (subsOff) 0L else match(3, text)
    scope.launch { runCatching { vm.plex.setStreams(server, part.id, audioId, subId) } }
}

/** Ask the TV for a display mode whose refresh rate is a clean multiple of the video's. */
private fun matchDisplayToFrameRate(activity: android.app.Activity?, fps: Float) {
    activity ?: return
    if (fps <= 1f) return
    val display = activity.windowManager.defaultDisplay
    val cur = display.mode
    val sameSize = display.supportedModes.filter { m -> m.physicalWidth == cur.physicalWidth && m.physicalHeight == cur.physicalHeight }
    fun multiple(rate: Float): Int? {
        val r = rate / fps
        val n = kotlin.math.round(r).toInt()
        return if (n >= 1 && kotlin.math.abs(r - n) < 0.002f * n) n else null
    }
    val best = sameSize.mapNotNull { m -> multiple(m.refreshRate)?.let { n -> m to n } }.minByOrNull { (_, n) -> n }?.first ?: return
    if (best.modeId == cur.modeId) return
    activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = best.modeId }
}

private fun restoreDisplayMode(activity: android.app.Activity?) {
    activity ?: return
    if (activity.window.attributes.preferredDisplayModeId != 0) {
        activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = 0 }
    }
}


/** Counts bytes actually received from the network by the player. */
private class RateMeter : androidx.media3.datasource.TransferListener {
    val bytes = java.util.concurrent.atomic.AtomicLong()
    override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
    override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
    override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork) bytes.addAndGet(bytesTransferred.toLong())
    }
    override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
}


/** Parallel ranged reads for Plex direct-play files, the default stack for everything else. */
private class PlexDataSourceFactory(
    ctx: android.content.Context,
    private val rate: RateMeter,
) : androidx.media3.datasource.DataSource.Factory {
    private val default = androidx.media3.datasource.DefaultDataSource.Factory(ctx).setTransferListener(rate)
    private val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 16; maxRequestsPerHost = 8 })
        .build()
    private val parallel = dev.shelf.tv.plex.ParallelHttpDataSource.Factory(client, rate)

    override fun createDataSource(): androidx.media3.datasource.DataSource = SwitchingSource(default.createDataSource(), parallel.createDataSource())
}

/** Picks the parallel reader only for "/library/parts/" file URLs (direct play). */
private class SwitchingSource(
    private val fallback: androidx.media3.datasource.DataSource,
    private val parallel: androidx.media3.datasource.DataSource,
) : androidx.media3.datasource.DataSource {
    private var active: androidx.media3.datasource.DataSource? = null
    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        fallback.addTransferListener(transferListener); parallel.addTransferListener(transferListener)
    }
    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        val s = dataSpec.uri.scheme
        val useParallel = (s == "http" || s == "https") && dataSpec.uri.path?.contains("/library/parts/") == true
        val src = if (useParallel) parallel else fallback
        active = src
        return src.open(dataSpec)
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active!!.read(buffer, offset, length)
    override fun getUri(): android.net.Uri? = active?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()
    override fun close() { active?.close(); active = null }
}
