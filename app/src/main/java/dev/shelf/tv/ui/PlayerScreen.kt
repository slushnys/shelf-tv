@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.shelf.tv.ui

import android.util.Log
import android.view.ViewGroup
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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.LongState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.shelf.tv.data.AudioPick
import dev.shelf.tv.data.SubtitlePick
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.server.DirectStreamPlan
import dev.shelf.tv.server.ScrubThumbs
import dev.shelf.tv.server.ServerKind
import dev.shelf.tv.server.StreamSelection
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.matchingStream
import dev.shelf.tv.server.needsPlexForSurround
import dev.shelf.tv.server.safeError
import dev.shelf.tv.plex.qualityBadges
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import java.util.Locale
import java.util.UUID

private const val TAG = "ShelfPlayer"

/**
 * Play after a pause of [RESUME_REWIND_AFTER_MS] or more starts [RESUME_REWIND_MS] earlier. While nothing plays the TV
 * sends the sound system nothing; a Sonos Arc Ultra on eARC then goes idle and, when the sound returns, reports volume 0
 * and ramps up over ~2.5 s (TV log 2026-12-11: after pauses of a minute and more, not after 29 s). The picture ran on
 * meanwhile, so the first words after Play were lost. Shorter pauses keep the sound system awake: no jump back, which
 * only looked like a skip. The jump back is a seek, which keeps the passthrough track (PlayEngine's KeepPassthroughAcrossSeeks).
 */
private const val RESUME_REWIND_AFTER_MS = 60_000L
private const val RESUME_REWIND_MS = 3_000L

/** The volume keys are the TV's in every state of the player. */
private val VOLUME_KEYS = setOf(Key.VolumeUp, Key.VolumeDown, Key.VolumeMute)
private val OK_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
private val BACK_KEYS = setOf(Key.Back, Key.Escape)
private val SEEK_KEYS = setOf(Key.DirectionLeft, Key.DirectionRight, Key.MediaRewind, Key.MediaFastForward)

// Subtitle bottom padding, as a fraction of the screen height: clear of the controls' time row, and of the strip above it.
private const val SUBTITLES_NORMAL = 0.075f
private const val SUBTITLES_ABOVE_CONTROLS = 0.14f
private const val SUBTITLES_ABOVE_STRIP = 0.43f // 0.33 sat on the raised time row (TV screenshot)

/**
 * Artwork Dissolve: the title's artwork covers the video from Play (or a next-episode switch) until the
 * first frame, then dissolves into it. The video layer itself never moves or fades (a SurfaceView ignores alpha).
 */
@Stable
private class CoverState(item: PlexItem?, covered: Boolean) {
    /** Whose artwork and title it shows. */
    var item by mutableStateOf(item)
    /** True until the first frame is steady: the controls and the buffering spinner wait for it. */
    var waiting by mutableStateOf(covered)
    /** The calm spinner. Only after a moment, so a quick start never flashes it. */
    var spinner by mutableStateOf(false)
    /** The next first frame starts the dissolve. */
    var armed = covered
    /** False once the dissolve is over: nothing of the cover is composed or drawn any more. */
    var gone by mutableStateOf(!covered)
    /** 1 = covers the video, 0 = none. Read in the draw/layer phase only. */
    val alpha = Animatable(if (covered) 1f else 0f)
}

/** An audio output as the logs show it: rate, channels, encoding, passthrough, tunneling. */
private fun audioTrackText(c: AudioSink.AudioTrackConfig): String =
    "${c.sampleRate}Hz ch=${Integer.bitCount(c.channelConfig)} enc=${c.encoding} " +
        "passthrough=${if (androidx.media3.common.util.Util.isEncodingLinearPcm(c.encoding)) "no" else "yes"} " +
        "tunneling=${if (c.tunneling) "yes" else "no"}"

/**
 * What fills the time between ready and first frame: decoder and audio-track init, audio playout, first frame and the
 * formats, as times on the elapsedRealtime clock (EventTime.realtimeMs) counted from [StartTiming]'s t0. A few events per
 * start, no per-frame work. A mark the start did not produce (no audio decoder when audio is passed through, a decoder
 * the previous episode already had) is "-".
 */
private class StartTrace : AnalyticsListener {
    // Absolute elapsedRealtime of each event (-1 = none); subtracted from t0 in log().
    private var vdec = ""; private var vdecAt = -1L
    private var adec = ""; private var adecAt = -1L
    private var audioTrack = ""; private var trackAt = -1L
    private var audioStart = -1L; private var firstFrame = -1L
    private var video = "-"; private var audio = "-"
    /** When the picture was let through (see `awaitingSound` in PlayerScreen), and what let it. */
    var gateAt = -1L; var gateBy = "-"
    var logged = false
    /** A line is already due (3 s after playing): one pending log per start. */
    var scheduled = false
    /** The video surfaces the codec of this start has had: the one it was configured with, plus each the view created after (see PlayerScreen's surfaceReady). */
    private var surfaceSets = 0

    fun reset() {
        vdec = ""; vdecAt = -1; surfaceSets = 0; adec = ""; adecAt = -1; audioTrack = ""; trackAt = -1
        audioStart = -1; firstFrame = -1; video = "-"; audio = "-"
        gateAt = -1; gateBy = "-"
        logged = false; scheduled = false
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        vdec = "$decoderName+${initializationDurationMs}ms"; vdecAt = eventTime.realtimeMs
        surfaceSets = 1
    }
    /** The PlayerView's surface was created: a codec that already exists is moved onto it. */
    fun onSurfaceCreated() { if (vdecAt >= 0) surfaceSets++ }
    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        adec = "$decoderName+${initializationDurationMs}ms"; adecAt = eventTime.realtimeMs
    }
    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        trackAt = eventTime.realtimeMs
        audioTrack = audioTrackText(audioTrackConfig)
    }
    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
        if (audioStart < 0) audioStart = eventTime.realtimeMs
    }
    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        if (firstFrame < 0) firstFrame = eventTime.realtimeMs
    }
    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        val hdr = when (format.colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "pq"
            C.COLOR_TRANSFER_HLG -> "hlg"
            null, Format.NO_VALUE -> "-"
            else -> "sdr"
        }
        video = "${format.sampleMimeType} codecs=${format.codecs ?: "-"} ${format.width}x${format.height} hdr=$hdr"
    }
    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        audio = "${format.sampleMimeType}"
    }

    /** One line: times in ms from [t0], `name+<init ms>` for a decoder. */
    fun log(t0: Long, kind: String, ratingKey: String) {
        if (logged) return
        logged = true
        fun at(v: Long) = if (v >= 0) (v - t0).toString() else "-"
        Log.i(
            TAG,
            "starttrace kind=$kind key=$ratingKey vdec=${vdec.ifEmpty { "-" }}@${at(vdecAt)} adec=${adec.ifEmpty { "-" }}@${at(adecAt)} " +
                "audioTrack=${audioTrack.ifEmpty { "-" }}@${at(trackAt)} audioPlayout=${at(audioStart)} firstFrame=${at(firstFrame)} " +
                "picture=${at(gateAt)}:$gateBy video=$video audio=$audio surfaceSets=${if (vdecAt >= 0) surfaceSets.toString() else "-"}",
        )
    }
}

/**
 * One line per playback start (the first title, and each next-episode switch), counted from the Play press
 * (or the switch). Marks only count once prepare() has run, and only the first time per start.
 */
private class StartTiming(var t0: Long, var kind: String) {
    var gen = 0
    var prefetched = false
    /** off = setting off (or a next-episode switch), hit:home = a Home tile's preload was handed over, hit:title = a title page's (adopted ones included), miss = none to hand over. */
    var preload = "off"
    var preloadReady = false
    var meta = -1L; var prepare = -1L; var ready = -1L; var firstFrame = -1L; var playing = -1L
    /** Where the start was asked to begin, and where playback really began (the keyframe before it, see the start's keyframe seek); -1 = not known. */
    var requestedAt = -1L; var actualStart = -1L
    var logged = false
    /** Where the time goes (decoders, audio track): its own line, see [StartTrace]. */
    val trace = StartTrace()

    private fun now() = android.os.SystemClock.elapsedRealtime() - t0

    fun reset(kind: String) {
        t0 = android.os.SystemClock.elapsedRealtime(); this.kind = kind; gen++
        prefetched = false; preload = "off"; preloadReady = false; meta = -1; prepare = -1; ready = -1; firstFrame = -1; playing = -1; logged = false
        requestedAt = -1; actualStart = -1
        trace.reset()
    }
    fun onMeta(fromPrefetch: Boolean) { prefetched = fromPrefetch; meta = now() }
    fun onPrepare() { if (prepare < 0) prepare = now() }
    fun onReady() { if (prepare >= 0 && ready < 0) ready = now() }
    fun onFirstFrame() { if (prepare >= 0 && firstFrame < 0) firstFrame = now() }
    fun onPlaying() { if (prepare >= 0 && playing < 0) playing = now() }
    val complete get() = ready >= 0 && firstFrame >= 0 && playing >= 0

    /**
     * Logs once per start. A missing mark (no first frame reported by a tunneled decoder) shows as "-". [mode]: direct,
     * directstream or transcode. [trueHd]: TrueHD Passthrough is on and not refused (PlayEngine.passesTrueHd).
     */
    fun log(mode: String, bitrateKbps: Int?, ratingKey: String, trueHd: Boolean) {
        if (logged || prepare < 0) return
        logged = true
        fun ms(v: Long) = if (v >= 0) v.toString() else "-"
        Log.i(
            TAG,
            "start kind=$kind key=$ratingKey meta=${ms(meta)} prepare=${ms(prepare)} ready=${ms(ready)} " +
                "firstFrame=${ms(firstFrame)} playing=${ms(playing)} mode=$mode " +
                "bitrate=${bitrateKbps ?: "-"}kbps prefetch=${if (prefetched) "hit" else "miss"} " +
                "preload=$preload${if (preload.startsWith("hit")) " preloadReady=${if (preloadReady) "yes" else "no"}" else ""}" +
                (if (trueHd) " truehd=on" else "") +
                " startAt=${ms(requestedAt)}ms actualStart=${ms(if (actualStart >= 0) actualStart else requestedAt)}ms",
        )
    }
}

/** What the panel on ↑ shows. */
private data class TrackChoice(val label: String, val selected: Boolean, val apply: () -> Unit)

@Composable
fun PlayerScreen(vm: ShelfViewModel, ratingKey: String, fromStart: Boolean) {
    val ctx = LocalContext.current
    val activity = ctx as? android.app.Activity
    val scope = rememberCoroutineScope()
    val server = vm.server
    // One player and one PlayerView carry everything this screen plays: the title and then its next
    // episodes (a new media item on the same player, no new screen, decoder or display mode).
    var loaded by remember { mutableStateOf<PlexItem?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    /** Offset the server's stream (HLS transcode, direct stream) was started at; Exo positions are relative to it. */
    var baseOffset by remember { mutableLongStateOf(0L) }
    /** Where a direct stream is being (re)started (a seek, an audio pick, a wake), until its new session is on the player. */
    var streamTarget by remember { mutableStateOf<Long?>(null) }
    /** Between the end of one episode and the start of the next. */
    var switching by remember { mutableStateOf(false) }
    /** Back or HOME: the player is on its way out (see exit). */
    var exiting by remember { mutableStateOf(false) }
    /** The next episode's metadata did not load: OK tries it again (see switchTo). */
    var failedSwitch by remember { mutableStateOf<PlexItem?>(null) }
    /**
     * The title being loaded is to wait paused: standby or another app came before it could start, or Pause was pressed
     * meanwhile. Read once, when it starts; a switch asked for clears it.
     */
    val startPaused = remember { booleanArrayOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun onScreen() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { startPaused[0] = true }
    /** Episode whose "stopped" is already reported (a manual/auto switch does it early). */
    var stoppedKey by remember { mutableStateOf<String?>(null) }
    val homeRequestsSeen = remember { vm.playerHomeRequests }

    val engine = remember { vm.playEngine() }
    val rate = engine.rate
    // Counted from the Play press when there was one (the press is consumed here), else from this composition.
    val timing = remember {
        val pressed = vm.playPressedAt.also { vm.playPressedAt = 0L }
        val sinceMs = android.os.SystemClock.elapsedRealtime() - pressed
        StartTiming(if (pressed > 0L && sinceMs < 10_000L) pressed else android.os.SystemClock.elapsedRealtime(), "play")
    }
    val player = remember { engine.createPlayer() }
    // Completes when the PlayerView's SurfaceView has its surface. A start must not prepare before: a preloaded source is ready
    // to render at once, so its video codec would be configured with Media3's placeholder surface and moved to the real one
    // later (a second setOutputSurface), and this TV's Dolby Vision mode only engages for the surface the codec was configured with.
    val surfaceReady = remember { kotlinx.coroutines.CompletableDeferred<Unit>() }

    // "Play Transition" setting: the artwork cover (see CoverState); off = the old cut to black.
    val dissolve = remember { vm.prefs.playDissolve }
    val cover = remember { CoverState(vm.playPreview?.takeIf { p -> p.ratingKey == ratingKey }, covered = dissolve) }
    // The picture waits for the sound, at Play and at each episode switch. Tunneled video shows its first frame as soon as
    // it is decoded, while the passthrough audio starts up to ~1 s later on a resume or a switch (starttrace: audioPlayout
    // vs firstFrame), so the black (Cut to Black) or the artwork (Artwork Dissolve) lifts only once the sound plays.
    var awaitingSound by remember { mutableStateOf(true) }
    /** A frame of the current start has been rendered (the dissolve also waits for it). */
    var frameSeen by remember { mutableStateOf(false) }
    // One instance whether the title is still loading or already playing: the logo and spinner keep their state.
    val coverLayer = remember { movableContentOf { PlayCover(vm, cover) } }
    LaunchedEffect(cover.waiting, error) {
        cover.spinner = false
        if (cover.waiting && error == null) { delay(500); cover.spinner = true }
    }

    // Absolute position in the title, regardless of transcode offset.
    fun position(): Long = streamTarget ?: (baseOffset + player.currentPosition.coerceAtLeast(0))
    fun duration(): Long = loaded?.duration ?: (baseOffset + player.duration.coerceAtLeast(0))

    /** Counts the tries to load the title: OK on the error adds one. */
    var loadTry by remember { mutableIntStateOf(0) }
    /** What failed (the error on screen) went unanswered: worth another try once the server answers again. */
    val offline = remember { booleanArrayOf(false) }
    /** That other try was made by itself already, for this trouble: playing again, or a key's try, ends it (triesByItself). */
    val triedItself = remember { booleanArrayOf(false) }
    LaunchedEffect(loadTry) {
        if (server == null) { offline[0] = true; error = "Not connected to a server. Press OK to try again."; return@LaunchedEffect }
        val prefetched = vm.hasPrefetched(ratingKey)
        val answer = runCatching { vm.playable(ratingKey) }
        ensureActive()
        timing.onMeta(prefetched)
        if (cover.item == null) cover.item = answer.getOrNull()
        loaded = answer.getOrNull()
        if (loaded == null) {
            Log.w(TAG, "title not loaded key=$ratingKey: ${answer.exceptionOrNull()?.let(::safeError) ?: "no such item"}")
            error = loadFailureText(answer.exceptionOrNull())
            offline[0] = answer.exceptionOrNull()?.let { e -> requestFailure(e) == RequestFailure.NO_ANSWER } == true
            if (offline[0]) vm.loadFailed()
        }
    }

    /** The preloaded source this player took (a Home tile's or a title page's), if any. */
    var preloaded by remember { mutableStateOf<androidx.media3.exoplayer.source.MediaSource?>(null) }

    DisposableEffect(player) {
        onDispose {
            restoreDisplayMode(activity)
            val cur = loaded
            val at = position(); val d = duration()
            // stop() hands codec/buffer teardown to the playback thread; release() (which blocks
            // the main thread up to 500 ms) runs a moment later, after the screen has settled.
            player.stop()
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                player.release()
                preloaded?.let { src -> engine.finish(src) } // only now: its player is gone
            }, 1500)
            if (cur != null && stoppedKey != cur.ratingKey) vm.reportStopped(cur, at, d)
        }
    }

    val it = loaded
    if (it == null || server == null) {
        // HOME before the title loaded: nothing to dissolve, go straight there.
        LaunchedEffect(vm.playerHomeRequests) { if (vm.playerHomeRequests != homeRequestsSeen) vm.goHomeFresh() }
        // The spinner of the player below (after a moment), unless the artwork shows its own.
        var loadSpinner by remember { mutableStateOf(false) }
        LaunchedEffect(error, loadTry) { loadSpinner = false; if (error == null) { delay(500); loadSpinner = true } }
        val retryFocus = remember { FocusRequester() }
        // A quick start (its metadata prefetched) is over before this: focus comes here only when there is something to wait for.
        LaunchedEffect(error) { delay(50); val _ = runCatching { retryFocus.requestFocus() } }
        LaunchedEffect(Unit) {
            snapshotFlow { vm.serverBack }.drop(1).collect {
                if (error == null || !triesByItself(offline[0], wantsPlay = !startPaused[0], onScreen(), triedItself[0])) return@collect
                Log.i(TAG, "server answers again key=$ratingKey: title asked for again")
                triedItself[0] = true
                error = null
                loadTry++
            }
        }
        Box(
            Modifier.fillMaxSize().background(Color.Black)
                .focusRequester(retryFocus)
                .onPreviewKeyEvent { e ->
                    if (e.key in BACK_KEYS || e.key in VOLUME_KEYS) return@onPreviewKeyEvent false // Back pops the screen, as ever
                    if (e.key in PLAY_KEYS && vm.justAfterPlayKey()) return@onPreviewKeyEvent true
                    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                        if (error != null && (e.key in OK_KEYS || e.key == Key.MediaPlay || e.key == Key.MediaPlayPause)) {
                            startPaused[0] = false; triedItself[0] = false; error = null; loadTry++
                        } else startPaused[0] = startPausedAfter(e.key, startPaused[0])
                    }
                    true
                }
                .focusable(),
            contentAlignment = Alignment.Center,
        ) {
            if (!cover.gone) coverLayer()
            FadeVisibility(loadSpinner && error == null && (cover.gone || cover.item == null)) { Spinner() }
            ErrorText(error, overArt = !cover.gone)
        }
        return
    }
    val epKey = it.ratingKey // everything per-episode below is keyed by it and resets with it
    /** The server's client: direct play, reports, sidecar subtitles, the direct stream ([MediaClient.converts]); the HLS transcode is Plex's alone ([MediaClient.transcodes]). */
    val client = vm.clientFor(server)

    // ---------- player ----------
    /** The server transcode session: a new one when an audio pick restarts the conversion (see pickConvertedAudio). */
    var session by remember(epKey) { mutableStateOf(UUID.randomUUID().toString()) }
    /** The server the direct stream [session] runs on: the title's own, or Plex for 7.1 (see twin); null for none or the HLS transcode. */
    var sessionOn by remember(epKey) { mutableStateOf<PlexServer?>(null) }
    var transcoding by remember(epKey) { mutableStateOf(false) }
    /** With [transcoding]: the server's stream is the direct stream (see startDirectStream), not the HLS transcode. */
    var streaming by remember(epKey) { mutableStateOf(false) }
    /**
     * No direct stream for this title: it failed (decision, start or playback), or direct play failed with what it would
     * copy (not the audio), or the server never converts. Converting is the HLS transcode from then on (where the server makes one).
     */
    var streamFailed by remember(epKey) { mutableStateOf(!client.converts) }
    /** A direct stream session on its way (decision, then start): replaced by the next one, cancelled on leaving. */
    var streamJob by remember(epKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    /** A new session is loading while the player holds the last frame (paused): playback goes on when it is on the player. */
    var resumeAfterLoad by remember(epKey) { mutableStateOf(false) }
    /** The player's own playWhenReady, as state: with [resumeAfterLoad], whether the film is meant to play (wantsPlay). */
    var readyToPlay by remember { mutableStateOf(true) }
    /** A fallback takes the title over: it plays on if it was meant to, and never starts a film paused meanwhile. */
    fun carryOn() {
        val on = wantsPlay(player.playWhenReady, resumeAfterLoad)
        resumeAfterLoad = false
        player.playWhenReady = on
    }
    /**
     * The Plex audio streams the TV plays as they are, from direct play's own track list (null until it was seen), less
     * any it then refused. Empty once direct play failed for another reason: nothing goes back to it.
     */
    var playableAudio by remember(epKey) { mutableStateOf<Set<Long>?>(null) }
    /** A Plex audio stream to select once direct play's tracks are known (a pick back from a server stream). */
    var directAudio by remember(epKey) { mutableStateOf<Long?>(null) }
    /** Where a direct stream that ended early was started again last (see the end of the title). */
    var earlyEndAt by remember(epKey) { mutableLongStateOf(Long.MIN_VALUE / 2) }
    /** Where the last report to the server had the title (see report). */
    val reportedAt = remember(epKey) { longArrayOf(0L) }
    fun playMode() = when { !transcoding -> "direct"; streaming -> "directstream"; else -> "transcode" }
    /** The direct stream session the playback reports name: the one playing, when it runs on the title's own server (not a stream from Plex). */
    fun reportedStream(): String? = session.takeIf { streaming && sessionOn == server }
    // The server stops converting once the player has left (Back, HOME, the next episode); nothing waits for it.
    DisposableEffect(player, epKey) {
        onDispose {
            streamJob?.cancel()
            if (streaming) Log.i(TAG, "direct stream stop session=$session key=$epKey")
            if (transcoding) vm.stopTranscode(session, sessionOn)
            vm.restorePlexStreams() // a Plex part's stream choice changed for this title's stream goes back
        }
    }

    /** The saved position this start began at, until the keyframe seek (below) has been made for it; -1 = none to make. */
    val keyframeStart = remember(epKey) { longArrayOf(-1L) }
    /** The next start is this screen's first: "from the beginning" and the preload are for that one alone. */
    val firstStart = remember { booleanArrayOf(true) }

    fun mediaItemFor(direct: Boolean, startMs: Long): MediaItem {
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        return if (direct && part != null) {
            directMediaItem(client, server, part)
        } else {
            baseOffset = startMs / 1000 * 1000 // the transcoder starts on whole seconds
            val up4k = vm.prefs.conversionUpTo4k && it.media.firstOrNull()?.above1080p == true
            Log.i(TAG, "transcode request key=$epKey at=${startMs}ms quality=${if (up4k) "up to 4K (2160p, hevc accepted)" else "1080p"} setting=${if (vm.prefs.conversionUpTo4k) "up to 4K" else "1080p"}")
            MediaItem.Builder()
                .setUri(vm.plex.transcodeUrl(server, it, startMs, session, vm.prefs.conversionUpTo4k))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setSubtitleConfigurations(subtitleConfigs(vm.plex, server, part))
                .build()
        }
    }

    LaunchedEffect(player, epKey) {
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        engine.downmix = false // the stereo downmix is a fallback of one title: the next one tries the server's surround first
        player.trackSelectionParameters = trackParamsFor(player.trackSelectionParameters, vm.prefs, it, engine.tunneling)
        // Switch the panel to the film's frame rate before the first frame (24p without judder).
        if (vm.prefs.matchFrameRate) {
            part?.streams?.firstOrNull { s -> s.streamType == 1 }?.frameRate?.let { fps -> matchDisplayToFrameRate(activity, fps.toFloat()) }
        }
        val first = firstStart[0]
        firstStart[0] = false
        val start = startPosition(fromStart, first, it.viewOffset)
        baseOffset = 0L // direct play positions are absolute; a transcode sets its own in mediaItemFor
        streamTarget = null
        val item = mediaItemFor(direct = part != null, startMs = start)
        // The first title only (a next-episode switch has no preload): the Home tile's or title page's preload, if it is exactly this.
        val handover = if (vm.prefs.preload && first && part != null) engine.take(item, start) else null
        if (handover != null) {
            preloaded = handover.source
            player.setMediaSource(handover.source, start)
        } else {
            player.setMediaItem(item, if (part != null) start else 0L)
        }
        if (timing.kind == "play" && vm.prefs.preload) {
            timing.preload = when {
                handover == null -> "miss"
                handover.owner == HOME_PRELOAD -> "hit:home"
                else -> "hit:title"
            }
            timing.preloadReady = handover?.ready == true
        }
        transcoding = part == null
        timing.requestedAt = start
        reportedAt[0] = start // what the server holds: a move from here on is worth a report
        keyframeStart[0] = if (part != null && start > 0L) start else -1L
        // The first start only: the view's surface comes with its first layout, tens of ms (a timeout, so it can never hold a start).
        if (!surfaceReady.isCompleted) kotlinx.coroutines.withTimeoutOrNull(1000) { surfaceReady.await() }
        // Standby or another app came first: no decoder is taken there, and on the way back the title waits paused.
        lifecycle.currentStateFlow.first { st -> st.isAtLeast(Lifecycle.State.STARTED) }
        if (exiting) return@LaunchedEffect
        val paused = startPaused[0]
        startPaused[0] = false
        if (paused) Log.i(TAG, "start paused key=$epKey: paused or left the screen while it loaded")
        player.prepare()
        timing.onPrepare()
        player.playWhenReady = !paused
        readyToPlay = !paused // told here too: the player says so only when it changes
    }

    // Start timing marks (see StartTiming). Per episode only for what it logs: the line names this title.
    DisposableEffect(player, epKey) {
        fun emit() = timing.log(playMode(), it.media.firstOrNull()?.bitrate, it.ratingKey, engine.passesTrueHd)
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) timing.onReady() }
            override fun onRenderedFirstFrame() { timing.onFirstFrame(); if (timing.playing >= 0) emit() }
            override fun onIsPlayingChanged(playing: Boolean) {
                if (!playing) return
                // Everything the trace wants has happened 3 s after the first playing (audio playout can trail it).
                if (timing.playing < 0 && !timing.trace.scheduled) {
                    timing.trace.scheduled = true
                    val gen = timing.gen
                    scope.launch { delay(3000); if (timing.gen == gen) timing.trace.log(timing.t0, timing.kind, it.ratingKey) }
                }
                timing.onPlaying()
                if (timing.complete) emit() else {
                    // A tunneled decoder may never report a first frame: log what there is.
                    val gen = timing.gen
                    scope.launch { delay(3000); if (timing.gen == gen) emit() }
                }
            }
        }
        player.addListener(l)
        player.addAnalyticsListener(timing.trace)
        onDispose { player.removeListener(l); player.removeAnalyticsListener(timing.trace) }
    }

    // Resume and episode switch: a start at the saved position decodes from the keyframe before it and drops frames up to it, and
    // tunneled video then waits for its first in-time frame (~2 s to picture). Once the stream's tracks are known (its period is
    // prepared: a seek's keyframe adjustment only applies then) one seek to the same position with PREVIOUS_SYNC starts at that
    // keyframe, inside what is buffered (a preload's too: it began at the same cue point). EXACT is set again in the same breath,
    // for any other seek; scrubbing and the +-keys seek to a keyframe themselves (seekTo). The picture starts up to a few seconds
    // before the saved position.
    DisposableEffect(player, epKey) {
        val l = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val at = keyframeStart[0]
                if (at <= 0L || transcoding || !tracks.containsType(C.TRACK_TYPE_VIDEO)) return
                keyframeStart[0] = -1L
                if (player.playbackState == Player.STATE_IDLE || abs(player.currentPosition - at) > 1500L) return // stopped, or already moved on
                player.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
                player.seekTo(at)
                player.setSeekParameters(SeekParameters.EXACT)
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT && timing.actualStart < 0) {
                    timing.actualStart = newPosition.positionMs
                    Log.i(TAG, "keyframe start key=$epKey asked=${timing.requestedAt}ms at=${newPosition.positionMs}ms")
                }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    DisposableEffect(player, epKey) {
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

    // Scrub thumbnails (Plex BIF, Jellyfin trickplay), loaded in the background.
    var bif by remember(epKey) { mutableStateOf<ScrubThumbs?>(null) }
    LaunchedEffect(epKey, vm.serverBack) { // again after trouble, if they did not come
        if (bif != null) return@LaunchedEffect
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return@LaunchedEffect
        bif = client.scrubIndex(server, part)
        // Plex makes them only with "Generate video preview thumbnails" on, Jellyfin with trickplay on: say which, the scrubber shows none either way.
        Log.i(TAG, "scrub thumbnails key=$epKey indexes=${part.indexes ?: part.tiles?.let { t -> "trickplay ${t.width}x${t.height}" } ?: "-"} count=${bif?.size ?: 0}")
    }

    // Network errors: retry the same stream (a Wi-Fi blip must not downgrade a 4K remux); when the retries run out the
    // error shows and OK tries again (below), never a transcode. The TV refusing the sound: the audio steps below first.
    // Anything else (decoder, format): fall back to a server transcode once if the TV can't play the file itself.
    var netRetries by remember(epKey) { mutableStateOf(0) }
    /** Playback broke off for good and [error] says why: OK tries again (tryAgain). */
    var failed by remember(epKey) { mutableStateOf(false) }
    /** The end was reached and the next episode could not be looked up: with [failed], OK looks again (see atEnd). */
    var endUnknown by remember(epKey) { mutableStateOf(false) }
    /** A network retry is due in a moment: the spinner says so while the player stands idle. */
    var retrying by remember(epKey) { mutableStateOf(false) }

    /** Playback broke off for good: [text] says why. [unanswered]: the server did not answer, and is waited for. */
    fun fail(text: String, unanswered: Boolean) {
        failed = true
        error = text
        offline[0] = unanswered
        if (unanswered) vm.loadFailed() // it is asked again until it answers: serverBack
    }

    /** The failed state ends here and nowhere else: a stream is started again, or playback really runs. */
    fun clearFailure() {
        if (!failed) return
        failed = false
        endUnknown = false
        error = null
    }

    /** The player was stopped in the background, or a retry fell due there: the way back prepares it again (ON_START below). */
    var stoppedInBackground by remember { mutableStateOf(false) }
    /** A direct stream session the server refused (4xx) was already started again with a fresh decision: the next refusal goes to direct play. */
    var freshTried by remember(epKey) { mutableStateOf(false) }
    // Direct play whose audio output the TV refuses (won't open the AudioTrack, or stops taking its data): the picture is
    // fine, so the same stream starts again where it was with gentler audio, each step once per title. Multichannel PCM
    // (AAC 5.1/7.1) first goes to the server's conversion, the direct stream (E-AC3 5.1/7.1, video copied); only when that
    // is refused, fails or cannot be reached does it play as a stereo downmix, still tunneled (this title only:
    // PlayEngine.downmix), so the next title tries surround again. Then this title untunneled; then the server converts
    // the audio (the direct stream, else the transcode). Offload (5003/5004) is never on here.
    var untunneled by remember(epKey) { mutableStateOf(false) }
    /** The audio step taken last (the transcode too), until an audio output opens: logged then, so the log tells which worked. */
    var audioStep by remember(epKey) { mutableStateOf<String?>(null) }
    /** While converting: the badges of the video really playing (see ControlsOverlay), not the file's. */
    var convertedBadges by remember(epKey) { mutableStateOf(emptyList<String>()) }
    /** Plex audio streams whose multichannel PCM this TV refused: the direct stream converts them, the downmix is the fallback. */
    val surroundIds = remember(epKey) { mutableSetOf<Long>() }
    /** The direct stream is running (or starting) for multichannel PCM, with the stereo downmix as the fallback; [surroundId] is its stream. */
    var surroundMode by remember(epKey) { mutableStateOf(false) }
    var surroundId by remember(epKey) { mutableStateOf<Long?>(null) }

    /** What the audio sink was given when it failed with [e]: the decoder's PCM, or the passthrough stream. */
    fun sinkInput(e: PlaybackException): Format? = generateSequence(e.cause) { c -> c.cause }.take(8).firstNotNullOfOrNull { c ->
        (c as? AudioSink.InitializationException)?.format ?: (c as? AudioSink.WriteException)?.format
    }

    /** Takes the next audio step for [e] and names it; null when none is left (the server converts the audio next). */
    fun takeAudioStep(e: PlaybackException): String? {
        val sinkInput = sinkInput(e)
        val multichannel = sinkInput != null && downmixes(sinkInput)
        val step = when {
            // The server's E-AC3 first: no step here, the direct stream is next (the downmix only when it is unavailable).
            multichannel && !streamFailed -> null
            !engine.downmix && multichannel -> { engine.downmix = true; "downmix" }
            engine.tunneling && !untunneled -> {
                untunneled = true
                player.trackSelectionParameters = player.trackSelectionParameters.withTunneling(false)
                "untunneled"
            }
            else -> null
        }
        // TrueHD Passthrough (experimental): TrueHD the TV never listed takes the same steps. Refused with none left (the
        // transcode is next), it is off for later titles too (PlayEngine.trueHdRefused), so they no longer fail first.
        if (engine.passesTrueHd && sinkInput?.sampleMimeType == MimeTypes.AUDIO_TRUEHD) {
            if (step == null) engine.trueHdRefused = true
            Log.w(TAG, "truehd passthrough refused code=${e.errorCodeName} key=$epKey${if (step == null) ": off for later titles" else ""}")
        }
        return step
    }

    // ---------- direct stream ----------
    // Audio the TV cannot play (TrueHD on this TV) is converted by the server while the video is copied as it is, into one
    // progressive MKV (PlexClient.directStreamParams). Its decision comes first: video the server would convert too, or any
    // failure, falls back to the HLS transcode, once per title (streamFailed). The stream cannot seek: a seek, an audio pick,
    // a wake or a network error starts a new session from there, and positions count from its offset (baseOffset), as the
    // HLS transcode's do.
    // The server sends only the one audio stream it converts, so while converting the panel lists the file's own (Plex's list).
    val convertedStreams = remember(epKey) { it.media.firstOrNull()?.parts?.firstOrNull()?.streams.orEmpty().filter { s -> s.streamType == 2 } }
    /** The stream picked or converted here: the item's `selected` flags are stale after a pick. */
    var convertedAudio by remember(epKey) { mutableStateOf<Long?>(null) }
    fun convertedAudioId(): Long? = convertedAudio ?: (convertedStreams.firstOrNull { s -> s.selected } ?: convertedStreams.firstOrNull())?.id
    fun convertedStream(): PlexStream? = convertedStreams.firstOrNull { s -> s.id == convertedAudioId() }
    /** What the direct stream's audio really is (its format on the player): the badges and the panel say who converted it and to what. */
    var streamAudio by remember(epKey) { mutableStateOf<Format?>(null) }

    // Subtitles in the direct stream: the file's own (embedded) streams are muxed into the MKV by the server, one per session,
    // and shown by the player as the stream's own text track. Sidecar files are added by the player as before.
    /** The embedded subtitle streams the stream can carry (the panel lists them as Plex does while streaming). */
    val embeddedSubs = remember(epKey) { embeddedSubtitles(it.media.firstOrNull()?.parts?.firstOrNull()) }
    fun embeddedSub(id: Long?): PlexStream? = embeddedSubs.firstOrNull { s -> s.id == id }
    /** The embedded subtitle stream (Plex's id) the next session carries; null: none. A pick sets it, Off or a sidecar pick clears it. */
    var wantedSub by remember(epKey) { mutableStateOf<Long?>(null) }
    /** [wantedSub] has been worked out from what direct play showed (or the saved choice): once per stretch of direct play. */
    var subResolved by remember(epKey) { mutableStateOf(false) }
    /** The embedded subtitle stream the session on the player carries. */
    var carriedSub by remember(epKey) { mutableStateOf<Long?>(null) }
    /** Embedded streams the server would only burn into the picture: not asked for again, until picked again. */
    val refusedSubs = remember(epKey) { mutableSetOf<Long>() }
    /** The new session's own subtitle track is still to be selected (once its tracks are known). */
    val muxedPending = remember(epKey) { booleanArrayOf(false) }
    /** The embedded subtitle stream the next session asks for: the one wanted, unless the server would only burn it in. */
    fun askedSub(): Long? = wantedSub?.takeIf { x -> x !in refusedSubs && embeddedSub(x) != null }

    // "7.1 from Plex" (Settings → Playback, opt-in): a Jellyfin track above 5.1 the TV cannot play comes from Plex's copy of
    // the title (E-AC3 7.1; Jellyfin's is 5.1). The lookup starts with the title (the title page usually started it already:
    // ShelfViewModel.prefetchPlexTwin); a direct stream that starts meanwhile waits for it a few seconds at most
    // (startDirectStream), and a title that started without it stays without it: no change of server in the middle of it.
    val twinLookup = remember(epKey) { if (vm.wantsPlexTwin(it)) vm.plexTwin(it) else null }
    /** The title's copy on Plex (ShelfViewModel.plexTwin): null until found, when there is none, or after it failed. */
    var twin by remember(epKey) { mutableStateOf<ShelfViewModel.PlexTwin?>(null) }
    /** The lookup has ended or was given up on: [twin] is what it will be. */
    var twinDone by remember(epKey) { mutableStateOf(twinLookup == null) }
    /** Whether Plex converts the streams asked for by id (audioStreamID) rather than its part's selected ones; null: not seen yet. */
    var plexHeedsIds by remember(epKey) { mutableStateOf<Boolean?>(null) }
    /** Tokens a log line must never show: the title's server's and the Plex copy's, also once the copy is dropped. */
    val tokens = remember(epKey) { mutableSetOf(server.token) }
    /** The lookup's answer; null when there is none, it failed or was cancelled (a sign-out). The caller's own cancellation is passed on. */
    suspend fun awaitTwinLookup(): ShelfViewModel.PlexTwin? = try {
        twinLookup?.await()
    } catch (e: kotlinx.coroutines.CancellationException) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        null
    }
    fun twinFound(t: ShelfViewModel.PlexTwin?) {
        twinDone = true
        twin = t
        t?.let { x -> tokens += x.server.token }
    }
    LaunchedEffect(epKey) {
        val t = awaitTwinLookup()
        if (!twinDone) twinFound(t)
    }
    fun redact(text: String) = tokens.fold(text) { t, k -> if (k.isEmpty()) t else t.replace(k, "redacted") }

    /**
     * Plex's tracks for a direct stream of [s] carrying embedded subtitle [subId]: null without a copy on Plex, for a track
     * it is not for, with no matching audio there, or with no match for the subtitle (the subtitle comes first: Jellyfin's
     * 5.1 carries it).
     */
    fun twinPick(s: PlexStream?, subId: Long?): TwinPick? {
        val t = twin?.takeIf { needsPlexForSurround(s) } ?: return null
        val streams = t.part.streams
        val audio = s?.let { x -> matchingStream(x, streams) } ?: return null
        val wanted = subId?.let { x -> embeddedSub(x) }
        val sub = wanted?.let { x -> matchingStream(x, streams) }
        return if (wanted != null && sub == null) null else TwinPick(t, audio, sub)
    }

    /**
     * The panel's note for track [s] the server converts: who converts it and to what ("Plex, E-AC3 7.1", "Jellyfin, E-AC3
     * 5.1"); for the track streaming now, what arrives.
     */
    fun convertNote(s: PlexStream): String {
        if (transcoding && !streaming) return "converted by ${serverName(server.kind)}"
        val now = streamAudio?.takeIf { streaming && s.id == convertedAudioId() }
        if (now != null) return conversionText((sessionOn ?: server).kind, convertedCodecName(now.sampleMimeType), now.channelCount)
        return expectedConversion(if (twinPick(s, askedSub()) != null) ServerKind.PLEX else server.kind, s.channels)
    }

    /** The embedded stream direct play was showing when it hands over to the direct stream (else the saved choice), or null. */
    fun startingSubtitle(): Long? {
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return null
        if (embeddedSubs.isEmpty() || player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return null
        textTracks(player.currentTracks, part).firstOrNull { t -> t.selected }?.let { t ->
            return t.stream?.takeIf { x -> x.key == null && embeddedSub(x.id) != null }?.id
        }
        return startEmbeddedSubtitle(part, vm.prefs.trackChoice(it.titleOwnerKey), vm.prefs.subtitlePick(it.titleOwnerKey))?.id
    }

    /**
     * The very subtitle track picked last for this show or movie, once the tracks are known: Media3 alone takes the one of its
     * language it ranks first. Only where no track was chosen on this stream yet (a pick in the panel is such a choice), and
     * in a server's stream only a sidecar file (the stream's own track is selectMuxedSubtitle's).
     */
    fun applySubtitlePick(tracks: Tracks) {
        val params = player.trackSelectionParameters
        if (muxedPending[0] || carriedSub != null || params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return
        if (tracks.groups.any { g -> g.type == C.TRACK_TYPE_TEXT && params.overrides.containsKey(g.mediaTrackGroup) }) return
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return
        val pick = savedSubtitle(part, vm.prefs.trackChoice(it.titleOwnerKey), vm.prefs.subtitlePick(it.titleOwnerKey)) ?: return
        if (transcoding && pick.key == null) return
        val track = textTracks(tracks, part).firstOrNull { t -> t.stream?.id == pick.id } ?: return
        if (track.selected || !track.group.isTrackSupported(track.index)) return
        Log.i(TAG, "start subtitle stream=${pick.id} lang=${pick.languageCode ?: "-"} title=${pick.title ?: "-"} saved pick selected here key=$epKey: override")
        player.trackSelectionParameters = params.buildUpon()
            .setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.index)).build()
    }

    /** Selects the session's own subtitle track (the one that is no sidecar), switching subtitles on. */
    fun selectMuxedSubtitle(tracks: Tracks) {
        for (g in tracks.groups) if (g.type == C.TRACK_TYPE_TEXT) for (i in 0 until g.length) {
            if (!g.isTrackSupported(i) || isSidecarFormat(g.getTrackFormat(i))) continue
            muxedPending[0] = false
            if (!g.isTrackSelected(i)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
            }
            return
        }
    }

    /** Back to direct play where the server's stream is, with Plex audio stream [s] (one the TV plays as it is; null: the player's own choice). */
    fun backToDirectPlay(s: PlexStream?) {
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return
        clearFailure()
        streamJob?.cancel()
        val at = position()
        streamTarget = null
        if (transcoding) vm.stopTranscode(session, sessionOn)
        session = UUID.randomUUID().toString() // a later conversion is a session of its own
        sessionOn = null
        transcoding = false
        streaming = false
        baseOffset = 0L
        surroundMode = false
        directAudio = s?.id // selected once direct play's tracks are known (onTracksChanged)
        carriedSub = null
        subResolved = false // a later direct stream starts from what direct play shows then
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .apply { s?.let { x -> setPreferredAudioLanguage(x.languageCode?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) }) } }
            .build()
            .withTunneling(engine.tunneling && !untunneled)
        player.setMediaItem(directMediaItem(client, server, part), at)
        player.prepare()
        Log.i(TAG, "direct play audio stream=${s?.id ?: "-"} lang=${s?.languageCode ?: "-"} key=$epKey at=${at}ms")
    }

    /**
     * A server that does not convert (Jellyfin, stage 1) where the HLS transcode would come: a track the TV plays as it is
     * takes over from a refused one ([refused]: the Plex stream the TV refused, taken out of the playable ones), once per
     * stream; with none left, or for anything but the audio, the title fails with a clear message instead.
     */
    fun noConversion(refused: PlexStream?) {
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        refused?.let { r -> playableAudio = playableAudio?.minus(r.id) }
        val best = if (audioStep != null) bestPlayableAudio(part, playableAudio, null) else null
        if (best != null && best.id != refused?.id) {
            Log.w(TAG, "no server conversion key=$epKey: direct play with audio stream=${best.id} codec=${best.codec} ch=${best.channels} instead of stream=${refused?.id ?: "-"}")
            audioStep = "track"
            backToDirectPlay(best)
            carryOn()
        } else {
            Log.w(TAG, "no server conversion key=$epKey audioStep=${audioStep ?: "-"}: not playable here")
            audioStep = null
            player.stop()
            fail(
                if (part == null) "The server lists no file for this title. Press OK to try again."
                else "This title needs a conversion the server can't make for Shelf. Press OK to try again.",
                unanswered = false,
            )
        }
    }

    fun fallBackToTranscode() {
        if (!client.transcodes && streaming) {
            // The server's stream failed, not a track of the file: the best track the TV plays as it is (the converted one's
            // language first), where the stream was. Seeks stay in direct play from here (streamFailed).
            val part = it.media.firstOrNull()?.parts?.firstOrNull()
            val best = bestPlayableAudio(part, playableAudio, convertedStream()) ?: bestPlayableAudio(part, playableAudio, null)
            if (best != null) {
                Log.w(TAG, "no server conversion key=$epKey: the direct stream failed, direct play with audio stream=${best.id} codec=${best.codec} ch=${best.channels}")
                streamFailed = true
                backToDirectPlay(best)
                carryOn()
            } else noConversion(null)
            return
        }
        if (!client.transcodes) {
            var f: Format? = null
            for (g in player.currentTracks.groups) for (i in 0 until g.length) if (g.type == C.TRACK_TYPE_AUDIO && g.isTrackSelected(i)) f = g.getTrackFormat(i)
            noConversion(f?.let { x -> it.media.firstOrNull()?.parts?.firstOrNull()?.let { p -> plexStreamFor(p, 2, x) } })
            return
        }
        clearFailure()
        // From the direct stream: the HLS transcode is a session of its own, and the direct stream's ends.
        if (streaming) { vm.stopTranscode(session, sessionOn); session = UUID.randomUUID().toString(); sessionOn = null }
        streaming = false
        transcoding = true
        // Shelf's own tunneling again: the server's stereo plays tunneled on this TV, and it paces 24p.
        if (untunneled) player.trackSelectionParameters = player.trackSelectionParameters.withTunneling(engine.tunneling)
        player.setMediaItem(mediaItemFor(direct = false, startMs = position()), 0L)
        player.prepare()
        carryOn()
    }

    /**
     * The direct stream cannot carry a title whose multichannel PCM the TV refused (the server refused it, it failed, or the
     * server cannot be reached): direct play again with the stereo downmix, for this title (once, so it does not flap between
     * modes). False when this title was not on that path.
     */
    fun downmixFallback(): Boolean {
        if (!surroundMode || engine.downmix) return false
        val id = surroundId
        val resume = resumeAfterLoad
        engine.downmix = true
        if (id != null) playableAudio = playableAudio?.plus(id) // it plays as it is again (downmixed): no "converted" row
        audioStep = "downmix"
        Log.w(TAG, "audio fallback step=downmix: direct stream unavailable key=$epKey stream=${id ?: "-"}")
        resumeAfterLoad = false
        backToDirectPlay(convertedStreams.firstOrNull { x -> x.id == id })
        if (resume) player.playWhenReady = true
        return true
    }

    /** The direct stream is no option for this title any more (refused, failed or unreachable): the stereo downmix when it is what was being tried, else the HLS transcode. */
    fun streamUnavailable() {
        streamFailed = true
        if (!downmixFallback()) {
            if (audioStep != null) audioStep = "transcode"
            fallBackToTranscode()
        }
    }

    /** Picked streams the server has yet to be told to select on the part (audio, subtitle): kept until it took them, through retries and seeks. */
    val pendingSave = remember(epKey) { arrayOfNulls<Long>(2) }

    /** The server did not answer for a stream being started ([e]): true after a wait when it is worth asking again. */
    suspend fun anotherTry(what: String, e: Throwable): Boolean {
        if (netRetries >= NET_TRIES) return false
        netRetries++
        Log.w(TAG, "direct stream $what not answered key=$epKey try=$netRetries: ${redact(safeError(e))}: asked again")
        delay(1500L * netRetries)
        return true
    }

    /**
     * No answer for a stream being started, through every try ([e]): nothing was refused, so nothing about how the title plays
     * changes. Direct play still running (a track picked in the panel) plays on with the track it had ([audioBefore]); else
     * the error, and OK asks again for this very stream at the same place (streamTarget).
     */
    fun streamUnanswered(e: Throwable, audioBefore: Long?) {
        Log.w(TAG, "direct stream not answered key=$epKey: ${redact(safeError(e))}: given up")
        if (!streaming && (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)) {
            streamTarget = null
            netRetries = 0
            convertedAudio = audioBefore
            pendingSave.fill(null)
            surroundMode = false
            subResolved = false // worked out anew from what direct play shows then
            vm.say("Can't reach the server. The audio was not changed.")
        } else fail(loadFailureText(e), unanswered = true)
    }

    /**
     * Starts a direct stream session at [atMs] converting Plex audio stream [s] (null: the server's selected one) and carrying
     * the embedded subtitle [wantedSub], if any: a new session, its decision, then the stream; the session it replaces ends
     * first (stop awaited, at most 1 s), then the new one goes on the player. [saveSub]: a subtitle just picked, saved on the part like an audio pick is (the
     * server takes the part's selected streams). Meanwhile whatever plays plays on, and [position] reads [atMs].
     */
    fun startDirectStream(s: PlexStream?, atMs: Long, saveSub: Long? = null) {
        clearFailure()
        // Never reached on a server that does not convert (streamFailed starts true there): should it be, the same as a refusal.
        if (!client.converts) { streamUnavailable(); return }
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        val audioBefore = convertedAudio
        if (s != null && s.id != convertedAudioId()) pendingSave[0] = s.id
        if (saveSub != null) pendingSave[1] = saveSub
        if (s != null) convertedAudio = s.id
        if (!subResolved) { subResolved = true; wantedSub = startingSubtitle() }
        streamJob?.cancel()
        streamTarget = atMs
        // The stream on the player stops where it is while the new session loads: the last frame stays (PlayerView keeps it
        // while streaming), with the buffering spinner, instead of picture and sound running on and then jumping.
        if (streaming && player.playWhenReady) { resumeAfterLoad = true; player.playWhenReady = false }
        var next = UUID.randomUUID().toString()
        streamJob = scope.launch {
            var started = false
            /** The server this session is asked of: the title's own, or Plex for 7.1 (set below, once the copy on Plex is known). */
            var on = server
            try {
                // A track the copy on Plex is for, its lookup still running (a start): waited for, a few seconds at most. Past
                // that, Jellyfin's 5.1 for the whole title.
                if (!twinDone && needsPlexForSurround(s)) {
                    val t = kotlinx.coroutines.withTimeoutOrNull(TWIN_WAIT_MS) { awaitTwinLookup() }
                    if (!twinDone) {
                        if (t == null && twinLookup?.isCompleted != true) Log.w(TAG, "plex twin key=$epKey: not found in ${TWIN_WAIT_MS}ms: jellyfin's conversion for this title")
                        twinFound(t)
                    }
                    if (exiting || switching || loaded?.ratingKey != epKey) return@launch
                }
                val hook = directStreamHook()
                // The embedded subtitle asked for: dropped for good (until picked again) when the server would burn it in.
                var subId = askedSub()
                // 7.1 from Plex: the Jellyfin track's match on Plex's copy (and the subtitle's), when there is one.
                val pick = twinPick(s, subId)
                if (pick == null && twin != null && needsPlexForSurround(s) && subId != null) {
                    Log.i(TAG, "direct stream from plex not used key=$epKey: subtitle stream=$subId has no match there: jellyfin's conversion carries it")
                }
                if (pick != null) on = pick.twin.server
                val want = pick?.let { p -> StreamSelection(p.audio.id, p.subtitle?.id) }
                if (pick == null && part != null) {
                    // The server converts the part's selected stream, whatever audioStreamID says (the HLS transcode does).
                    while (pendingSave.any { x -> x != null }) {
                        val e = runCatching { client.setStreams(server, part.id, pendingSave[0], pendingSave[1]) }.exceptionOrNull()
                        ensureActive()
                        if (e != null && requestFailure(e) == RequestFailure.NO_ANSWER) {
                            // Started without it the server would convert the track selected before.
                            if (!anotherTry("choice", e)) { streamUnanswered(e, audioBefore); return@launch }
                            if (exiting || switching || loaded?.ratingKey != epKey) return@launch
                            continue
                        }
                        if (e != null) Log.w(TAG, "direct stream streams not saved audio=${pendingSave[0] ?: "-"} subtitle=${pendingSave[1] ?: "-"} key=$epKey")
                        pendingSave.fill(null)
                    }
                } else if (pick != null && want != null && plexHeedsIds == false) {
                    // Plex converts its part's selected streams, not the ids asked for (seen earlier in this title): the matching
                    // ones are selected there first, and put back once the session has started (ShelfViewModel.restorePlexStreams).
                    if (!vm.selectPlexStreams(pick.twin, want)) Log.w(TAG, "direct stream plex streams not selected audio=${want.audio} key=$epKey")
                    ensureActive()
                }
                var plan: DirectStreamPlan?
                var why: String?
                while (true) {
                    // The stream's own ids: Plex's matching subtitle stream when the stream comes from Plex.
                    val askSub = if (pick == null) subId else pick.subtitle?.id?.takeIf { subId != null }
                    // Asked for every session, a seek's too: a start after a decision reused from the session before was
                    // refused (HTTP 400) about every other time on the TV; with its own decision none was.
                    val answer = runCatching {
                        if (pick != null) vm.plex.directStream(on, pick.twin.item, atMs, next, pick.audio.id, askSub, hook, pick.twin.mediaIndex)
                        else client.directStream(server, it, atMs, next, s?.id, askSub, hook)
                    }
                    ensureActive()
                    if (exiting || switching || loaded?.ratingKey != epKey) return@launch
                    // Never answered: nothing is decided. Asked again; Plex's copy of a Jellyfin title only twice (its own server may answer).
                    val unanswered = answer.exceptionOrNull()?.takeIf { e -> requestFailure(e) == RequestFailure.NO_ANSWER }
                    if (unanswered != null && (pick == null || netRetries < 2)) {
                        if (!anotherTry("decision", unanswered)) { streamUnanswered(unanswered, audioBefore); return@launch }
                        if (exiting || switching || loaded?.ratingKey != epKey) return@launch
                        vm.stopTranscode(next, on)
                        next = UUID.randomUUID().toString()
                        continue
                    }
                    plan = answer.getOrNull()
                    Log.i(
                        TAG,
                        "direct stream params key=$epKey at=${atMs}ms${if (pick != null) " from plex key=${pick.twin.item.ratingKey} media=${pick.twin.mediaIndex}" else ""}" +
                            "${if (hook.isNotEmpty()) " debug.shelf.ds=\"$hook\"" else ""}: ${plan?.request ?: "-"}",
                    )
                    plan?.decision?.let { d -> Log.i(TAG, "direct stream decision key=$epKey $d") }
                    why = plan?.refusal ?: answer.exceptionOrNull()?.let { e -> "request failed ${safeError(e)}" }
                    // From Plex: does it convert the tracks asked for by id? If not, they are selected on its part and asked again.
                    if (pick != null && want != null && plan != null && why == null && plexHeedsIds != false) {
                        val heard = plan.audioStream == want.audio && (askSub == null || plan.subtitleStream == askSub)
                        if (plexHeedsIds == null || !heard) {
                            Log.i(
                                TAG,
                                "direct stream from plex key=$epKey: asked audio=${want.audio} subtitle=${askSub ?: "-"}, plex takes audio=${plan.audioStream ?: "-"} " +
                                    "subtitle=${plan.subtitleStream ?: "-"}: ${if (heard) "as asked, nothing selected on plex" else "selected on its part for the session"}",
                            )
                        }
                        plexHeedsIds = heard
                        if (!heard) {
                            vm.stopTranscode(next, on)
                            next = UUID.randomUUID().toString()
                            if (!vm.selectPlexStreams(pick.twin, want)) Log.w(TAG, "direct stream plex streams not selected audio=${want.audio} key=$epKey")
                            ensureActive()
                            continue
                        }
                    }
                    if (pick != null && want != null && why == null && plan?.audioStream != null && plan.audioStream != want.audio) {
                        // Neither the id nor the part's selection made Plex take the track (or its copy: mediaIndex): the right
                        // track in 5.1 from Jellyfin rather than another one in 7.1.
                        why = "plex converts audio=${plan.audioStream}, not ${want.audio}, with it selected on the part"
                    }
                    // From Plex, any refusal (a subtitle it would burn in too) is Jellyfin's conversion below, the subtitle kept.
                    if (why == null || askSub == null || subId == null || pick != null) break
                    // Same stream without the subtitle (a new session: the old one may keep its decision).
                    Log.w(TAG, "direct stream subtitle stream=$subId refused key=$epKey: ${redact(why)}: without it")
                    refusedSubs += subId
                    if (wantedSub == subId) wantedSub = null
                    subId = null
                    vm.stopTranscode(next, on)
                    next = UUID.randomUUID().toString()
                }
                if (why != null || plan == null) {
                    if (pick != null) {
                        // Plex would not copy the video (or did not answer): Jellyfin's own conversion (5.1) for this title.
                        Log.w(TAG, "direct stream from plex not used key=$epKey: ${redact(why ?: "-")}: jellyfin's conversion")
                        twin = null
                        startDirectStream(s, atMs)
                        return@launch
                    }
                    Log.w(TAG, "direct stream not used key=$epKey: ${redact(why ?: "-")}: ${if (surroundMode && !engine.downmix) "stereo downmix" else "transcode"}")
                    streamUnavailable()
                    streamTarget = null
                    return@launch
                }
                // The session it replaces ends first, and the new one starts once the server has answered the stop (bounded):
                // started together they raced on the server (400 on start.mkv, TV log 2026-12-21). The player still holds the
                // old stream meanwhile (paused, last frame): an error from it is ignored (onPlayerError).
                session.takeIf { transcoding }?.let { old ->
                    Log.i(TAG, "direct stream stop session=$old key=$epKey: replaced")
                    vm.stopTranscodeAndWait(old, sessionOn)
                    ensureActive()
                    if (exiting || switching || loaded?.ratingKey != epKey) return@launch
                }
                session = next
                sessionOn = on
                transcoding = true
                streaming = true
                // Shelf's own tunneling again, as for the HLS transcode: this is the server's stream.
                if (untunneled) player.trackSelectionParameters = player.trackSelectionParameters.withTunneling(engine.tunneling)
                baseOffset = directStreamBaseOffsetMs(atMs, plan.keepsTimestamps)
                // The title's own sidecar subtitles beside the stream's own (a stream from Plex too: the same film).
                val sidecars = if (plan.sidecars) subtitleConfigs(client, server, part) else emptyList()
                val item = MediaItem.Builder()
                    .setUri(plan.url)
                    .setMimeType(MimeTypes.VIDEO_MATROSKA)
                    .setSubtitleConfigurations(sidecars)
                    .build()
                carriedSub = subId?.takeIf { plan.carriesSubtitle }
                if (subId != null && carriedSub == null) Log.w(TAG, "direct stream subtitle stream=$subId not carried key=$epKey")
                if (carriedSub != null) {
                    // Subtitles on and the session's own track chosen as soon as its tracks are known (onTracksChanged).
                    muxedPending[0] = true
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
                }
                player.setMediaSource(engine.streamSource(item, baseOffset * 1000), 0L)
                player.prepare()
                started = true
                streamTarget = null
                streamAudio = null // the badges name it again once the session's audio is known
                if (resumeAfterLoad) { resumeAfterLoad = false; player.playWhenReady = true }
                Log.i(
                    TAG,
                    "direct stream start key=$epKey at=${atMs}ms session=$next on=${serverName(on.kind)} audio stream=${s?.id ?: "-"}" +
                        "${if (pick != null) " from plex stream=${pick.audio.id} ch=${pick.audio.channels}" else ""} subtitle stream=${carriedSub ?: "-"}",
                )
            } finally {
                // Asked about but never started (replaced, refused, left): the server may still hold it.
                if (!started) vm.stopTranscode(next, on)
            }
        }
    }

    /** The stream from Plex (7.1) failed: Jellyfin's own conversion from here, for this title. False when it was not from Plex. */
    fun dropTwin(why: String): Boolean {
        val on = sessionOn
        if (twin == null || on == null || on == server) return false
        Log.w(TAG, "direct stream from plex failed key=$epKey: $why: jellyfin's conversion")
        twin = null
        startDirectStream(convertedStream(), position())
        return true
    }

    /**
     * The Plex audio stream this title should start with (its saved language, else Plex's selected stream: as
     * trackParamsFor) when only tracks the TV cannot play carry that language; null when one it plays does, or none does.
     */
    fun unplayableStartAudio(tracks: Tracks, part: PlexPart): PlexStream? {
        fun norm(l: String?) = l?.let { c -> androidx.media3.common.util.Util.normalizeLanguageCode(c) }
        val selected = convertedStreams.firstOrNull { s -> s.selected }
        val lang = norm(vm.prefs.trackChoice(it.titleOwnerKey)?.first ?: selected?.languageCode) ?: return null
        var unplayable: Format? = null
        for (g in tracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            if (norm(f.language) != lang) continue
            if (g.isTrackSupported(i)) return null
            if (unplayable == null) unplayable = f
        }
        val f = unplayable ?: return null
        return selected?.takeIf { s -> norm(s.languageCode) == lang } ?: plexStreamFor(part, 2, f)
    }

    /** The stream of [part] the user last picked for this show or movie (exact, else the same kind of track), or null. */
    fun savedAudioPick(part: PlexPart): PlexStream? = vm.prefs.audioPick(it.titleOwnerKey)?.resolve(part.streams)

    /** The Plex stream of the audio direct play plays now when it decodes to multichannel PCM, else null. */
    fun selectedSurroundStream(tracks: Tracks, part: PlexPart): PlexStream? {
        for (g in tracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            if (g.isTrackSelected(i) && g.isTrackSupported(i) && decodesToMultichannelPcm(f)) return plexStreamFor(part, 2, f)
        }
        return null
    }

    /** The Plex stream of the audio direct play had selected when it failed with [e] (else of what the sink was given). */
    fun failedPlexAudio(e: PlaybackException): PlexStream? {
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return null
        var f: Format? = null
        for (g in player.currentTracks.groups) for (i in 0 until g.length) {
            if (g.type == C.TRACK_TYPE_AUDIO && g.isTrackSelected(i)) f = g.getTrackFormat(i)
        }
        return (f ?: sinkInput(e))?.let { x -> plexStreamFor(part, 2, x) }
    }

    DisposableEffect(player, epKey) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                if (playing) { netRetries = 0; freshTried = false; triedItself[0] = false; clearFailure() }
            }
            /** The same stream again in a moment, longer each time. */
            fun retrySoon() {
                netRetries++
                scope.launch {
                    retrying = true
                    try { delay(1500L * netRetries) } finally { retrying = false }
                    // Left, another episode, or something else started it again meanwhile (a seek's new session, OK).
                    if (exiting || switching || loaded?.ratingKey != epKey || streamTarget != null || player.playbackState != Player.STATE_IDLE) return@launch
                    if (!onScreen()) { stoppedInBackground = true; return@launch } // goes on from here on the way back
                    // The direct stream cannot carry on where it broke off: a new session from there. Either plays on
                    // only if the film was not paused meanwhile: the player keeps that through the error.
                    if (streaming) startDirectStream(convertedStream(), position()) else player.prepare()
                }
            }
            override fun onPlayerError(e: PlaybackException) {
                Log.w(TAG, "playback error ${e.errorCodeName}", e)
                // A session on its way replaces the stream on the player (its old session is being stopped): that stream's
                // errors do not matter, the new one starts from the same target.
                if (streaming && streamTarget != null) return
                val status = generateSequence(e.cause) { c -> c.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                // The server refused the direct stream (an HTTP error on start.mkv, its one request).
                val refused = (e.cause as? HttpDataSource.InvalidResponseCodeException)
                    ?.takeIf { x -> streaming && isDirectStreamPath(x.dataSpec.uri.path) }
                if (refused != null) {
                    val body = redact(String(refused.responseBody).take(300).replace(Regex("\\s+"), " "))
                    val part = it.media.firstOrNull()?.parts?.firstOrNull()
                    // The stereo downmix is the fallback of a surround pick (a stream the TV cannot play as it is): not this one.
                    val bestAudio = bestPlayableAudio(part, playableAudio, convertedStream()).takeUnless { surroundMode && !engine.downmix }
                    val fallback = if (surroundMode && !engine.downmix) "stereo downmix" else "transcode"
                    val step = startFailureStep(refused.responseCode, freshTried, bestAudio != null, triesLeft = netRetries < NET_TRIES)
                    if (step != StartFailureStep.FRESH_SESSION && step != StartFailureStep.RETRY && dropTwin("http=${refused.responseCode} body=$body")) return
                    when (step) {
                        StartFailureStep.RETRY -> {
                            Log.w(TAG, "direct stream start failed http=${refused.responseCode} body=$body key=$epKey: asked again")
                            retrySoon()
                        }
                        StartFailureStep.FRESH_SESSION -> {
                            Log.w(TAG, "direct stream start failed http=${refused.responseCode} body=$body key=$epKey: new session, fresh decision")
                            freshTried = true
                            startDirectStream(convertedStream(), position())
                        }
                        StartFailureStep.DIRECT_PLAY -> {
                            Log.w(TAG, "direct stream start failed http=${refused.responseCode} body=$body key=$epKey: refused twice, direct play with audio stream=${bestAudio?.id} codec=${bestAudio?.codec} ch=${bestAudio?.channels}")
                            val resume = resumeAfterLoad
                            resumeAfterLoad = false
                            streamFailed = true // seeks stay in direct play from here: no flapping between the modes
                            backToDirectPlay(bestAudio)
                            if (resume) player.playWhenReady = true
                        }
                        StartFailureStep.SERVER_FALLBACK -> {
                            Log.w(TAG, "direct stream start failed http=${refused.responseCode} body=$body key=$epKey: $fallback")
                            streamUnavailable()
                        }
                    }
                } else if (e.errorCode in 2000..2999) {
                    if (isRetryableNetworkError(e.errorCode, status) && netRetries < NET_TRIES) {
                        retrySoon()
                    } else {
                        // A refusal (4xx) is the server's answer, not a lost connection: retrying it only buffers for ever.
                        if (isRefusalStatus(status)) Log.w(TAG, "playback refused http=$status code=${e.errorCodeName} key=$epKey mode=${playMode()}: not retried")
                        fail(playbackFailureText(e.errorCode, status), unanswered = isRetryableNetworkError(e.errorCode, status))
                    }
                } else if (!transcoding) {
                    val audioOut = e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                        e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
                    val step = if (audioOut) takeAudioStep(e) else null
                    // No step left: the server converts the audio, in the direct stream (the video kept) unless that failed.
                    val toStream = audioOut && step == null && !streamFailed
                    val serverStep = if (toStream) "directstream" else "transcode"
                    if (audioOut) Log.w(TAG, "audio fallback step=${step ?: serverStep} code=${e.errorCodeName} key=$epKey")
                    audioStep = if (audioOut) step ?: serverStep else null
                    when {
                        step != null -> {
                            // Same stream, same position, playing or paused: the player kept all three through the error.
                            player.prepare()
                        }
                        toStream -> {
                            // The refused track's stream no longer counts as one the TV plays as it is.
                            val refusedAudio = failedPlexAudio(e)
                            refusedAudio?.let { r -> playableAudio = playableAudio?.minus(r.id) }
                            if (sinkInput(e)?.let { f -> downmixes(f) } == true) {
                                // Multichannel PCM: the server's E-AC3 5.1/7.1 first, the stereo downmix if that fails.
                                engine.surroundPcmRefused = true
                                surroundMode = true
                                surroundId = refusedAudio?.id
                                refusedAudio?.let { r -> surroundIds += r.id }
                                Log.i(TAG, "multichannel PCM refused key=$epKey stream=${refusedAudio?.id ?: "-"}: direct stream, stereo downmix if it fails")
                            }
                            startDirectStream(refusedAudio ?: convertedStream(), position())
                        }
                        else -> {
                            // Not the audio: direct play cannot play this file, so no audio pick goes back to it, and the
                            // direct stream (the same video) is not tried: the transcode, as it was.
                            if (!audioOut) { playableAudio = emptySet(); streamFailed = true }
                            fallBackToTranscode()
                        }
                    }
                } else if (streaming) {
                    if (!dropTwin(e.errorCodeName)) {
                        Log.w(TAG, "direct stream failed code=${e.errorCodeName} key=$epKey: ${if (surroundMode && !engine.downmix) "stereo downmix" else "transcode"}")
                        streamUnavailable()
                    }
                } else {
                    fail(playbackFailureText(e.errorCode, status), unanswered = false)
                }
            }
            override fun onTracksChanged(tracks: Tracks) {
                applySubtitlePick(tracks)
                if (!tracks.containsType(C.TRACK_TYPE_AUDIO)) return
                // Audio the TV can neither decode nor pass through (none selected, and not turned off).
                val none = !tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) &&
                    !player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)
                if (transcoding) {
                    // The direct stream's audio is the server's own conversion: if even that does not play here, the transcode.
                    if (streaming && none) {
                        Log.w(TAG, "direct stream audio not playable here key=$epKey: ${if (surroundMode && !engine.downmix) "stereo downmix" else "transcode"}")
                        streamUnavailable()
                    } else if (streaming && muxedPending[0]) selectMuxedSubtitle(tracks)
                    return
                }
                val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return
                // Direct play's own track list, the first time: which of the file's streams the TV plays as they are.
                val first = playableAudio == null
                if (first) playableAudio = buildSet {
                    for (g in tracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length) {
                        if (g.isTrackSupported(i)) plexStreamFor(part, 2, g.getTrackFormat(i))?.let { s -> add(s.id) }
                    }
                }
                // Back from a server stream with a stream picked there: exactly that track.
                directAudio?.let { want ->
                    directAudio = null
                    for (g in tracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length) {
                        if (g.isTrackSupported(i) && plexStreamFor(part, 2, g.getTrackFormat(i))?.id == want) {
                            if (!g.isTrackSelected(i)) {
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                            }
                            return
                        }
                    }
                }
                // Multichannel PCM this TV refused before: straight to the direct stream, no refused start first.
                if (engine.surroundPcmRefused && !engine.downmix && !streamFailed && !none) {
                    val st = selectedSurroundStream(tracks, part)
                    if (st != null) {
                        Log.i(TAG, "start audio stream=${st.id} lang=${st.languageCode ?: "-"} is multichannel PCM, refused here before key=$epKey: direct stream")
                        surroundMode = true
                        surroundId = st.id
                        surroundIds += st.id
                        playableAudio = playableAudio?.minus(st.id)
                        player.stop()
                        startDirectStream(st, position())
                        return
                    }
                }
                // No playable audio: the server converts it, rather than the film playing silent. A file with no audio at all
                // still plays as it is. At the start, the same for the language the title should start with when no track of it
                // plays here (not another language).
                val wanted = if (first || none) unplayableStartAudio(tracks, part) else null
                // The track the user picked last (not only its language), at the start: one direct play cannot play goes to
                // the direct stream, one it can play but did not select is selected. Only once, so a failed stream is not retried.
                val pick = if (first) savedAudioPick(part) else null
                val pickPlayable = pick != null && pick.id in playableAudio.orEmpty()
                if (pick != null && pickPlayable && !none) {
                    for (g in tracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length) {
                        if (g.isTrackSupported(i) && plexStreamFor(part, 2, g.getTrackFormat(i))?.id == pick.id) {
                            if (!g.isTrackSelected(i)) {
                                Log.i(TAG, "start audio stream=${pick.id} saved pick selected here key=$epKey: override")
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                                return
                            }
                        }
                    }
                }
                val pickStream = pick?.takeIf { !pickPlayable }
                when {
                    none && streamFailed -> {
                        Log.w(TAG, "no playable audio track key=$epKey: transcode")
                        fallBackToTranscode()
                    }
                    none -> {
                        Log.w(TAG, "no playable audio track key=$epKey: direct stream")
                        player.stop()
                        startDirectStream(pickStream ?: wanted ?: convertedStream(), position())
                    }
                    pickStream != null && !streamFailed -> {
                        Log.i(TAG, "start audio stream=${pickStream.id} saved pick not playable here key=$epKey: direct stream")
                        player.stop()
                        startDirectStream(pickStream, position())
                    }
                    wanted != null && !streamFailed -> {
                        Log.i(TAG, "start audio lang=${wanted.languageCode ?: "-"} stream=${wanted.id} not playable here key=$epKey: direct stream")
                        player.stop()
                        startDirectStream(wanted, position())
                    }
                }
            }
        }
        val a = object : AnalyticsListener {
            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                val step = audioStep ?: return
                audioStep = null
                Log.i(TAG, "audio fallback step=$step ok key=$epKey audioTrack=${audioTrackText(audioTrackConfig)}")
            }
            override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                // Only once the conversion's tracks are known: a late event of direct play before it must not count.
                if (transcoding && player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)) {
                    convertedBadges = playingVideoBadges(format)
                    // Jellyfin's direct stream has no decision to read: should its "copy" of the video not be the file's, say so.
                    val src = it.media.firstOrNull()?.parts?.firstOrNull()?.streams?.firstOrNull { x -> x.streamType == 1 }
                    if (streaming && sessionOn?.isJellyfin == true && src != null && !copiedVideo(src.codec, src.doviPresent == true, format.sampleMimeType)) {
                        Log.w(TAG, "direct stream video differs key=$epKey: file=${src.codec ?: "-"}${if (src.doviPresent == true) " dolby vision" else ""} stream=${format.sampleMimeType} codecs=${format.codecs ?: "-"}")
                    }
                }
            }
            override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                if (streaming && player.currentTracks.containsType(C.TRACK_TYPE_AUDIO)) streamAudio = format
            }
        }
        player.addListener(l)
        player.addAnalyticsListener(a)
        onDispose { player.removeListener(l); player.removeAnalyticsListener(a) }
    }

    // ---------- progress reporting ----------
    var isPlaying by remember { mutableStateOf(false) }
    /** When the player was paused (elapsedRealtime; 0 while it plays): see RESUME_REWIND_AFTER_MS. */
    val pausedAt = remember { longArrayOf(0L) }
    // Read only where it is shown or compared (derived below, the overlay): a tick must not
    // recompose the screen while the controls are hidden.
    val pos = remember(epKey) { mutableLongStateOf(0L) }
    var buffering by remember { mutableStateOf(true) }
    /** Tells the server where the title stands; one it does not answer to is kept by the ViewModel (PlaybackReports). */
    fun report(state: String, at: Long = position()) {
        reportedAt[0] = at
        vm.report(it, state, at, duration(), reportedStream())
    }
    /** A film that is not playing has moved since its last report (a seek while paused): no pause and no tick would tell. */
    fun reportMove() {
        if (exiting || switching || stoppedKey == epKey || !movedSinceReport(reportedAt[0], position())) return
        report("paused")
    }
    DisposableEffect(player, epKey) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (switching || streamTarget != null) return // this episode's "stopped" is already on its way / a new session is loading (held, not paused)
                report(if (playing) "playing" else "paused")
            }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                // A stream from Plex is playing: Plex has decided its session, so a stream choice set on its part for it goes back
                // now (not while the next session is being asked for: it may need that choice).
                if (state == Player.STATE_READY && vm.hasPlexStreamsToRestore && streamJob?.isActive != true) vm.restorePlexStreams()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                readyToPlay = playWhenReady
                pausedAt[0] = if (playWhenReady) 0L else android.os.SystemClock.elapsedRealtime()
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    // ---------- picture waits for sound (see awaitingSound) ----------
    fun letPictureThrough(by: String) {
        if (!awaitingSound) return
        awaitingSound = false
        timing.trace.gateAt = android.os.SystemClock.elapsedRealtime(); timing.trace.gateBy = by
    }
    DisposableEffect(player) {
        val sound = object : AnalyticsListener {
            override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) =
                letPictureThrough("sound")
        }
        val frame = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                frameSeen = true
                // Nothing to wait for: no audio track is playing.
                if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) letPictureThrough("silent")
            }
        }
        player.addAnalyticsListener(sound)
        player.addListener(frame)
        onDispose { player.removeAnalyticsListener(sound); player.removeListener(frame) }
    }
    // Never holds the picture for long: a sound that does not report is let go after 3 s of playing.
    LaunchedEffect(awaitingSound, isPlaying) {
        if (awaitingSound && isPlaying) { delay(3000); letPictureThrough("timeout") }
    }

    // Paused before the sound came (Pause while it loads, standby): no sound will lift the black or the artwork, so the frame does,
    // or a moment later for a tunneled decoder that reports none while paused.
    LaunchedEffect(awaitingSound, readyToPlay, resumeAfterLoad, frameSeen, buffering, switching, error) {
        if (!awaitingSound || switching || buffering || error != null || wantsPlay(readyToPlay, resumeAfterLoad)) return@LaunchedEffect
        if (!frameSeen) delay(1000)
        letPictureThrough("paused")
        frameSeen = true
    }

    LaunchedEffect(player, epKey) {
        var tick = 0
        while (isActive) {
            if (!switching) {
                pos.longValue = position()
                if (++tick % 20 == 0 && player.isPlaying) {
                    report("playing", pos.longValue) // waits for nothing: a slow server must not freeze the clock / skip-intro checks
                }
            }
            delay(500)
        }
    }

    // ---------- markers / next episode ----------
    val intro = it.markers.firstOrNull { m -> m.type == "intro" }
    /** Skip Intro was used in this episode: its pill does not come back (a rewind into it is on purpose). */
    var introSkipped by remember(epKey) { mutableStateOf(false) }
    // Derived: the screen only recomposes when a boundary is crossed, not on every position tick.
    val inIntro by remember(epKey) { derivedStateOf { showsSkipIntro(pos.longValue, intro, introSkipped) } }
    // The episodes beside this one and the strip's cards, once per episode and off the main thread: pressing Down never waits on
    // the network. What the server did not answer (Found.Failed) is not "there is none": it is asked again (askNeighbours).
    fun <T> unasked(): Found<T> = if (it.isEpisode) Found.Asking else Found.Known(null)
    var next by remember(epKey) { mutableStateOf(unasked<PlexItem>()) }
    var previous by remember(epKey) { mutableStateOf(unasked<PlexItem>()) }
    var strip by remember(epKey) { mutableStateOf(unasked<List<StripEntry>>()) }
    val nextEpisode by remember(epKey) { derivedStateOf { (next as? Found.Known)?.value } }
    val previousEpisode by remember(epKey) { derivedStateOf { (previous as? Found.Known)?.value } }
    /** Null while not known, empty when there is nothing to show. */
    val stripEntries by remember(epKey) { derivedStateOf { (strip as? Found.Known)?.let { k -> k.value.orEmpty() } } }
    val neighbourJob = remember(epKey) { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    /** Asks for what is not known of them; one question at a time, which a second caller joins. */
    fun askNeighbours(): kotlinx.coroutines.Job = neighbourJob[0]?.takeIf { j -> j.isActive } ?: scope.launch {
        kotlinx.coroutines.coroutineScope {
            if (next !is Found.Known) launch { next = found { vm.nextEpisode(it) } }
            if (previous !is Found.Known) launch { previous = found { vm.previousEpisode(it) } }
            if (strip !is Found.Known) launch {
                strip = found { loadEpisodeStrip(vm, it) }
                stripEntries?.let { entries -> vm.loadEpisodeScores(entries.map { s -> s.item }) } // the cards' IMDb scores, before the strip is opened
            }
        }
        if (listOf(next, previous, strip).any { f -> f is Found.Failed }) {
            Log.w(TAG, "episodes not looked up key=$epKey next=${next !is Found.Failed} previous=${previous !is Found.Failed} strip=${strip !is Found.Failed}: asked again later")
            vm.loadFailed()
        }
    }.also { j -> neighbourJob[0] = j }
    LaunchedEffect(epKey) { if (it.isEpisode) askNeighbours() }
    var countdown by remember(epKey) { mutableStateOf<Int?>(null) }
    var dismissedNext by remember(epKey) { mutableStateOf(false) }
    /** What the end of the title (or credits in its middle) offers now. */
    val offer by remember(epKey) {
        derivedStateOf { endOffer(pos.longValue, duration(), it.markers, it.isEpisode, nextEpisode != null) }
    }
    val showNext by remember(epKey) { derivedStateOf { offer is EndOffer.NextEpisode && !dismissedNext } }
    /** Where the next episode is offered, if there is one: the last moment to find out in time. */
    val nearEnd by remember(epKey) { derivedStateOf { endOffer(pos.longValue, duration(), it.markers, it.isEpisode, hasNext = true) is EndOffer.NextEpisode } }
    LaunchedEffect(epKey, nearEnd) { if (nearEnd && next is Found.Failed) askNeighbours() }
    /** Episodes in a row that started by themselves; any key in the player starts the count again. */
    var autoSwitches by remember { mutableIntStateOf(0) }
    val counting by remember(epKey) {
        derivedStateOf { showNext && (offer as? EndOffer.NextEpisode)?.counts == true && !asksStillWatching(autoSwitches) }
    }
    /** The episode ended and nobody seems to be watching: its last frame stays, with the question, until OK or Back. */
    var stillWatching by remember(epKey) { mutableStateOf(false) }

    // Standby / another app on top: pause (reports "paused" to Plex) instead of playing on unseen.
    // Also stop(): frees the 4K decoder (other apps may need it) and the large video buffer.
    // Coming back re-prepares at the same position, paused.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        player.pause()
        // A direct stream on its way (its decision) starts on the way back instead, where it was going.
        val streamPending = streamJob?.isActive == true
        streamJob?.cancel()
        resumeAfterLoad = false // coming back starts paused, as it always did
        reportMove() // a seek while paused, or one still loading: standby may be the last the server hears
        if ((player.playbackState != Player.STATE_IDLE || streamPending) && !exiting) { player.stop(); stoppedInBackground = true }
        // Nothing reads the direct stream meanwhile: its session ends now, a new one starts on the way back.
        if (streaming && !exiting) {
            Log.i(TAG, "direct stream stop session=$session key=$epKey: in the background")
            vm.stopTranscode(session, sessionOn)
        }
        vm.restorePlexStreams()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stoppedInBackground) {
            stoppedInBackground = false
            netRetries = 0 // the network may take a moment after a wake
            when {
                // The direct stream (or one that was on its way: streamTarget) cannot resume: a new session from there.
                streaming || streamTarget != null -> startDirectStream(convertedStream(), position())
                else -> {
                    // A server transcode session may have been reaped meanwhile: start a fresh one here.
                    if (transcoding) player.setMediaItem(mediaItemFor(direct = false, startMs = position()), 0L)
                    player.prepare()
                }
            }
        }
    }
    // A paused direct stream is read by nothing: its session is pinged, or the server ends it after a few minutes (and
    // the stream would then just end, as if the film had).
    LaunchedEffect(streaming, isPlaying, session, stoppedInBackground) {
        if (!streaming || isPlaying || stoppedInBackground) return@LaunchedEffect
        while (true) {
            delay(60_000)
            val on = sessionOn ?: server
            val ping = runCatching { vm.clientFor(on).pingDirectStream(on, session) }
            ensureActive()
            Log.i(TAG, "direct stream ping ${ping.exceptionOrNull()?.let { e -> "failed (${safeError(e)})" } ?: "ok"} session=$session key=$epKey")
        }
    }

    // ---------- UI state ----------
    var controls by remember { mutableStateOf(true) }
    var scrubTarget by remember { mutableStateOf<Long?>(null) }
    var lastInput by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var panel by remember { mutableStateOf(false) }
    var panelInput by remember { mutableLongStateOf(0L) }
    /** The episode strip is open under the progress bar (see the key handler). */
    var stripOpen by remember { mutableStateOf(false) }
    /** Up or Back hid the controls of a paused picture: it stays clean until the next key. */
    var pausedHidden by remember { mutableStateOf(false) }
    // Booleans derived from the fast-changing state above: a scrub step or a key press must not
    // recompose the whole screen, only the parts that show it.
    val scrubbing by remember { derivedStateOf { scrubTarget != null } }
    val controlsVisible by remember {
        derivedStateOf { !exiting && !switching && !cover.waiting && (controls || (!isPlaying && !pausedHidden) || scrubbing) }
    }
    // Back: the movie dissolves to black (a black veil drawn over the paused picture; the video
    // itself never moves - moving the hardware video layer costs 100-200 ms a frame on this TV).
    // On black, the video is parked out of sight and Home's first frames render; then the black
    // lifts and Home settles in with a slight zoom, the title first in Up Next. The decoder only
    // stops after that (on dispose), because the TV's HDR switch slows every frame for ~400 ms.
    // HOME takes the same way out, ending on Home itself instead of one screen back.
    val dip = remember { androidx.compose.animation.core.Animatable(0f) }
    val reveal = remember { androidx.compose.animation.core.Animatable(0f) }
    var videoParked by remember { mutableStateOf(false) }
    var homeAfterExit by remember { mutableStateOf(false) }
    fun exit(home: Boolean = false) {
        if (home) homeAfterExit = true
        if (exiting) return
        exiting = true
        player.pause()
        controls = false
        panel = false
        stripOpen = false
        scrubTarget = null
        val toHome = homeAfterExit || (vm.stack.size >= 2 && vm.stack[vm.stack.lastIndex - 1] == Screen.Home)
        if (toHome) {
            // A finished title is about to leave Up Next: brought to the front, it would vanish from there a second later.
            if (finished(position(), duration(), it.markers)) vm.finishedInUpNext(it) else vm.promoteInUpNext(it, position())
            if (homeAfterExit) { vm.menuFor = null; vm.tab = 0 } // what Home shows underneath is the Home tab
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
            if (homeAfterExit) vm.goHomeFresh() else vm.back()
        } finally {
            // Also when Home/standby interrupts: never leave Home stuck "underneath".
            vm.playerExiting = false
            vm.homeZoom = 1f
        } }
    }

    /** Next episode on this same player: report the one that ended, load the next, start it. */
    fun switchTo(next: PlexItem) {
        if (switching || exiting) return
        switching = true
        startPaused[0] = false
        failedSwitch = null
        stillWatching = false
        clearFailure()
        error = null // also of a load that failed before (failedSwitch): not the next episode's
        controls = false
        panel = false
        stripOpen = false
        scrubTarget = null
        val at = position(); val d = duration()
        player.pause()
        if (stoppedKey != it.ratingKey) { // not again for another try
            stoppedKey = it.ratingKey
            vm.reportStopped(it, at, d)
        }
        timing.reset("switch")
        // Cut to Black cuts at once; the artwork fades in below. Either lifts with the new episode's sound.
        awaitingSound = true
        frameSeen = false
        if (dissolve) {
            // The next episode gets the same artwork-then-dissolve as the first title: the art fades
            // in over the paused last frame, and dissolves away at the new episode's first frame.
            cover.item = next
            cover.armed = true
            cover.gone = false
            cover.waiting = true
            scope.launch { cover.alpha.animateTo(1f, tween(350, easing = Glide)) }
        }
        scope.launch {
            val prefetched = vm.hasPrefetched(next.ratingKey)
            val answer = runCatching { vm.playable(next.ratingKey) }
            ensureActive()
            val n = answer.getOrNull()
            timing.onMeta(prefetched)
            if (exiting) return@launch // Back/HOME came first: the player is on its way out
            switching = false
            if (n == null) {
                Log.w(TAG, "title not loaded key=${next.ratingKey}: ${answer.exceptionOrNull()?.let(::safeError) ?: "no such item"}")
                failedSwitch = next
                error = loadFailureText(answer.exceptionOrNull())
                offline[0] = answer.exceptionOrNull()?.let { e -> requestFailure(e) == RequestFailure.NO_ANSWER } == true
                if (offline[0]) vm.loadFailed()
                return@launch
            }
            loaded = n // per-episode state and effects restart from here
            controls = true
            lastInput = System.currentTimeMillis()
        }
    }

    /** The next episode by itself: the countdown ran out, or the file did. */
    fun autoSwitch(next: PlexItem) {
        if (switching || exiting) return
        autoSwitches++
        Log.i(TAG, "next episode by itself key=${next.ratingKey} inARow=$autoSwitches")
        switchTo(next)
    }

    // First frame under the artwork and the sound playing: dissolve it away once frames are steady.
    fun startDissolveIfArmed() {
        if (!cover.armed || exiting) return
        cover.armed = false
        scope.launch {
            // The TV's HDR mode switch stalls frames right after the first one (see exit()): wait for steady
            // ones, but never longer than the stall lasts (~400 ms). Already steady: two frames, no more.
            val start = androidx.compose.runtime.withFrameNanos { t -> t }
            var prev = start
            var steady = 0
            while (!exiting) {
                val t = androidx.compose.runtime.withFrameNanos { f -> f }
                steady = if (t - prev < 22_000_000L) steady + 1 else 0
                prev = t
                if (steady >= 2 || t - start > 500_000_000L) break
            }
            if (exiting) return@launch
            cover.waiting = false
            controls = true // the controls show for their usual moment as the picture arrives
            lastInput = System.currentTimeMillis()
            cover.alpha.animateTo(0f, tween(450, easing = Glide))
            cover.gone = true
        }
    }
    if (dissolve) LaunchedEffect(player) {
        snapshotFlow { frameSeen && !awaitingSound }.collect { ready -> if (ready) startDissolveIfArmed() }
    }
    if (dissolve) DisposableEffect(player) {
        val l = object : Player.Listener {
            // Safety net: a tunneled decoder may never report a rendered frame. Once playback has really
            // run for a moment (as long as the sound may take, see awaitingSound), dissolve anyway.
            override fun onIsPlayingChanged(playing: Boolean) {
                if (playing && cover.armed) scope.launch { delay(3000); if (player.isPlaying) startDissolveIfArmed() }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    // Home pressed during playback: leave like Back does.
    LaunchedEffect(vm.playerHomeRequests) { if (vm.playerHomeRequests != homeRequestsSeen) exit(home = true) }

    /**
     * The file is over (endStep decides). [byKey]: Play was pressed at the end, or the lookup it waited for was asked by one. A
     * next episode that could not be looked up is asked for once more; then the screen says so, it never just leaves.
     */
    fun atEnd(byKey: Boolean, lookedUp: Boolean = false) {
        val n = nextEpisode
        when (endStep(wantsPlay(player.playWhenReady, resumeAfterLoad), next, if (byKey) 0 else autoSwitches)) {
            EndStep.STAY -> Log.i(TAG, "end reached while paused key=$epKey: stays")
            EndStep.LEAVE -> exit()
            EndStep.LOOK_UP -> if (lookedUp) {
                Log.w(TAG, "next episode unknown at the end key=$epKey")
                endUnknown = true
                fail(NEXT_UNKNOWN_TEXT, unanswered = true)
            } else {
                retrying = true // the spinner: the picture stands still meanwhile
                scope.launch {
                    try { askNeighbours().join() } finally { retrying = false }
                    if (exiting || switching || loaded?.ratingKey != epKey || player.playbackState != Player.STATE_ENDED) return@launch
                    atEnd(byKey, lookedUp = true)
                }
            }
            EndStep.ASK -> {
                Log.i(TAG, "still watching? key=$epKey after $autoSwitches episodes by themselves")
                player.pause()
                stillWatching = true
            }
            EndStep.NEXT -> n?.let { x -> if (byKey) switchTo(x) else autoSwitch(x) }
        }
    }

    // End of the title: the next episode, or out the way Back goes; nothing from a paused player (see endStep).
    DisposableEffect(player, epKey) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    // The old session of a seek is being stopped on purpose: its end is not the title's.
                    if (streamTarget != null) return
                    // A direct stream ending a minute or more before the title does was cut off (its session ended): a new
                    // one from there, if it played on for a while since the last such restart (so a short file still ends).
                    if (streaming && duration() - position() > 60_000 && position() > earlyEndAt + 30_000) {
                        earlyEndAt = position()
                        Log.w(TAG, "direct stream ended early at=${position()}ms duration=${duration()}ms key=$epKey: new session")
                        startDirectStream(convertedStream(), position())
                        return
                    }
                    atEnd(byKey = false)
                }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(epKey, showNext) { if (showNext) nextEpisode?.let { n -> vm.prefetchPlayable(n); vm.prefetchPlexTwin(n) } }

    // Controls up: warm both neighbours' metadata, so picking one starts as fast as the credits' Next does.
    LaunchedEffect(controlsVisible, previousEpisode, nextEpisode) {
        if (!controlsVisible) return@LaunchedEffect
        previousEpisode?.let { p -> vm.prefetchPlayable(p) }
        nextEpisode?.let { n -> vm.prefetchPlayable(n) }
    }

    var trackChoices by remember { mutableStateOf<Pair<List<TrackChoice>, List<TrackChoice>>>(emptyList<TrackChoice>() to emptyList()) }
    val rootFocus = remember { FocusRequester() }
    val rootHasFocus = remember { booleanArrayOf(false) }
    // The root itself holds focus (not just a descendant such as a panel row).
    val rootFocused = remember { booleanArrayOf(false) }
    val panelFocus = remember { FocusRequester() }
    // The episode strip (stripOpen) under the progress bar (Down from the controls). While it is open the key handler owns the D-pad
    // (←/→ walk the cards, Up/Back close it), so nothing scrubs and focus never leaves for Home underneath.
    val stripFocus = remember { FocusRequester() }
    // A card holds focus (the row is a focus group, so a card node going away reports false through onFocusChanged).
    val stripFocused = remember { booleanArrayOf(false) }
    // 0 = closed, 1 = open: the strip rises and the progress bar moves up by the same amount, read in the draw phase only.
    val stripP = remember { Animatable(0f) }
    var stripComposed by remember { mutableStateOf(false) }
    LaunchedEffect(stripOpen) {
        if (stripOpen) { stripComposed = true; stripP.animateTo(1f, EdgeGlideSpring) }
        else { stripP.animateTo(0f, EdgeGlideSpring); stripComposed = false }
    }

    // The countdown to the next episode: runs only while the film plays on screen with the pill in sight, holds its number otherwise.
    LaunchedEffect(epKey, counting) {
        countdown = null
        if (!counting) return@LaunchedEffect
        var left = COUNTDOWN_MS
        while (left > 0) {
            countdown = countdownNumber(left)
            delay(COUNTDOWN_TICK_MS)
            left = countdownLeft(left, COUNTDOWN_TICK_MS, runs = player.isPlaying && onScreen() && !scrubbing && !panel && !stripOpen)
        }
        nextEpisode?.let(::autoSwitch)
    }

    // Restarts on any input, and when the track panel or the strip closes, so the bar never sticks.
    // (A flow, not a keyed effect: reading lastInput in composition would recompose per key press.)
    LaunchedEffect(Unit) {
        snapshotFlow { listOf(lastInput, isPlaying, panel, panelInput, stripOpen) }.collectLatest {
            if (panel || stripOpen) return@collectLatest
            delay(4000)
            if (isPlaying) controls = false
        }
    }
    // The controls leave (switching, exit, hidden) with the strip open: close it with them.
    LaunchedEffect(controlsVisible) { if (!controlsVisible) stripOpen = false }
    // Open: focus on the entry card, once its row is composed. Closed: take focus back before the card's node is gone,
    // or no node holds it and every key is dead (the 1.5.2 panel trap); also after switchTo from a card.
    LaunchedEffect(stripOpen) {
        var tries = 0
        if (stripOpen) {
            while (stripOpen && !stripFocused[0] && tries++ < 20) {
                val _ = runCatching { stripFocus.requestFocus() }
                delay(50)
            }
        } else {
            while (!rootFocused[0] && !exiting && tries++ < 20) {
                val _ = runCatching { rootFocus.requestFocus() }
                delay(50)
            }
        }
    }
    // The track panel quietly closes after a few seconds without input.
    LaunchedEffect(Unit) {
        snapshotFlow { panel to panelInput }.collectLatest { (open, _) ->
            if (!open) return@collectLatest
            delay(6000)
            panel = false
        }
    }
    LaunchedEffect(Unit) { delay(50); val _ = runCatching { rootFocus.requestFocus() } }
    // Back from a screensaver, standby or another app: the window regains focus, but Compose's own pick may land
    // nowhere (Home underneath refuses entry), leaving every key dead. Ask for the panel or the root, once per
    // regain, and only when this screen has no focus. (The first state is the one at start: the effect above covers it.)
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(windowInfo) {
        snapshotFlow { windowInfo.isWindowFocused }.drop(1).collectLatest { focused ->
            if (!focused) return@collectLatest
            delay(150) // Compose's own pick first
            var tries = 0
            while (!rootHasFocus[0] && !exiting && windowInfo.isWindowFocused && tries++ < 5) {
                val onPanel = panel && runCatching { panelFocus.requestFocus() }.getOrDefault(false)
                if (!onPanel) { val _ = runCatching { rootFocus.requestFocus() } }
                delay(100)
            }
        }
    }

    // ---------- network / buffer readout ----------
    // Only sampled while it's on screen: nothing ticks in the background during the movie.
    var stats by remember { mutableStateOf("") }
    val statsShown by remember { derivedStateOf { vm.prefs.playbackStats && !exiting && (controls || !isPlaying || scrubbing) } }
    LaunchedEffect(player, epKey, statsShown) {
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

    // ---------- audio while converting ----------
    // A pick among the file's own streams (the panel's list while converting, or a track direct play cannot play) is saved
    // on the server first (a conversion takes the part's selected stream). Then: direct play where the player is, if the
    // TV plays that stream as it is; else the direct stream; else (it failed for this title) a new HLS session (the old one
    // may keep its decision), and the old session stopped.
    var audioPick by remember(epKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun pickConvertedAudio(s: PlexStream) {
        panel = false
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return
        if (transcoding && s.id == convertedAudioId()) return
        audioPick?.cancel()
        audioPick = scope.launch {
            val saved = runCatching { client.setStreams(server, part.id, s.id, null) }
            ensureActive()
            if (saved.isFailure) {
                Log.w(TAG, "audio pick not saved stream=${s.id} key=$epKey")
                vm.say(if (saved.exceptionOrNull()?.let(::requestFailure) == RequestFailure.NO_ANSWER) "Can't reach the server. The audio was not changed." else "The server refused this audio track.")
                return@launch
            }
            pendingSave[0] = null // an earlier pick the server had yet to hear of
            if (exiting || switching || loaded?.ratingKey != epKey) return@launch
            convertedAudio = s.id
            vm.prefs.saveTrackChoice(it.titleOwnerKey, s.languageCode?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) }, savedSubtitleChoice(player))
            vm.prefs.saveAudioPick(it.titleOwnerKey, AudioPick.of(s))
            // A stream whose multichannel PCM the TV refused goes to the direct stream first, with the downmix as the fallback.
            surroundMode = s.id in surroundIds && !engine.downmix
            surroundId = s.id.takeIf { surroundMode }
            when {
                s.id in playableAudio.orEmpty() -> backToDirectPlay(s)
                !streamFailed -> {
                    Log.i(TAG, "direct stream audio stream=${s.id} lang=${s.languageCode ?: "-"} key=$epKey")
                    startDirectStream(s, position())
                }
                transcoding && !streaming -> {
                    val old = session
                    session = UUID.randomUUID().toString()
                    player.setMediaItem(mediaItemFor(direct = false, startMs = position()), 0L)
                    player.prepare()
                    vm.stopTranscode(old)
                    Log.i(TAG, "transcode audio stream=${s.id} lang=${s.languageCode ?: "-"} key=$epKey")
                }
                else -> fallBackToTranscode()
            }
        }
    }

    /** A pick of an embedded subtitle stream while streaming: this session shows it at once if it carries it, else a new session does. */
    fun pickEmbeddedSubtitle(s: PlexStream) {
        panel = false
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return
        wantedSub = s.id
        refusedSubs.remove(s.id)
        val audioLang = convertedStream()?.languageCode?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) }
        vm.prefs.saveTrackChoice(it.titleOwnerKey, audioLang, subtitleLanguage(s.languageCode))
        vm.prefs.saveSubtitlePick(it.titleOwnerKey, SubtitlePick.of(s))
        if (streaming && carriedSub == s.id) {
            muxedPending[0] = true
            selectMuxedSubtitle(player.currentTracks)
            scope.launch { val _ = runCatching { client.setStreams(server, part.id, null, s.id) } }
        } else {
            Log.i(TAG, "direct stream subtitle stream=${s.id} lang=${s.languageCode ?: "-"} codec=${s.codec ?: "-"} key=$epKey")
            startDirectStream(convertedStream(), position(), saveSub = s.id)
        }
    }

    LaunchedEffect(panel, epKey) {
        if (panel) {
            val part = it.media.firstOrNull()?.parts?.firstOrNull()
            // Audio direct play cannot play is offered too: the server converts it (pickConvertedAudio). Not where it never converts.
            val convert = { f: Format -> part?.takeIf { client.converts }?.let { p -> plexStreamFor(p, 2, f) }?.let { s -> convertNote(s) to { pickConvertedAudio(s) } } }
            val choices = buildTrackChoices(player, convert, hideStreamText = streaming) { picked ->
                panel = false
                // currentTracks only reflects the new choice after ExoPlayer re-selects; wait for it.
                scope.launch {
                    // The listener is removed in finally, on this (main) scope: an invokeOnCancellation handler runs on
                    // the timeout's thread, and the player may only be touched on main (crashed 1.6.1 at the 3 s timeout).
                    var l: Player.Listener? = null
                    try {
                        kotlinx.coroutines.withTimeoutOrNull(3000) {
                            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                                l = object : Player.Listener {
                                    override fun onTracksChanged(tracks: Tracks) {
                                        if (cont.isActive) cont.resumeWith(Result.success(Unit))
                                    }
                                }.also { x -> player.addListener(x) }
                            }
                        }
                    } finally {
                        l?.let { x -> player.removeListener(x) }
                    }
                    rememberTracks(vm, it, player, scope, picked, converted = if (transcoding) convertedStream() else null, converting = transcoding)
                }
            }
            // While converting, the audio rows are the file's own streams (none listed: the player's, as before). The ones the
            // server converts say who converts them and to what (a pick of one that plays as it is goes back to direct play).
            val current = convertedAudioId()
            val playable = playableAudio.orEmpty()
            val converted = if (transcoding) {
                convertedStreams.mapIndexed { i, s ->
                    TrackChoice(plexAudioLabel(s, i, convertNote(s).takeIf { s.id !in playable }), s.id == current) { pickConvertedAudio(s) }
                }
            } else emptyList()
            // Any subtitle pick of the player's own (Off, a sidecar file) ends the wish for an embedded one. While streaming, the
            // file's embedded streams are listed as Plex lists them (a pick starts a session that carries it): the stream's own track is hidden.
            val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            val embeddedRows = if (streaming) embeddedSubs.map { s -> TrackChoice(plexSubtitleLabel(s), !textOff && wantedSub == s.id) { pickEmbeddedSubtitle(s) } } else emptyList()
            val textRows = choices.second.map { c -> c.copy(apply = { wantedSub = null; c.apply() }) } + embeddedRows
            trackChoices = (converted.ifEmpty { choices.first }) to textRows
            delay(50); val _ = runCatching { panelFocus.requestFocus() }
        }
        else {
            // The panel fades out with its focused row still in it: a single request can land on a node that is
            // about to go, leaving nothing focused and every key dead. Keep asking until the root really has it.
            var tries = 0
            while (!rootFocused[0] && !exiting && tries++ < 20) {
                val _ = runCatching { rootFocus.requestFocus() }
                delay(50)
            }
        }
    }

    /** The last OK that did something (uptimeMillis), the Play press at first: the second half of a quick double one does nothing (quickSecondOk). */
    val actedAt = remember { longArrayOf(android.os.SystemClock.uptimeMillis()) }
    fun acted() { actedAt[0] = android.os.SystemClock.uptimeMillis() }

    /** The stream again from [atMs], after a failure: a server's stream as a new session, direct play's own as it is. */
    fun restartAt(atMs: Long) {
        clearFailure()
        netRetries = 0
        if (streaming || streamTarget != null) { startDirectStream(convertedStream(), atMs); return }
        if (transcoding) player.setMediaItem(mediaItemFor(direct = false, startMs = atMs), 0L)
        else if (atMs != position()) player.seekTo(atMs)
        player.prepare()
    }

    /** The report of a seek while paused, once it has settled. */
    val moveJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }

    fun seekTo(targetMs: Long, mode: SeekMode = SeekMode.NEAREST) {
        val target = targetMs.coerceIn(0L, duration().coerceAtLeast(0L))
        stillWatching = false
        netRetries = 0 // somebody is there: a full set of tries again
        moveJob[0]?.cancel()
        if (!wantsPlay(player.playWhenReady, resumeAfterLoad)) moveJob[0] = scope.launch {
            delay(1500)
            if (loaded?.ratingKey == epKey && !wantsPlay(player.playWhenReady, resumeAfterLoad)) reportMove()
        }
        if (failed) {
            // The player stands still with an error: a seek is a try from there, playing or paused as before.
            restartAt(target)
        } else if (streaming || streamJob?.isActive == true) {
            // The direct stream cannot seek (one on its way would start where it was going): a new session from the target.
            startDirectStream(convertedStream(), target)
        } else if (transcoding) {
            // The transcode only covers from baseOffset on; restart it for a jump backwards past that point.
            if (target < baseOffset) {
                player.setMediaItem(mediaItemFor(direct = false, startMs = target), 0L); player.prepare()
            } else player.seekTo(target - baseOffset)
        } else {
            // To a keyframe near the target, not the exact frame: tunneled video plays from the keyframe before an exact
            // target while the sound waits for the picture to reach it, so the sound came 0.4-2 s after the picture (up to
            // 4.3 s after the seek, TV log 2026-12-13). From the keyframe both start together, ~1 s after the seek. Which
            // keyframes will do depends on what the seek is for (SeekMode): exact only where none is near enough for a skip.
            player.setSeekParameters(mode.params)
            player.seekTo(target)
            player.setSeekParameters(SeekParameters.EXACT)
            if (mode != SeekMode.NEAREST) Log.i(TAG, "seek ${mode.name.lowercase()} key=$epKey to=${target}ms")
        }
        pos.longValue = target
    }

    /** Play from a key. After a long pause it starts a little earlier: the sound system needs a moment (RESUME_REWIND_AFTER_MS). */
    fun resume() {
        val paused = if (pausedAt[0] > 0L) android.os.SystemClock.elapsedRealtime() - pausedAt[0] else 0L
        if (paused >= RESUME_REWIND_AFTER_MS && !player.playWhenReady && scrubTarget == null && position() > RESUME_REWIND_MS) {
            Log.i(TAG, "resume after pause=${paused / 1000}s: ${RESUME_REWIND_MS / 1000}s earlier key=$epKey")
            seekTo(position() - RESUME_REWIND_MS, SeekMode.BACK)
            // A new direct stream session is loading: playback goes on when it is on the player, not on the old stream meanwhile.
            if (streamTarget != null) { resumeAfterLoad = true; return }
        }
        player.play()
    }

    /** OK (or Play) on an error ([byKey]), or the server answering again: what failed, from where it stood. */
    fun tryAgain(byKey: Boolean) {
        if (byKey) triedItself[0] = false
        player.playWhenReady = true // before a new session, which takes the wish over (startDirectStream)
        if (endUnknown) { clearFailure(); atEnd(byKey) } else restartAt(position())
    }

    // The server answers again (ViewModel.serverBack): what it did not answer is asked for now, and a film the error stopped goes on.
    LaunchedEffect(player, epKey) {
        snapshotFlow { vm.serverBack }.drop(1).collect {
            if (loaded?.ratingKey != epKey || exiting) return@collect
            if (listOf(next, previous, strip).any { f -> f is Found.Failed }) askNeighbours()
            val switchFailed = failedSwitch
            val wants = if (switchFailed != null) !startPaused[0] else wantsPlay(player.playWhenReady, resumeAfterLoad)
            if ((!failed && switchFailed == null) || !triesByItself(offline[0], wants, onScreen(), triedItself[0])) return@collect
            Log.i(TAG, "server answers again key=$epKey: tried again")
            triedItself[0] = true
            if (switchFailed != null) switchTo(switchFailed) else tryAgain(byKey = false)
        }
    }

    /** The next or the previous episode, from a media key: looked up first when the server had not answered. */
    fun goTo(following: Boolean) {
        val known = if (following) next else previous
        if (known is Found.Known) { known.value?.let(::switchTo); return }
        scope.launch {
            askNeighbours().join()
            if (exiting || switching || loaded?.ratingKey != epKey || !onScreen()) return@launch
            val found = if (following) next else previous
            if (found is Found.Known) found.value?.let(::switchTo)
            else vm.say("Can't reach the server to find the ${if (following) "next" else "previous"} episode.")
        }
    }

    /** Play or pause, as asked for by a key: what is meant, whether or not the player is moving at this moment. */
    fun setPlay(on: Boolean) {
        when {
            !on -> { resumeAfterLoad = false; player.pause() }
            failed -> tryAgain(byKey = true)
            // The player holds the last frame for the session on its way: only the wish changes.
            streaming && streamTarget != null -> resumeAfterLoad = true
            // The end was reached while paused, or the question is up: Play goes on.
            player.playbackState == Player.STATE_ENDED -> { player.playWhenReady = true; atEnd(byKey = true) }
            else -> resume()
        }
    }

    fun togglePlay() = setPlay(failed || !wantsPlay(player.playWhenReady, resumeAfterLoad))

    /** When a seek key was last pressed or repeated (its event's own time), and whether one is down. */
    var scrubKeyAt by remember { mutableLongStateOf(0L) }
    val seekKeyDown = remember { booleanArrayOf(false) }
    fun scrub(e: KeyEvent, dir: Int) {
        val k = e.nativeKeyEvent
        seekKeyDown[0] = true
        scrubTarget = scrubTo(scrubTarget ?: position(), dir, k.repeatCount, k.eventTime - k.downTime, k.eventTime - scrubKeyAt, duration())
        scrubKeyAt = k.eventTime
        controls = true
    }
    fun commitScrub() {
        val t = scrubTarget ?: return
        seekTo(t)
        scrubTarget = null
        acted() // an OK meant for this scrub may come just after it was committed: it must not pause
    }

    // Commit once the remote goes quiet. (A flow, not a keyed effect: no recomposition per scrub step.) A held key's first
    // repeat comes about as late as the commit would: while a key is down it waits for it, but not for ever (a lost key up).
    LaunchedEffect(player, epKey) {
        snapshotFlow { scrubTarget to scrubKeyAt }.collectLatest { (t, _) ->
            if (t == null) return@collectLatest
            delay(400)
            var waited = 0
            while (seekKeyDown[0] && waited++ < 12) delay(50)
            commitScrub()
        }
    }

    /** The OK key on the picture: what its pill says, else play or pause. */
    fun pressOk() {
        val o = offer
        val n = nextEpisode
        when {
            scrubTarget != null -> commitScrub()
            quickSecondOk(android.os.SystemClock.uptimeMillis(), actedAt[0]) -> Unit
            (stillWatching || showNext) && n != null -> { acted(); switchTo(n) }
            inIntro && intro != null -> { acted(); introSkipped = true; seekTo(intro.endTimeOffset, SeekMode.SKIP) }
            o is EndOffer.SkipCredits -> { acted(); seekTo(o.toMs, SeekMode.SKIP) }
            else -> togglePlay()
        }
        controls = true
    }

    Box(
        Modifier
            .fillMaxSize()
            // Lifts to reveal Home; not drawn at all once gone (fill-rate is this TV's bottleneck).
            .drawBehind { val a = 1f - reveal.value; if (a > 0f) drawRect(Color.Black.copy(alpha = a)) }
            .focusRequester(rootFocus)
            .onFocusChanged { rootHasFocus[0] = it.hasFocus; rootFocused[0] = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { e ->
                val press = e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0
                if (e.type == KeyEventType.KeyDown) autoSwitches = 0 // somebody is there
                if (e.type == KeyEventType.KeyUp && e.key in SEEK_KEYS) seekKeyDown[0] = false
                // On its way out: every key is the player's, and none does anything (HOME never comes as a key).
                if (exiting) return@onPreviewKeyEvent e.key !in VOLUME_KEYS
                // A held Back is one Back: its repeats went on, through the controls and out of the film.
                if (e.key in BACK_KEYS && e.type == KeyEventType.KeyDown && !press) return@onPreviewKeyEvent true
                if (e.key in PLAY_KEYS && vm.justAfterPlayKey()) return@onPreviewKeyEvent true
                if (e.key !in BACK_KEYS) {
                    if (switching) {
                        // The next episode is loading: a media key only decides whether it will play or wait paused.
                        if (press) startPaused[0] = startPausedAfter(e.key, startPaused[0])
                        return@onPreviewKeyEvent e.key !in VOLUME_KEYS
                    }
                    failedSwitch?.let { n ->
                        // It did not load: OK asks again. The episode before is over and reported: nothing starts it again.
                        if (press && (e.key in OK_KEYS || e.key == Key.MediaPlay || e.key == Key.MediaPlayPause)) { acted(); triedItself[0] = false; switchTo(n) }
                        return@onPreviewKeyEvent e.key !in VOLUME_KEYS
                    }
                }
                if (panel) {
                    // The panel only owns Up/Down/OK (choosing a track). Everything else keeps
                    // controlling the movie, so you can scrub or pause with the panel open.
                    if (e.type == KeyEventType.KeyUp && (e.key == Key.Back || e.key == Key.Escape)) { panel = false; return@onPreviewKeyEvent true }
                    if (e.key == Key.Back || e.key == Key.Escape) return@onPreviewKeyEvent true
                    if (e.key == Key.DirectionUp || e.key == Key.DirectionDown || e.key == Key.DirectionCenter ||
                        e.key == Key.Enter || e.key == Key.NumPadEnter
                    ) {
                        if (e.type == KeyEventType.KeyDown) panelInput = System.currentTimeMillis()
                        if (press && e.key in OK_KEYS) acted() // the row's click closes the panel: a second OK then must not pause
                        return@onPreviewKeyEvent false
                    }
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                    panelInput = System.currentTimeMillis()
                    when (e.key) {
                        Key.DirectionLeft, Key.MediaRewind -> scrub(e, -1)
                        Key.DirectionRight, Key.MediaFastForward -> scrub(e, 1)
                        Key.MediaPlayPause -> if (press) { togglePlay(); controls = true }
                        Key.MediaPlay -> if (press) setPlay(true)
                        Key.MediaPause -> { setPlay(false); controls = true }
                        else -> return@onPreviewKeyEvent false
                    }
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent e.key == Key.Back // handled on KeyDown
                }
                lastInput = System.currentTimeMillis()
                if (failed && e.key in OK_KEYS) {
                    if (press && !quickSecondOk(android.os.SystemClock.uptimeMillis(), actedAt[0])) { acted(); tryAgain(byKey = true) }
                    return@onPreviewKeyEvent true
                }
                // What was on screen before this key; any key brings a paused picture's controls back, unless it hides them again below.
                val shown = controlsVisible
                pausedHidden = false
                if (stripOpen) {
                    // The strip is open: the D-pad belongs to it. Everything else (media keys) falls through.
                    when (e.key) {
                        // The cards' own focus walk (the row never lets focus out); consumed until a card has focus.
                        Key.DirectionLeft, Key.DirectionRight -> return@onPreviewKeyEvent !stripFocused[0]
                        Key.DirectionDown -> return@onPreviewKeyEvent true
                        Key.DirectionUp -> {
                            // The clean picture: strip and controls leave together (a scrub keeps the controls up).
                            if (e.nativeKeyEvent.repeatCount == 0) {
                                stripOpen = false
                                if (scrubTarget == null) { controls = false; if (!isPlaying) pausedHidden = true }
                            }
                            return@onPreviewKeyEvent true
                        }
                        Key.Back, Key.Escape -> { stripOpen = false; return@onPreviewKeyEvent true } // the controls stay
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { // the card's own click
                            if (press) acted()
                            return@onPreviewKeyEvent !stripFocused[0]
                        }
                    }
                }
                when (e.key) {
                    // A held key counts once: repeated it paused and played by turns, or ran through the episodes.
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (press) pressOk()
                    Key.MediaPlayPause -> if (press) { togglePlay(); controls = true }
                    Key.MediaPlay -> if (press) setPlay(true)
                    Key.MediaPause -> { setPlay(false); controls = true }
                    Key.DirectionLeft, Key.MediaRewind -> scrub(e, -1)
                    Key.DirectionRight, Key.MediaFastForward -> scrub(e, 1)
                    Key.MediaNext -> if (press) goTo(following = true)
                    Key.MediaPrevious -> if (press) goTo(following = false)
                    // Three layers: the panel above, the clean picture, the controls (and episodes) below.
                    // A held key moves one layer, not several.
                    Key.DirectionUp -> if (e.nativeKeyEvent.repeatCount == 0) {
                        when {
                            // Hidden: the panel (not while the picture is still coming or going).
                            !shown -> if (!exiting && !switching && !cover.waiting) panel = true
                            // Controls up (paused too) and no scrub pending: back to the clean picture.
                            scrubTarget == null -> { controls = false; if (!isPlaying) pausedHidden = true }
                            else -> panel = true
                        }
                    }
                    Key.DirectionDown -> if (e.nativeKeyEvent.repeatCount == 0) {
                        val entries = stripEntries
                        when {
                            !shown -> controls = true
                            // An episode whose strip is still loading: nothing yet (no hiding on the way to it).
                            it.isEpisode && entries == null -> if (strip is Found.Failed) askNeighbours()
                            it.isEpisode && entries != null && entries.size > 1 -> { stripOpen = true; controls = true }
                            // A movie (or an episode alone in its season): hides the controls when nothing needs them.
                            else -> controls = !(controls && isPlaying && scrubTarget == null)
                        }
                    }
                    Key.Back, Key.Escape -> {
                        when {
                            scrubTarget != null -> scrubTarget = null
                            stillWatching || failedSwitch != null || endUnknown -> exit()
                            showNext -> dismissedNext = true
                            // Controls up (paused too): Back hides them; Back on the clean picture leaves.
                            shown -> { controls = false; if (!isPlaying) pausedHidden = true }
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
                        setBottomPaddingFraction(SUBTITLES_NORMAL)
                    }
                    this.player = player
                    // After the player's own callback (set above): the surface is already the player's output when this runs.
                    (videoSurfaceView as? android.view.SurfaceView)?.holder?.let { h ->
                        if (h.surface.isValid) surfaceReady.complete(Unit)
                        h.addCallback(object : android.view.SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: android.view.SurfaceHolder) { timing.trace.onSurfaceCreated(); surfaceReady.complete(Unit) }
                            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
                        })
                    }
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
                v.keepScreenOn = isPlaying || buffering || retrying
                // A new direct stream session replaces the player's source: the last frame stays until the new first frame, not black.
                v.setKeepContentOnPlayerReset(streaming)
                v.subtitleView?.visibility = if (exiting) android.view.View.GONE else android.view.View.VISIBLE
                // Subtitles ride above the controls (and the strip), back to their normal place when those leave.
                // Only on a state change: this block re-runs when what it reads changes, never per frame.
                val lift = when {
                    stripOpen -> SUBTITLES_ABOVE_STRIP
                    controlsVisible -> SUBTITLES_ABOVE_CONTROLS
                    else -> SUBTITLES_NORMAL
                }
                v.subtitleView?.let { sv -> if (sv.tag != lift) { sv.tag = lift; sv.setBottomPaddingFraction(lift) } }
            },
        )
        // The artwork over the video until its first frame (gone once the video is parked for the exit).
        if (!cover.gone && !videoParked) coverLayer()
        // The veil the movie dissolves into (only needed until the video is parked). Cut to Black: also solid
        // until the sound plays (see awaitingSound), read here in the draw phase only.
        Box(Modifier.fillMaxSize().drawBehind {
            val a = when {
                videoParked -> 0f
                !dissolve && awaitingSound -> 1f
                else -> dip.value
            }
            if (a > 0f) drawRect(Color.Black.copy(alpha = a))
        })

        var showSpinner by remember { mutableStateOf(false) }
        // A direct stream session still loading (streamTarget) counts as buffering: the held last frame gets the spinner.
        val loadingStream = (streamTarget != null && !failed) || retrying
        LaunchedEffect(buffering, switching, loadingStream) { if (buffering || switching || loadingStream) { delay(500); showSpinner = true } else showSpinner = false }
        // While the artwork covers the video, its own spinner shows instead.
        FadeVisibility(showSpinner && cover.gone, modifier = Modifier.align(Alignment.Center)) {
            Spinner()
        }
        ErrorText(error, overArt = !cover.gone, Modifier.align(Alignment.Center))

        // Controls: title top-left, scrubber at the bottom. Faded by hand (ModulateAlpha) instead of
        // AnimatedVisibility: a full-screen fade would otherwise render into an offscreen buffer over
        // the video on every frame of the fade. Same spring AnimatedVisibility's fades use.
        val fade = remember { androidx.compose.animation.core.Animatable(if (controlsVisible) 1f else 0f) }
        var controlsComposed by remember { mutableStateOf(controlsVisible) }
        LaunchedEffect(controlsVisible) {
            val spec = androidx.compose.animation.core.spring<Float>(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow)
            if (controlsVisible) { controlsComposed = true; fade.animateTo(1f, spec) }
            else { fade.animateTo(0f, spec); controlsComposed = false }
        }
        if (controlsComposed) {
            ControlsOverlay(
                vm, it, transcoding,
                // What plays and who sends it: "Direct play", "Audio converted by Plex, E-AC3 7.1", "Converted by Plex".
                playModeBadge(playMode(), (sessionOn ?: server).kind, streamAudio?.sampleMimeType, streamAudio?.channelCount),
                { convertedBadges }, pos, { scrubTarget }, { duration() }, bif,
                status = {
                    buildString {
                        if (!wantsPlay(readyToPlay, resumeAfterLoad)) append("Paused  ·  ") // also while it loads
                        append("↑ Audio & Subtitles")
                        if (it.isEpisode && (stripEntries?.size ?: 0) > 1) append("  ·  ↓ Episodes")
                        if (vm.prefs.playbackStats) {
                            append("     ")
                            append(playSourceText((sessionOn ?: server).kind, playMode())) // the server sending the stream, and how
                            append("  ·  ")
                            append(stats)
                        }
                    }
                },
                fade = { fade.value },
                stripProgress = { stripP.value },
                strip = {
                    val entries = stripEntries
                    if (stripComposed && entries != null && entries.size > 1) EpisodeStrip(
                        vm, entries, epKey, stripFocus,
                        onRowFocus = { focused -> stripFocused[0] = focused },
                        // The playing episode: nothing to switch to, the strip just closes.
                        onPick = { n -> if (n.ratingKey == epKey) stripOpen = false else switchTo(n) },
                    )
                },
            )
        }

        // Skip Intro / Skip Credits / Next Episode: OK activates whichever is showing (pressOk).
        val pill = when {
            scrubbing || switching || stripOpen || exiting || error != null -> null
            stillWatching -> "Still watching?  OK continues"
            showNext -> "Next Episode" + (countdown?.let { s -> "  ·  $s" } ?: "")
            inIntro -> "Skip Intro"
            offer is EndOffer.SkipCredits -> "Skip Credits"
            else -> null
        }
        FadeVisibility(pill != null, modifier = Modifier.align(Alignment.BottomEnd)) {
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
        FadeVisibility(
            panel,
            modifier = Modifier.align(Alignment.TopEnd),
            enter = androidx.compose.animation.slideInVertically(tween(260, easing = Glide)) { -it / 12 },
            fadeIn = tween(180),
            fadeOut = tween(140),
        ) {
            LazyColumn(
                Modifier
                    .padding(top = 36.dp, end = Tok.Edge)
                    .width(280.dp)
                    .heightIn(max = 430.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE6232325))
                    .focusProperties { onExit = { cancelFocusChange() } }
                    .focusGroup(),
                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item { TrackHeader("Audio") }
                // Focus opens on the audio track that is playing, so an OK straight after Up changes nothing
                // (on the first row it switched a show to its Russian dub).
                val entry = trackChoices.first.indexOfFirst { c -> c.selected }.coerceAtLeast(0)
                items(trackChoices.first.size) { i ->
                    TrackRow(trackChoices.first[i], if (i == entry) Modifier.focusRequester(panelFocus) else Modifier)
                }
                item { TrackHeader("Subtitles", top = 10.dp) }
                items(trackChoices.second.size) { i -> TrackRow(trackChoices.second[i], Modifier) }
            }
        }
    }
}

/** What went wrong and what OK does, on the panel's plate (it may stand over a bright picture); below the title's logo while the artwork covers the picture ([overArt]). */
@Composable
private fun ErrorText(text: String?, overArt: Boolean, modifier: Modifier = Modifier) {
    val shown = remember { arrayOf("") } // still there while the plate fades away
    if (text != null) shown[0] = text
    FadeVisibility(text != null, modifier.padding(top = if (overArt) 260.dp else 0.dp)) {
        Text(
            shown[0], color = Tok.Text, fontSize = 18.sp,
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xE6232325)).padding(horizontal = 24.dp, vertical = 14.dp),
        )
    }
}

/** The artwork cover: the title's backdrop and scrim (as Backdrop draws them), its logo or name, and a calm spinner. */
@Composable
private fun PlayCover(vm: ShelfViewModel, cover: CoverState) {
    val item = cover.item
    val art = rememberArtCover(vm.image(item?.backdrop, 1920, 1080), vm.image(item?.backdrop, 64, 36))
    Box(Modifier.fillMaxSize()) {
        // Draw phase only, no layer: nothing is drawn once the alpha reaches 0.
        Box(Modifier.fillMaxSize().drawBehind { val a = cover.alpha.value; if (a > 0f) art?.let { c -> drawArtCover(c, a) } })
        if (item != null) {
            Column(
                // Leaves a little faster than the artwork, so the film is not left with a title floating over it.
                Modifier.align(Alignment.Center).graphicsLayer { val a = cover.alpha.value; fadeWithoutBuffer(a * a) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TitleArt(item.headline, vm.logo(item), 44.sp, logoHeight = 110.dp, maxWidth = 520.dp)
                if (item.isEpisode) {
                    Spacer(Modifier.height(10.dp))
                    Text(listOfNotNull(item.episodeLabel, item.title).joinToString("   "), color = Tok.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(36.dp))
                // Reserved height: the title above never moves when the spinner fades in.
                Box(Modifier.height(34.dp)) { FadeVisibility(cover.spinner && cover.waiting && cover.item != null) { Spinner() } }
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
            // Two lines: a converted track's row ends with who converts it and to what ("… · 7.1 · Jellyfin, E-AC3 5.1"), which one line cut off.
            Text(c.label, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Small, quiet loading ring (Apple-style) instead of a "Loading…" label. */
@Composable
internal fun Spinner() {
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

/** A language code as the panel names it ("lt": "Lithuanian"); null when undetermined. */
internal fun languageName(code: String?): String? =
    code?.takeIf { it != "und" && it != C.LANGUAGE_UNDETERMINED }
        ?.let { l -> Locale.forLanguageTag(l).displayLanguage.takeIf { it.isNotBlank() } ?: l }

/**
 * A track's name in the panel: its language, with the file's own title in brackets when that says more ("English (Full)").
 * A title alone hid the language: two subtitle tracks both called "Full" could not be told apart.
 */
internal fun trackName(language: String?, title: String?): String? {
    val lang = languageName(language)
    val t = title?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        t == null -> lang
        lang == null || t.contains(lang, ignoreCase = true) -> t
        else -> "$lang ($t)"
    }
}

internal fun audioCodecName(mime: String?): String? = when (mime) {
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

/** A panel row's text, for the player's own tracks and Plex's list alike: name · codec · channels, and a [note] ("converted"). */
internal fun trackLabel(name: String, codec: String?, channels: Int, note: String? = null): String =
    listOfNotNull(name, codec, channelsName(channels), note).joinToString("  ·  ")

/** Channels as the panel and the badges say them: "Mono", "Stereo", "5.1", "7.1"; null for any other count. */
internal fun channelsName(channels: Int): String? = when (channels) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null }

/** The player's MIME type for a Plex audio stream's codec (E-AC3 with "Atmos" in its titles as Atmos); null if unknown. */
internal fun plexAudioMime(s: PlexStream): String? {
    val atmos = listOfNotNull(s.displayTitle, s.extendedDisplayTitle, s.title).any { t -> t.contains("Atmos", ignoreCase = true) }
    return when (s.codec?.lowercase()) {
        "aac" -> MimeTypes.AUDIO_AAC
        "ac3" -> MimeTypes.AUDIO_AC3
        "eac3" -> if (atmos) MimeTypes.AUDIO_E_AC3_JOC else MimeTypes.AUDIO_E_AC3
        "truehd" -> MimeTypes.AUDIO_TRUEHD
        "dca", "dts" -> MimeTypes.AUDIO_DTS
        "opus" -> MimeTypes.AUDIO_OPUS
        "flac" -> MimeTypes.AUDIO_FLAC
        "mp3" -> MimeTypes.AUDIO_MPEG
        else -> null
    }
}

/** A Plex audio stream labelled as the player's own tracks are (see buildTrackChoices); [i] is its place among them. */
internal fun plexAudioLabel(s: PlexStream, i: Int, note: String? = null): String {
    val lang = s.languageCode?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) }
    return trackLabel(trackName(lang, s.title) ?: "Track ${i + 1}", audioCodecName(plexAudioMime(s)), s.channels ?: Format.NO_VALUE, note)
}

/**
 * The stream of [part] (of Plex [type]: 2 audio, 3 subtitles) that the player's track [f] is: the same title, else the
 * same language with the same codec and channels, then the same channels, then the same language alone. A subtitle track is
 * [subtitleStreamsFor]'s, which knows more with all the player's text tracks at hand.
 */
internal fun plexStreamFor(part: PlexPart, type: Int, f: Format): PlexStream? {
    if (type == 3) return subtitleStreamsFor(part, listOf(f)).single()
    fun norm(l: String?) = l?.let { androidx.media3.common.util.Util.normalizeLanguageCode(it) }
    // Atmos is E-AC3 and DTS-HD is DTS here: Plex and the player may name either.
    fun family(mime: String?) = when (mime) {
        MimeTypes.AUDIO_E_AC3_JOC -> MimeTypes.AUDIO_E_AC3
        MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> MimeTypes.AUDIO_DTS
        else -> mime
    }
    val candidates = part.streams.filter { s -> s.streamType == type }
    val sameLanguage = candidates.filter { s -> norm(s.languageCode) == norm(f.language) }
    return candidates.firstOrNull { s -> f.label != null && s.displayTitle == f.label }
        ?: sameLanguage.firstOrNull { s -> s.channels == f.channelCount && family(plexAudioMime(s)) == family(f.sampleMimeType) }
        ?: sameLanguage.firstOrNull { s -> s.channels == f.channelCount }
        ?: sameLanguage.firstOrNull()
}

/** While converting: badges of the video really playing (its size, Dolby Vision or HDR if the conversion kept it), not of the file. */
internal fun playingVideoBadges(f: Format): List<String> = listOfNotNull(
    when {
        f.width >= 3840 || f.height >= 2160 -> "4K"
        f.width >= 1280 || f.height >= 720 -> "HD"
        f.width > 0 && f.height > 0 -> "SD"
        else -> null
    },
    when {
        f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
        f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
        f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
        else -> null
    },
)

/**
 * The panel's rows from the player's own tracks. An audio track the TV cannot play is listed too, marked converted, when
 * [convert] has a pick for it (the server converts it); any other unsupported track is left out.
 */
private fun buildTrackChoices(
    player: ExoPlayer,
    /** The note and the pick of an audio track the server converts. */
    convert: (Format) -> Pair<String, () -> Unit>?,
    /** While streaming: a text track of the stream itself is left out (the caller lists the file's own subtitle streams instead). */
    hideStreamText: Boolean,
    /** A row was chosen: of this track type. */
    close: (Int) -> Unit,
): Pair<List<TrackChoice>, List<TrackChoice>> {
    fun label(g: Tracks.Group, i: Int, note: String? = null): String {
        val f = g.getTrackFormat(i)
        val name = trackName(f.language, f.label) ?: if (g.type == C.TRACK_TYPE_AUDIO) "Track ${i + 1}" else "Subtitles"
        return trackLabel(name, audioCodecName(f.sampleMimeType)?.takeIf { g.type == C.TRACK_TYPE_AUDIO }, f.channelCount, note)
    }
    fun select(g: Tracks.Group, i: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(g.type, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
            .build()
        close(g.type)
    }
    val audio = mutableListOf<TrackChoice>()
    val text = mutableListOf<TrackChoice>()
    val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    text += TrackChoice("Off", textOff) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        close(C.TRACK_TYPE_TEXT)
    }
    for (g in player.currentTracks.groups) {
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) {
                if (g.type == C.TRACK_TYPE_AUDIO) convert(g.getTrackFormat(i))?.let { (note, pick) -> audio += TrackChoice(label(g, i, note), false, pick) }
                continue
            }
            when (g.type) {
                C.TRACK_TYPE_AUDIO -> audio += TrackChoice(label(g, i), g.isTrackSelected(i)) { select(g, i) }
                C.TRACK_TYPE_TEXT -> if (!hideStreamText || isSidecarFormat(g.getTrackFormat(i))) text += TrackChoice(label(g, i), g.isTrackSelected(i) && !textOff) { select(g, i) }
            }
        }
    }
    return audio to text
}

internal fun clock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

/** Title top-left, scrubber at the bottom. Reads of the fast-changing state happen in here, not in the screen. */
@Composable
private fun ControlsOverlay(
    vm: ShelfViewModel,
    item: PlexItem,
    /** The server converts (the direct stream or the transcode): the badges are of what plays, not of the file. */
    converting: Boolean,
    /** What plays and who sends it (playModeBadge). */
    playBadge: String,
    convertedBadges: () -> List<String>,
    pos: LongState,
    scrubTarget: () -> Long?,
    duration: () -> Long,
    bif: ScrubThumbs?,
    status: () -> String,
    fade: () -> Float,
    stripProgress: () -> Float,
    strip: @Composable () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            // ModulateAlpha: no offscreen buffer for the full-screen fade (fill-rate is this TV's bottleneck).
            alpha = fade()
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
    ) {
        Box(
            Modifier.fillMaxWidth().height(200.dp).align(Alignment.TopStart)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
        )
        Box(
            Modifier.fillMaxWidth().height(220.dp).align(Alignment.BottomStart)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
        )
        Column(Modifier.padding(start = Tok.Edge, top = 40.dp)) {
            TitleArt(item.headline, vm.logo(item), 32.sp, logoHeight = 64.dp, maxWidth = 360.dp)
            if (item.isEpisode) {
                Spacer(Modifier.height(6.dp))
                Text(listOfNotNull(item.episodeLabel, item.title).joinToString("   "), color = Tok.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(10.dp))
            // Converting: what really plays (the file's 4K, HDR or Atmos may not survive the conversion), else the file's own.
            QualityBadges((if (converting) convertedBadges() else item.qualityBadges()) + playBadge)
        }
        // The strip's own scrim, only as it rises (draw phase: no recomposition per frame of the slide).
        Box(
            Modifier.fillMaxWidth().height(STRIP_HEIGHT + 120.dp).align(Alignment.BottomStart)
                .drawBehind {
                    val p = stripProgress()
                    if (p > 0f) drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f * p))))
                }
        )
        // The progress bar makes room: it moves up by the strip's height while the strip rises into the space it leaves.
        Scrubber(
            pos, scrubTarget, duration, bif, status,
            Modifier.align(Alignment.BottomStart).graphicsLayer { translationY = -stripProgress() * (STRIP_HEIGHT - 24.dp).toPx() },
        )
        Box(
            Modifier.align(Alignment.BottomStart).padding(bottom = 12.dp)
                .graphicsLayer {
                    val p = stripProgress()
                    translationY = (1f - p) * 48.dp.toPx()
                    fadeWithoutBuffer(p)
                }
        ) { strip() }
    }
}

@Composable
private fun Scrubber(
    pos: LongState,
    scrubTarget: () -> Long?,
    duration: () -> Long,
    bif: ScrubThumbs?,
    status: () -> String,
    modifier: Modifier,
) {
    val target = scrubTarget()
    val d = duration().coerceAtLeast(1L)
    val shown = target ?: pos.longValue
    val fraction = (shown.toFloat() / d).coerceIn(0f, 1f)
    // Bar and thumbnail follow this, read in the layout/draw phase only: the steps (scrubTo) glide
    // (a spring keeps its velocity across the next key repeat, so it never lags a held key), and
    // normal playback just tracks the position.
    val frac = remember { Animatable(fraction) }
    val scrubbing = target != null
    LaunchedEffect(fraction, scrubbing) {
        if (scrubbing) frac.animateTo(fraction, spring(stiffness = 800f)) else frac.snapTo(fraction)
    }
    // "Ends at": worked out with the position ticks that recompose this anyway, and each minute (paused, the position stands
    // still and the end moves on); formatted only when it changed (steadyEnd).
    val ctx = LocalContext.current
    var minute by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(60_000L - System.currentTimeMillis() % 60_000L); minute++ } }
    val ends = remember { longArrayOf(0L) }
    ends[0] = remember(shown, d, minute) { steadyEnd(ends[0], System.currentTimeMillis() + d - shown) }
    val endsAt = remember(ends[0]) { android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(ends[0])) }
    Column(modifier.fillMaxWidth().padding(horizontal = Tok.Edge, vertical = 40.dp)) {
        if (target != null && bif != null) ScrubPreview(bif, target, frac)
        ScrubBar(frac, Modifier.height(6.dp))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(clock(shown), color = Tok.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            // Takes what the times leave (its longest text wraps, instead of pushing them out).
            Text(status(), color = Tok.Text3, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
            if (d > 1L) {
                Text("Ends at $endsAt", color = Tok.Text3, fontSize = 13.sp, maxLines = 1)
                Spacer(Modifier.width(12.dp))
            }
            Text("-" + clock(d - shown), color = Tok.Text2, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** Same look as the shared ProgressBar, but the fill is drawn from an animated value without recomposing. */
@Composable
private fun ScrubBar(frac: Animatable<Float, AnimationVector1D>, modifier: Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.3f))
            .drawBehind {
                drawRoundRect(
                    Color.White,
                    size = Size(size.width * frac.value.coerceIn(0.02f, 1f), size.height),
                    cornerRadius = CornerRadius(size.height / 2f),
                )
            }
    )
}

/** Decoded scrub thumbnails of one part: small LRU, decoded off the main thread (the source does it). */
private class ThumbCache(private val bif: ScrubThumbs) {
    private val cache = android.util.LruCache<Int, ImageBitmap>(24)

    suspend fun load(i: Int): ImageBitmap? {
        cache.get(i)?.let { return it }
        return bif.image(i)?.asImageBitmap()?.also { img -> cache.put(i, img) }
    }

    fun has(i: Int) = cache.get(i) != null
}

/** Thumbnail floating above the scrubber at the target position (only while scrubbing). */
@Composable
private fun ScrubPreview(bif: ScrubThumbs, target: Long, frac: Animatable<Float, AnimationVector1D>) {
    val thumbs = remember(bif) { ThumbCache(bif) }
    // Keeps showing the last decoded frame while the next one is on its way: never blank mid-scrub.
    var img by remember(thumbs) { mutableStateOf<ImageBitmap?>(null) }
    val lastIdx = remember(thumbs) { intArrayOf(-1) }
    val idx = bif.indexAt(target)
    LaunchedEffect(thumbs, idx) {
        thumbs.load(idx)?.let { img = it }
        // Warm what a held key reaches next: further along in the direction of travel, and one back.
        val dir = if (lastIdx[0] >= 0 && idx != lastIdx[0]) idx - lastIdx[0] else 1
        lastIdx[0] = idx
        for (n in intArrayOf(idx + dir, idx + 2 * dir, idx - dir)) {
            if (n in 0 until bif.size && !thumbs.has(n)) thumbs.load(n)
        }
    }
    val bitmap = img ?: return
    val w = 256.dp
    Box(Modifier.fillMaxWidth().height(170.dp)) {
        Column(
            Modifier
                .layout { measurable, constraints ->
                    val p = measurable.measure(constraints)
                    layout(constraints.maxWidth, p.height) {
                        val x = (constraints.maxWidth * frac.value - p.width / 2f).coerceIn(0f, (constraints.maxWidth - p.width).coerceAtLeast(0).toFloat())
                        p.place(x.roundToInt(), 0)
                    }
                }
                .width(w),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            androidx.compose.foundation.Image(
                bitmap, null,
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
 * Remember the chosen audio/subtitle languages for this show/movie (applies to its next episodes too; a track picked in the
 * panel, of type [picked], also as the stream) and save the stream picked in Plex so other devices follow. [converting]: the
 * audio on the player is the server's conversion of [converted], not one of the file's streams.
 */
private fun rememberTracks(vm: ShelfViewModel, item: PlexItem, player: ExoPlayer, scope: kotlinx.coroutines.CoroutineScope, picked: Int, converted: PlexStream?, converting: Boolean) {
    val params = player.trackSelectionParameters
    val subsOff = params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    var audio: androidx.media3.common.Format? = null
    for (g in player.currentTracks.groups) for (i in 0 until g.length) {
        if (g.type == C.TRACK_TYPE_AUDIO && g.isTrackSelected(i)) audio = g.getTrackFormat(i)
    }
    val audioLanguage = if (converted != null) converted.languageCode?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) } else audio?.language
    vm.prefs.saveTrackChoice(item.titleOwnerKey, audioLanguage, savedSubtitleChoice(player))

    val server = vm.server ?: return
    val part = item.media.firstOrNull()?.parts?.firstOrNull() ?: return
    val audioStream = audio?.let { f -> plexStreamFor(part, 2, f) }
    // Only a track chosen in the panel (an audio override) is a pick: a subtitle pick must not save what Media3 chose by itself.
    if (picked == C.TRACK_TYPE_AUDIO && !converting && audioStream != null && params.overrides.values.any { o -> o.type == C.TRACK_TYPE_AUDIO }) {
        vm.prefs.saveAudioPick(item.titleOwnerKey, AudioPick.of(audioStream))
    }
    val subtitle = if (subsOff) null else textTracks(player.currentTracks, part).firstOrNull { t -> t.selected }?.stream
    if (picked == C.TRACK_TYPE_TEXT && subtitle != null) vm.prefs.saveSubtitlePick(item.titleOwnerKey, SubtitlePick.of(subtitle))
    val save = streamsToSave(picked, converting, audioStream?.id, if (subsOff) 0L else subtitle?.id) ?: return
    scope.launch { val _ = runCatching { vm.clientFor(server).setStreams(server, part.id, save.audio, save.subtitle) } }
}

/**
 * The `debug.shelf.ds` test hook: direct stream parameters to replace, add or remove (`k=v&k=v`, an empty value removes
 * one: see PlexClient.directStreamParams), set with `adb shell "setprop debug.shelf.ds 'k=v&k=v'"`. Read through getprop,
 * off the main thread; empty when unset.
 */
private suspend fun directStreamHook(): String = withContext(Dispatchers.IO) { dev.shelf.tv.data.DebugProps.read("debug.shelf.ds") }

/** The subtitle half of a remembered track choice (see rememberTracks): "off", or the language of the subtitles showing. */
private fun savedSubtitleChoice(player: ExoPlayer): String? {
    if (player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return "off"
    for (g in player.currentTracks.groups) for (i in 0 until g.length) {
        if (g.type == C.TRACK_TYPE_TEXT && g.isTrackSelected(i)) return subtitleLanguage(g.getTrackFormat(i).language)
    }
    return null
}

/** The language a shown subtitle track is remembered by; "und" for one that names none (nothing stored would read as subtitles off). */
private fun subtitleLanguage(code: String?): String =
    code?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) } ?: C.LANGUAGE_UNDETERMINED

/** A text track on the player and the file's subtitle stream it is (null: none the server lists). */
private class TextTrack(val group: Tracks.Group, val index: Int, val stream: PlexStream?) {
    val selected: Boolean get() = group.isTrackSelected(index)
}

private fun textTracks(tracks: Tracks, part: PlexPart): List<TextTrack> {
    val all = tracks.groups.filter { g -> g.type == C.TRACK_TYPE_TEXT }.flatMap { g -> (0 until g.length).map { i -> g to i } }
    val streams = subtitleStreamsFor(part, all.map { (g, i) -> g.getTrackFormat(i) })
    return all.mapIndexed { n, (g, i) -> TextTrack(g, i, streams[n]) }
}

/** Ask the TV for a display mode whose refresh rate is a clean multiple of the video's. */
private fun matchDisplayToFrameRate(activity: android.app.Activity?, fps: Float) {
    activity ?: return
    if (fps <= 1f) return
    @Suppress("DEPRECATION") // Activity.getDisplay() needs API 30; minSdk is 26
    val display = activity.windowManager.defaultDisplay
    val cur = display.mode
    val sameSize = display.supportedModes.filter { m -> m.physicalWidth == cur.physicalWidth && m.physicalHeight == cur.physicalHeight }
    fun multiple(rate: Float): Int? {
        val r = rate / fps
        val n = kotlin.math.round(r).toInt()
        return if (n >= 1 && kotlin.math.abs(r - n) < 0.002f * n) n else null
    }
    val best = sameSize.mapNotNull { m -> multiple(m.refreshRate)?.let { n -> m to n } }.minByOrNull { (_, n) -> n }?.first ?: return
    // What the window already asks for (kept across episodes), else the mode the TV is in now.
    val asked = activity.window.attributes.preferredDisplayModeId
    if (best.modeId == (if (asked != 0) asked else cur.modeId)) return
    activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = best.modeId }
}

private fun restoreDisplayMode(activity: android.app.Activity?) {
    activity ?: return
    if (activity.window.attributes.preferredDisplayModeId != 0) {
        activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = 0 }
    }
}
