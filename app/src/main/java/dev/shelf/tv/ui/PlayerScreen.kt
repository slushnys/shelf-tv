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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.plex.qualityBadges
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import java.util.Locale
import java.util.UUID

private const val TAG = "ShelfPlayer"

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

    fun reset() {
        vdec = ""; vdecAt = -1; adec = ""; adecAt = -1; audioTrack = ""; trackAt = -1
        audioStart = -1; firstFrame = -1; video = "-"; audio = "-"
        gateAt = -1; gateBy = "-"
        logged = false; scheduled = false
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        vdec = "$decoderName+${initializationDurationMs}ms"; vdecAt = eventTime.realtimeMs
    }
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
                "picture=${at(gateAt)}:$gateBy video=$video audio=$audio",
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
    var logged = false
    /** Where the time goes (decoders, audio track): its own line, see [StartTrace]. */
    val trace = StartTrace()

    private fun now() = android.os.SystemClock.elapsedRealtime() - t0

    fun reset(kind: String) {
        t0 = android.os.SystemClock.elapsedRealtime(); this.kind = kind; gen++
        prefetched = false; preload = "off"; preloadReady = false; meta = -1; prepare = -1; ready = -1; firstFrame = -1; playing = -1; logged = false
        trace.reset()
    }
    fun onMeta(fromPrefetch: Boolean) { prefetched = fromPrefetch; meta = now() }
    fun onPrepare() { if (prepare < 0) prepare = now() }
    fun onReady() { if (prepare >= 0 && ready < 0) ready = now() }
    fun onFirstFrame() { if (prepare >= 0 && firstFrame < 0) firstFrame = now() }
    fun onPlaying() { if (prepare >= 0 && playing < 0) playing = now() }
    val complete get() = ready >= 0 && firstFrame >= 0 && playing >= 0

    /**
     * Logs once per start. A missing mark (no first frame reported by a tunneled decoder) shows as "-". [trueHd]: TrueHD
     * Passthrough is on and not refused (PlayEngine.passesTrueHd).
     */
    fun log(transcoding: Boolean, bitrateKbps: Int?, ratingKey: String, trueHd: Boolean) {
        if (logged || prepare < 0) return
        logged = true
        fun ms(v: Long) = if (v >= 0) v.toString() else "-"
        Log.i(
            TAG,
            "start kind=$kind key=$ratingKey meta=${ms(meta)} prepare=${ms(prepare)} ready=${ms(ready)} " +
                "firstFrame=${ms(firstFrame)} playing=${ms(playing)} mode=${if (transcoding) "transcode" else "direct"} " +
                "bitrate=${bitrateKbps ?: "-"}kbps prefetch=${if (prefetched) "hit" else "miss"} " +
                "preload=$preload${if (preload.startsWith("hit")) " preloadReady=${if (preloadReady) "yes" else "no"}" else ""}" +
                if (trueHd) " truehd=on" else "",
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
    /** Offset the HLS transcode was started at; Exo positions are relative to it. */
    var baseOffset by remember { mutableLongStateOf(0L) }
    /** Between the end of one episode and the start of the next. */
    var switching by remember { mutableStateOf(false) }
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
    fun position(): Long = baseOffset + player.currentPosition.coerceAtLeast(0)
    fun duration(): Long = loaded?.duration ?: (baseOffset + player.duration.coerceAtLeast(0))

    LaunchedEffect(Unit) {
        if (server == null) { error = "Not connected to Plex"; return@LaunchedEffect }
        val prefetched = vm.hasPrefetched(ratingKey)
        loaded = runCatching { vm.playable(ratingKey) }.getOrNull()
        timing.onMeta(prefetched)
        if (cover.item == null) cover.item = loaded
        if (loaded == null) error = "Couldn't load this title."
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
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (!cover.gone) coverLayer()
            Text(error ?: "", color = Tok.Text2, fontSize = 18.sp)
        }
        return
    }
    val epKey = it.ratingKey // everything per-episode below is keyed by it and resets with it

    // ---------- player ----------
    /** The server transcode session: a new one when an audio pick restarts the conversion (see pickConvertedAudio). */
    var session by remember(epKey) { mutableStateOf(UUID.randomUUID().toString()) }
    var transcoding by remember(epKey) { mutableStateOf(false) }
    // The server stops converting once the player has left (Back, HOME, the next episode); nothing waits for it.
    DisposableEffect(player, epKey) { onDispose { if (transcoding) vm.stopTranscode(session) } }

    fun mediaItemFor(direct: Boolean, startMs: Long): MediaItem {
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        return if (direct && part != null) {
            directMediaItem(vm.plex, server, part)
        } else {
            baseOffset = startMs / 1000 * 1000 // the transcoder starts on whole seconds
            MediaItem.Builder()
                .setUri(vm.plex.transcodeUrl(server, it, startMs, session))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setSubtitleConfigurations(subtitleConfigs(vm.plex, server, part))
                .build()
        }
    }

    LaunchedEffect(player, epKey) {
        val part = it.media.firstOrNull()?.parts?.firstOrNull()
        player.trackSelectionParameters = trackParamsFor(player.trackSelectionParameters, vm.prefs, it, engine.tunneling)
        // Switch the panel to the film's frame rate before the first frame (24p without judder).
        if (vm.prefs.matchFrameRate) {
            part?.streams?.firstOrNull { s -> s.streamType == 1 }?.frameRate?.let { fps -> matchDisplayToFrameRate(activity, fps.toFloat()) }
        }
        val start = if (fromStart && epKey == ratingKey) 0L else (it.viewOffset ?: 0L)
        baseOffset = 0L // direct play positions are absolute; a transcode sets its own in mediaItemFor
        val item = mediaItemFor(direct = part != null, startMs = start)
        // The first title only (a next-episode switch has no preload): the Home tile's or title page's preload, if it is exactly this.
        val handover = if (vm.prefs.preload && epKey == ratingKey && part != null) engine.take(item, start) else null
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
        player.prepare()
        timing.onPrepare()
        player.playWhenReady = true
    }

    // Start timing marks (see StartTiming). Per episode only for what it logs: the line names this title.
    DisposableEffect(player, epKey) {
        fun emit() = timing.log(transcoding, it.media.firstOrNull()?.bitrate, it.ratingKey, engine.passesTrueHd)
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

    // Scrub thumbnails (Plex BIF), loaded in the background.
    var bif by remember(epKey) { mutableStateOf<dev.shelf.tv.plex.BifIndex?>(null) }
    LaunchedEffect(epKey) {
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return@LaunchedEffect
        bif = vm.plex.scrubIndex(server, part)
    }

    // Network errors: retry the same stream (a Wi-Fi blip must not downgrade a 4K remux); when the retries run out the
    // error shows and OK tries again (below), never a transcode. The TV refusing the sound: the audio steps below first.
    // Anything else (decoder, format): fall back to a server transcode once if the TV can't play the file itself.
    var netRetries by remember(epKey) { mutableStateOf(0) }
    var netFailed by remember(epKey) { mutableStateOf(false) }
    // Direct play whose audio output the TV refuses (won't open the AudioTrack, or stops taking its data): the picture is
    // fine, so the same stream starts again where it was with gentler audio, each step once per title: multichannel PCM
    // as stereo, still tunneled (kept from then on, a device fact: PlayEngine.downmix); then this title untunneled; then
    // the transcode. Offload (5003/5004) is never on here.
    var untunneled by remember(epKey) { mutableStateOf(false) }
    /** The audio step taken last (the transcode too), until an audio output opens: logged then, so the log tells which worked. */
    var audioStep by remember(epKey) { mutableStateOf<String?>(null) }
    /** While converting: the badges of the video really playing (see ControlsOverlay), not the file's. */
    var convertedBadges by remember(epKey) { mutableStateOf(emptyList<String>()) }

    fun fallBackToTranscode() {
        transcoding = true
        // Shelf's own tunneling again: the server's stereo plays tunneled on this TV, and it paces 24p.
        if (untunneled) player.trackSelectionParameters = player.trackSelectionParameters.withTunneling(engine.tunneling)
        player.setMediaItem(mediaItemFor(direct = false, startMs = position()), 0L)
        player.prepare()
        player.playWhenReady = true
    }

    /** Takes the next audio step for [e] and names it; null when none is left (the transcode is next). */
    fun takeAudioStep(e: PlaybackException): String? {
        // What the audio sink was given: the decoder's PCM, or the passthrough stream.
        val sinkInput = generateSequence(e.cause) { c -> c.cause }.take(8).firstNotNullOfOrNull { c ->
            (c as? AudioSink.InitializationException)?.format ?: (c as? AudioSink.WriteException)?.format
        }
        val step = when {
            !engine.downmix && sinkInput != null && downmixes(sinkInput) -> { engine.downmix = true; "downmix" }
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

    DisposableEffect(player, epKey) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { if (playing) netRetries = 0 }
            override fun onPlayerError(e: PlaybackException) {
                Log.w(TAG, "playback error ${e.errorCodeName}", e)
                if (e.errorCode in 2000..2999) {
                    if (netRetries < 4) {
                        netRetries++
                        scope.launch {
                            delay(1500L * netRetries)
                            player.prepare()
                            player.playWhenReady = true
                        }
                    } else {
                        netFailed = true
                        error = "Can't reach the server (${e.errorCodeName}). Press OK to try again."
                    }
                } else if (!transcoding) {
                    val audioOut = e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                        e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
                    val step = if (audioOut) takeAudioStep(e) else null
                    if (audioOut) Log.w(TAG, "audio fallback step=${step ?: "transcode"} code=${e.errorCodeName} key=$epKey")
                    audioStep = if (audioOut) step ?: "transcode" else null
                    if (step != null) {
                        // Same stream, same position: the player kept both through the error.
                        player.prepare()
                        player.playWhenReady = true
                    } else {
                        fallBackToTranscode()
                    }
                } else {
                    error = "Can't play this file (${e.errorCodeName})."
                }
            }
            override fun onTracksChanged(tracks: Tracks) {
                // Audio the TV can neither decode nor pass through (none selected, and not turned off): the server converts
                // it, rather than the film playing silent. A file with no audio at all still plays as it is.
                if (!transcoding && tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) &&
                    !player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)
                ) {
                    Log.w(TAG, "no playable audio track key=$epKey: transcode")
                    fallBackToTranscode()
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
                // Only once the conversion's tracks are known: a late event of the direct stream before it must not count.
                if (transcoding && player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)) convertedBadges = playingVideoBadges(format)
            }
        }
        player.addListener(l)
        player.addAnalyticsListener(a)
        onDispose { player.removeListener(l); player.removeAnalyticsListener(a) }
    }

    // ---------- progress reporting ----------
    var isPlaying by remember { mutableStateOf(false) }
    // Read only where it is shown or compared (derived below, the overlay): a tick must not
    // recompose the screen while the controls are hidden.
    val pos = remember(epKey) { mutableLongStateOf(0L) }
    var buffering by remember { mutableStateOf(true) }
    DisposableEffect(player, epKey) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (switching) return // this episode's "stopped" is already on its way
                scope.launch {
                    runCatching { vm.plex.timeline(server, it, if (playing) "playing" else "paused", position(), duration()) }
                }
            }
            override fun onPlaybackStateChanged(state: Int) { buffering = state == Player.STATE_BUFFERING }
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

    LaunchedEffect(player, epKey) {
        var tick = 0
        while (isActive) {
            if (!switching) {
                pos.longValue = position()
                if (++tick % 20 == 0 && player.isPlaying) {
                    // Fire and forget: a slow server must not freeze the clock / skip-intro checks.
                    val at = pos.longValue; val d = duration()
                    scope.launch { runCatching { vm.plex.timeline(server, it, "playing", at, d) } }
                }
            }
            delay(500)
        }
    }

    // ---------- markers / next episode ----------
    val intro = it.markers.firstOrNull { m -> m.type == "intro" }
    val credits = it.markers.firstOrNull { m -> m.type == "credits" }
    // Derived: the screen only recomposes when a boundary is crossed, not on every position tick.
    val inIntro by remember(epKey) {
        derivedStateOf { val p = pos.longValue; intro != null && p in intro.startTimeOffset until intro.endTimeOffset - 1000 }
    }
    val inCredits by remember(epKey) {
        derivedStateOf {
            val p = pos.longValue
            (credits != null && p >= credits.startTimeOffset) ||
                (credits == null && duration() > 0 && p > duration() - 30_000 && it.isEpisode)
        }
    }
    var nextEpisode by remember(epKey) { mutableStateOf<PlexItem?>(null) }
    LaunchedEffect(epKey) { if (it.isEpisode) nextEpisode = vm.nextEpisode(it) }
    var previousEpisode by remember(epKey) { mutableStateOf<PlexItem?>(null) }
    LaunchedEffect(epKey) { if (it.isEpisode) previousEpisode = vm.previousEpisode(it) }
    // The episode strip's cards (null while loading, empty when there is nothing to show), once per episode and off the
    // main thread: pressing Down never waits on the network.
    var stripEntries by remember(epKey) { mutableStateOf<List<StripEntry>?>(null) }
    LaunchedEffect(epKey) {
        if (!it.isEpisode) return@LaunchedEffect
        val entries = loadEpisodeStrip(vm, it)
        stripEntries = entries
        vm.loadEpisodeScores(entries.map { s -> s.item }) // the cards' IMDb scores, before the strip is opened
    }
    var countdown by remember(epKey) { mutableStateOf<Int?>(null) }
    var dismissedNext by remember(epKey) { mutableStateOf(false) }
    val showNext by remember(epKey) { derivedStateOf { inCredits && nextEpisode != null && !dismissedNext } }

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
            vm.promoteInUpNext(it, position())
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
        controls = false
        panel = false
        stripOpen = false
        scrubTarget = null
        val at = position(); val d = duration()
        player.pause()
        stoppedKey = it.ratingKey
        vm.reportStopped(it, at, d)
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
            val n = runCatching { vm.playable(next.ratingKey) }.getOrNull()
            timing.onMeta(prefetched)
            if (exiting) return@launch // Back/HOME came first: the player is on its way out
            switching = false
            if (n == null) { error = "Couldn't load this title."; return@launch }
            loaded = n // per-episode state and effects restart from here
            controls = true
            lastInput = System.currentTimeMillis()
        }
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

    // End of the title: the next episode, or out the way Back goes.
    DisposableEffect(player, epKey) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    val n = nextEpisode
                    if (n != null && !dismissedNext) switchTo(n) else exit()
                }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(epKey, showNext) {
        if (!showNext) { countdown = null; return@LaunchedEffect }
        nextEpisode?.let { n -> vm.prefetchPlayable(n) }
        for (s in 10 downTo 1) { countdown = s; delay(1000) }
        nextEpisode?.let { n -> switchTo(n) }
    }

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
                runCatching { stripFocus.requestFocus() }
                delay(50)
            }
        } else {
            while (!rootFocused[0] && !exiting && tries++ < 20) {
                runCatching { rootFocus.requestFocus() }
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
    LaunchedEffect(Unit) { delay(50); runCatching { rootFocus.requestFocus() } }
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
                if (!onPanel) runCatching { rootFocus.requestFocus() }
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
    // The server sends only the one audio stream it converts, so the panel lists the file's own (Plex's list), and a pick
    // restarts the conversion with it: saved on the server first (the transcoder takes the part's selected stream), then a
    // new session where the player is (the old one may keep its decision), and the old session stopped.
    val convertedStreams = remember(epKey) { it.media.firstOrNull()?.parts?.firstOrNull()?.streams.orEmpty().filter { s -> s.streamType == 2 } }
    /** The stream picked here: the item's `selected` flags are stale after a pick. */
    var convertedAudio by remember(epKey) { mutableStateOf<Long?>(null) }
    var audioPick by remember(epKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun convertedAudioId(): Long? = convertedAudio ?: (convertedStreams.firstOrNull { s -> s.selected } ?: convertedStreams.firstOrNull())?.id
    fun pickConvertedAudio(s: PlexStream) {
        panel = false
        val part = it.media.firstOrNull()?.parts?.firstOrNull() ?: return
        if (s.id == convertedAudioId()) return
        audioPick?.cancel()
        audioPick = scope.launch {
            val saved = runCatching { vm.plex.setStreams(server, part.id, s.id, null) }.isSuccess
            ensureActive()
            if (!saved) { Log.w(TAG, "transcode audio not saved stream=${s.id} key=$epKey"); return@launch }
            if (exiting || switching || loaded?.ratingKey != epKey) return@launch
            convertedAudio = s.id
            vm.prefs.saveTrackChoice(it.titleOwnerKey, s.languageCode?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) }, savedSubtitleChoice(player))
            val old = session
            session = UUID.randomUUID().toString()
            player.setMediaItem(mediaItemFor(direct = false, startMs = position()), 0L)
            player.prepare()
            vm.stopTranscode(old)
            Log.i(TAG, "transcode audio stream=${s.id} lang=${s.languageCode ?: "-"} key=$epKey")
        }
    }

    LaunchedEffect(panel, epKey) {
        if (panel) {
            val choices = buildTrackChoices(player) {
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
            // While converting, the audio rows are the file's own streams (none listed: the player's, as before).
            val current = convertedAudioId()
            val converted = if (transcoding) {
                convertedStreams.mapIndexed { i, s -> TrackChoice(plexAudioLabel(s, i), s.id == current) { pickConvertedAudio(s) } }
            } else emptyList()
            trackChoices = (converted.ifEmpty { choices.first }) to choices.second
            delay(50); runCatching { panelFocus.requestFocus() }
        }
        else {
            // The panel fades out with its focused row still in it: a single request can land on a node that is
            // about to go, leaving nothing focused and every key dead. Keep asking until the root really has it.
            var tries = 0
            while (!rootFocused[0] && !exiting && tries++ < 20) {
                runCatching { rootFocus.requestFocus() }
                delay(50)
            }
        }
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
        pos.longValue = target
    }

    fun seekTo(targetMs: Long) { seekBy(targetMs - position()) }

    // Commit once the remote goes quiet. (A flow, not a keyed effect: no recomposition per scrub step.)
    LaunchedEffect(player, epKey) {
        snapshotFlow { scrubTarget }.collectLatest { t ->
            if (t == null) return@collectLatest
            delay(700)
            seekTo(t)
            scrubTarget = null
        }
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
                if (netFailed && (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                    // Same stream, same position: the player kept both through the error.
                    netFailed = false; netRetries = 0; error = null
                    player.prepare()
                    player.playWhenReady = true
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
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> return@onPreviewKeyEvent !stripFocused[0] // the card's own click
                    }
                }
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        when {
                            scrubTarget != null -> { val t: Long = scrubTarget ?: 0L; seekTo(t); scrubTarget = null }
                            showNext -> nextEpisode?.let { n -> switchTo(n) }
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
                    Key.MediaNext -> nextEpisode?.let { n -> switchTo(n) }
                    Key.MediaPrevious -> previousEpisode?.let { p -> switchTo(p) }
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
                            it.isEpisode && entries == null -> Unit
                            it.isEpisode && entries != null && entries.size > 1 -> { stripOpen = true; controls = true }
                            // A movie (or an episode alone in its season): hides the controls when nothing needs them.
                            else -> controls = !(controls && isPlaying && scrubTarget == null)
                        }
                    }
                    Key.Back, Key.Escape -> {
                        when {
                            scrubTarget != null -> scrubTarget = null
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
        LaunchedEffect(buffering, switching) { if (buffering || switching) { delay(500); showSpinner = true } else showSpinner = false }
        // While the artwork covers the video, its own spinner shows instead.
        FadeVisibility(showSpinner && cover.gone, modifier = Modifier.align(Alignment.Center)) {
            Spinner()
        }
        error?.let { msg ->
            Text(msg, color = Tok.Text, fontSize = 18.sp, modifier = Modifier.align(Alignment.Center))
        }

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
                vm, it, transcoding, { convertedBadges }, pos, { scrubTarget }, { duration() }, bif,
                status = {
                    buildString {
                        if (!isPlaying && !buffering) append("Paused  ·  ")
                        append("↑ Audio & Subtitles")
                        if (it.isEpisode && (stripEntries?.size ?: 0) > 1) append("  ·  ↓ Episodes")
                        if (vm.prefs.playbackStats) {
                            append("     ")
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

        // Skip Intro / Skip Credits / Next Episode — OK activates whichever is showing.
        val pill = when {
            scrubbing || switching || stripOpen -> null
            showNext -> "Next Episode" + (countdown?.let { s -> "  ·  $s" } ?: "")
            inIntro -> "Skip Intro"
            inCredits && credits != null && nextEpisode == null -> "Skip Credits"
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

/** A language code as the panel names it ("lt": "Lithuanian"); null when undetermined. */
private fun languageName(code: String?): String? =
    code?.takeIf { it != "und" && it != C.LANGUAGE_UNDETERMINED }
        ?.let { l -> Locale.forLanguageTag(l).displayLanguage.takeIf { it.isNotBlank() } ?: l }

/**
 * A track's name in the panel: its language, with the file's own title in brackets when that says more ("English (Full)").
 * A title alone hid the language: two subtitle tracks both called "Full" could not be told apart.
 */
private fun trackName(language: String?, title: String?): String? {
    val lang = languageName(language)
    val t = title?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        t == null -> lang
        lang == null || t.contains(lang, ignoreCase = true) -> t
        else -> "$lang ($t)"
    }
}

private fun audioCodecName(mime: String?): String? = when (mime) {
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

/** A panel row's text, for the player's own tracks and Plex's list alike: name · codec · channels. */
private fun trackLabel(name: String, codec: String?, channels: Int): String {
    val ch = when (channels) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null }
    return listOfNotNull(name, codec, ch).joinToString("  ·  ")
}

/** A Plex audio stream labelled as the player's own tracks are (see buildTrackChoices); [i] is its place among them. */
private fun plexAudioLabel(s: PlexStream, i: Int): String {
    val atmos = listOfNotNull(s.displayTitle, s.extendedDisplayTitle, s.title).any { t -> t.contains("Atmos", ignoreCase = true) }
    val mime = when (s.codec?.lowercase()) {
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
    val lang = s.languageCode?.let { l -> androidx.media3.common.util.Util.normalizeLanguageCode(l) }
    return trackLabel(trackName(lang, s.title) ?: "Track ${i + 1}", audioCodecName(mime), s.channels ?: Format.NO_VALUE)
}

/** While converting: badges of the video really playing (its size, HDR if the conversion kept it), not of the file. */
private fun playingVideoBadges(f: Format): List<String> = listOfNotNull(
    when {
        f.width >= 3840 || f.height >= 2160 -> "4K"
        f.width >= 1280 || f.height >= 720 -> "HD"
        f.width > 0 && f.height > 0 -> "SD"
        else -> null
    },
    when (f.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10"
        C.COLOR_TRANSFER_HLG -> "HLG"
        else -> null
    },
)

private fun buildTrackChoices(player: ExoPlayer, close: () -> Unit): Pair<List<TrackChoice>, List<TrackChoice>> {
    fun label(g: Tracks.Group, i: Int): String {
        val f = g.getTrackFormat(i)
        val name = trackName(f.language, f.label) ?: if (g.type == C.TRACK_TYPE_AUDIO) "Track ${i + 1}" else "Subtitles"
        return trackLabel(name, audioCodecName(f.sampleMimeType)?.takeIf { g.type == C.TRACK_TYPE_AUDIO }, f.channelCount)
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

/** Title top-left, scrubber at the bottom. Reads of the fast-changing state happen in here, not in the screen. */
@Composable
private fun ControlsOverlay(
    vm: ShelfViewModel,
    item: PlexItem,
    transcoding: Boolean,
    convertedBadges: () -> List<String>,
    pos: LongState,
    scrubTarget: () -> Long?,
    duration: () -> Long,
    bif: dev.shelf.tv.plex.BifIndex?,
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
            QualityBadges(if (transcoding) convertedBadges() + "Converted by server" else item.qualityBadges() + "Original quality")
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
    bif: dev.shelf.tv.plex.BifIndex?,
    status: () -> String,
    modifier: Modifier,
) {
    val target = scrubTarget()
    val d = duration().coerceAtLeast(1L)
    val shown = target ?: pos.longValue
    val fraction = (shown.toFloat() / d).coerceIn(0f, 1f)
    // Bar and thumbnail follow this, read in the layout/draw phase only: steps of 10-120 s glide
    // (a spring keeps its velocity across the next key repeat, so it never lags a held key), and
    // normal playback just tracks the position.
    val frac = remember { Animatable(fraction) }
    val scrubbing = target != null
    LaunchedEffect(fraction, scrubbing) {
        if (scrubbing) frac.animateTo(fraction, spring(stiffness = 800f)) else frac.snapTo(fraction)
    }
    Column(modifier.fillMaxWidth().padding(horizontal = Tok.Edge, vertical = 40.dp)) {
        if (target != null && bif != null) ScrubPreview(bif, target, frac)
        ScrubBar(frac, Modifier.height(6.dp))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(clock(shown), color = Tok.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            Text(status(), color = Tok.Text3, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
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

/** Decoded scrub thumbnails of one BIF: small LRU, decoded off the main thread. */
private class ThumbCache(private val bif: dev.shelf.tv.plex.BifIndex) {
    private val cache = android.util.LruCache<Int, ImageBitmap>(24)

    suspend fun load(i: Int): ImageBitmap? {
        cache.get(i)?.let { return it }
        return withContext(Dispatchers.Default) {
            bif.decode(i) { b, off, len -> android.graphics.BitmapFactory.decodeByteArray(b, off, len)?.asImageBitmap() }
                ?.also { img -> cache.put(i, img) }
        }
    }

    fun has(i: Int) = cache.get(i) != null
}

/** Thumbnail floating above the scrubber at the target position (only while scrubbing). */
@Composable
private fun ScrubPreview(bif: dev.shelf.tv.plex.BifIndex, target: Long, frac: Animatable<Float, AnimationVector1D>) {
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
    vm.prefs.saveTrackChoice(item.titleOwnerKey, audio?.language, savedSubtitleChoice(player))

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

/** The subtitle half of a remembered track choice (see rememberTracks): "off", or the language of the subtitles showing. */
private fun savedSubtitleChoice(player: ExoPlayer): String? {
    if (player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return "off"
    for (g in player.currentTracks.groups) for (i in 0 until g.length) {
        if (g.type == C.TRACK_TYPE_TEXT && g.isTrackSelected(i)) return g.getTrackFormat(i).language
    }
    return null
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
