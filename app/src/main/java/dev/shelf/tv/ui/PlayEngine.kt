@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.shelf.tv.ui

import android.content.Context
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.Util
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager.PreloadStatus
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.net.Http
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.server.MediaClient
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private const val TAG = "ShelfPlayer"

/** The owner of a preload started by focus resting on a Home tile; a title page's is its ratingKey. */
internal const val HOME_PRELOAD = "home"

/**
 * How much of the stream a preload loads past its start position, then stops. Play needs 1 s
 * (bufferForPlaybackMs); the rest is margin. At 60-80 Mbps this is ~25-30 MB, far below the player's 30 s minimum.
 */
private const val PRELOAD_MS = 3_000L

/** The sidecar subtitle tracks the server lists for [part]. */
internal fun subtitleConfigs(plex: MediaClient, server: PlexServer, part: PlexPart?): List<MediaItem.SubtitleConfiguration> =
    part?.streams.orEmpty().filter { s -> s.streamType == 3 && s.key != null }.mapNotNull { s ->
        val mime = when (s.codec?.lowercase()) {
            "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "vtt", "webvtt" -> MimeTypes.TEXT_VTT
            else -> null
        } ?: return@mapNotNull null
        val url = plex.subtitleUrl(server, s) ?: return@mapNotNull null
        MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(url))
            .setId(SIDECAR_ID_PREFIX + s.id) // tells it from a subtitle track the direct stream carries (isSidecarFormat)
            .setMimeType(mime)
            .setLanguage(s.languageCode ?: s.language)
            .setLabel(s.displayTitle)
            .setSelectionFlags(if (s.forced) C.SELECTION_FLAG_FORCED else 0)
            .build()
    }

/** What direct play of [part] plays. The player and the preload both build it here, so the preload is the very same item. */
internal fun directMediaItem(plex: MediaClient, server: PlexServer, part: PlexPart): MediaItem =
    MediaItem.Builder().setUri(plex.directPlayUrl(server, part)).setSubtitleConfigurations(subtitleConfigs(plex, server, part)).build()

/**
 * [base] with the audio/subtitle choice [item] starts with (saved for its show or movie, else the server's own), and the
 * engine's own [tunneling]: the title before may have played without it (PlayerScreen's audio fallback).
 */
internal fun trackParamsFor(base: TrackSelectionParameters, prefs: Prefs, item: PlexItem, tunneling: Boolean): TrackSelectionParameters {
    val part = item.media.firstOrNull()?.parts?.firstOrNull()
    val selectedAudio = part?.streams?.firstOrNull { s -> s.streamType == 2 && s.selected }
    val selectedSub = part?.streams?.firstOrNull { s -> s.streamType == 3 && s.selected }
    val saved = prefs.trackChoice(item.titleOwnerKey)
    val audioLang = saved?.first ?: selectedAudio?.languageCode
    val subLang = when {
        saved != null -> saved.second?.takeIf { l -> l != "off" }
        else -> selectedSub?.languageCode
    }
    val subsOn = if (saved != null) saved.second != "off" && saved.second != null else selectedSub != null
    // The very track picked last, where its name tells it from the others of the language: the player then starts on it, and
    // a preload holds it. The player checks the track itself once it knows them all (PlayerScreen.applySubtitlePick).
    val picked = savedSubtitle(part, saved, prefs.subtitlePick(item.titleOwnerKey))
    val label = picked?.let { s -> if (s.key != null) s.displayTitle else s.title } // as subtitleConfigs and the file label them
    return base.buildUpon()
        .clearOverrides() // a track picked in the previous episode must not carry over
        .setPreferredAudioLanguage(audioLang)
        .setPreferredTextLanguage(picked?.languageCode ?: subLang)
        .setPreferredTextLabels(*listOfNotNull(label).toTypedArray())
        .setSelectUndeterminedTextLanguage(subsOn)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subsOn)
        .apply { if (dev.shelf.tv.data.DebugProps.noAudio) setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true) } // the silent test hook
        .build()
        .withTunneling(tunneling)
}

/** [this] with tunneling [on]. Only a DefaultTrackSelector's parameters carry it (every player's here). */
internal fun TrackSelectionParameters.withTunneling(on: Boolean): TrackSelectionParameters =
    (this as? DefaultTrackSelector.Parameters)?.takeIf { p -> p.tunnelingEnabled != on }?.buildUpon()?.setTunnelingEnabled(on)?.build() ?: this

/** -3 dB: the centre's and the surrounds' share of each side in a stereo downmix. */
private const val MINUS_3_DB = 0.70710677f

/** Left and right weight of each input channel, interleaved, scaled so that each side's weights sum to 1. */
private fun stereoWeights(vararg lr: Float): FloatArray {
    val side = lr.filterIndexed { i, _ -> i % 2 == 0 }.sum()
    return FloatArray(lr.size) { i -> lr[i] / side }
}

// ITU-R BS.775 (ffmpeg's default downmix): centre and surrounds at -3 dB, LFE left out. Scaled to sum to 1, so a
// full-scale input stays within full scale: no clipping. Channels in Android's order: FL FR FC LFE BL BR, then SL SR.
private val FIVE_ONE_TO_STEREO = stereoWeights(1f, 0f, 0f, 1f, MINUS_3_DB, MINUS_3_DB, 0f, 0f, MINUS_3_DB, 0f, 0f, MINUS_3_DB)
private val SEVEN_ONE_TO_STEREO = stereoWeights(
    1f, 0f, 0f, 1f, MINUS_3_DB, MINUS_3_DB, 0f, 0f, MINUS_3_DB, 0f, 0f, MINUS_3_DB, MINUS_3_DB, 0f, 0f, MINUS_3_DB,
)

private fun downmixMatrix(channels: Int): FloatArray? = when (channels) {
    6 -> FIVE_ONE_TO_STEREO
    8 -> SEVEN_ONE_TO_STEREO
    else -> null
}

/** True if [sinkInput] (what an audio sink was given) is PCM that [PlayEngine.downmix] turns into stereo: 5.1 or 7.1. */
internal fun downmixes(sinkInput: Format): Boolean = sinkInput.sampleMimeType == MimeTypes.AUDIO_RAW && downmixMatrix(sinkInput.channelCount) != null

/**
 * 5.1 and 7.1 PCM out as stereo, only while [on] says so ([PlayEngine.downmix]): the A80J refused a tunneled 5.1 PCM
 * AudioTrack (HE-AAC 5.1, "Cannot create AudioTrack"). Any other PCM passes untouched, and passthrough (E-AC3 to the
 * soundbar) never reaches an audio processor. [on] is read when the sink is configured, i.e. at each (re)start.
 */
internal class StereoDownmix(private val on: () -> Boolean) : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        // DefaultAudioSink gives its processors 16-bit PCM (float output stays off).
        if (on() && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && downmixMatrix(inputAudioFormat.channelCount) != null) {
            AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val channels = inputAudioFormat.channelCount
        val m = checkNotNull(downmixMatrix(channels)) // active only for 5.1 and 7.1 (onConfigure)
        val frames = inputBuffer.remaining() / (2 * channels)
        val out = replaceOutputBuffer(frames * 4)
        var at = inputBuffer.position()
        for (f in 0 until frames) {
            var l = 0f
            var r = 0f
            for (c in 0 until channels) {
                val s = inputBuffer.getShort(at).toFloat()
                at += 2
                l += s * m[2 * c]
                r += s * m[2 * c + 1]
            }
            out.putShort(l.roundToInt().coerceIn(-32768, 32767).toShort())
            out.putShort(r.roundToInt().coerceIn(-32768, 32767).toShort())
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }
}

/** How much passthrough audio must be written before it starts playing: ~250 ms of a 768 kbps E-AC3 track. */
private const val PASSTHROUGH_START_BYTES = 24_000

/**
 * Passthrough audio (E-AC3 to the soundbar) starts once [PASSTHROUGH_START_BYTES] are written, not when its whole buffer is.
 *
 * Media3 sizes a passthrough buffer as 250 ms at the stream's bitrate, but Plex's MKV files carry none, so E-AC3 gets
 * 250 ms at the codec's 6 Mbit/s maximum: 192000 bytes, about 2 s of a real track. An AudioTrack starts only once its
 * start threshold is written, and that defaults to the whole buffer. Tunneled video meanwhile shows its first frame as
 * soon as it is decoded, so on a resume or an episode switch the sound came 0.7-2.2 s after the picture (measured:
 * `starttrace` audioPlayout vs firstFrame). The big buffer stays as the cushion; only the start threshold drops (API 31+).
 */
private class QuickStartAudioTracks : DefaultAudioSink.AudioTrackProvider {
    private val base = DefaultAudioTrackProvider()

    override fun getAudioTrack(
        config: AudioSink.AudioTrackConfig,
        audioAttributes: androidx.media3.common.AudioAttributes,
        audioSessionId: Int,
        context: Context?,
    ): AudioTrack = base.getAudioTrack(config, audioAttributes, audioSessionId, context).also { track ->
        startEarly(track, config.encoding, config.bufferSize)
    }
}

/** A passthrough [track] starts once [PASSTHROUGH_START_BYTES] are written (see [QuickStartAudioTracks]); PCM is left as it is. */
private fun startEarly(track: AudioTrack, encoding: Int, bufferSize: Int) {
    if (Build.VERSION.SDK_INT >= 31 && !Util.isEncodingLinearPcm(encoding)) {
        try {
            val actual = track.setStartThresholdInFrames(minOf(bufferSize, PASSTHROUGH_START_BYTES))
            Log.i(TAG, "audio start threshold $actual/$bufferSize enc=$encoding")
        } catch (e: Exception) {
            Log.w(TAG, "audio start threshold not set", e) // the track still plays, just starts later
        }
    }
}

/**
 * TrueHD Passthrough (experimental, [PlayEngine.trueHd]). The A80J lists neither Dolby TrueHD nor MAT on its HDMI
 * output, so Media3 rates a TrueHD track unsupported and Shelf hides it. While [on] says so, this adds TrueHD
 * passthrough to what [base] reports (Media3's own provider: the TV's real capabilities, still followed as they change)
 * and configures its AudioTrack as Media3 would for a TV that lists TrueHD. The TV then takes it or refuses it
 * (PlayerScreen's audio fallback). It also starts passthrough tracks early, as [QuickStartAudioTracks] does: Media3
 * takes no AudioTrackProvider together with an AudioOutputProvider.
 */
private class TrueHdPassthrough(base: AudioOutputProvider, private val on: () -> Boolean) : ForwardingAudioOutputProvider(base) {
    private fun forced(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_TRUEHD && on()

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        val real = super.getFormatSupport(formatConfig)
        return if (real.supportLevel == AudioOutputProvider.FORMAT_UNSUPPORTED && forced(formatConfig.format)) {
            real.buildUpon().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
        } else {
            real
        }
    }

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig =
        try {
            super.getOutputConfig(formatConfig) // Media3's own, also for TrueHD on a TV that lists it
        } catch (e: AudioOutputProvider.ConfigurationException) {
            // Also once [on] has turned false (the TV refused it): the sink still holds the refused TrueHD stream as its
            // configuration, and builds it again when tunneling flips for the next stream (MediaCodecAudioRenderer.onEnabled).
            // Throwing there ended the transcode fallback in "Can't play this file" (TV, 2026-12-11).
            if (formatConfig.format.sampleMimeType != MimeTypes.AUDIO_TRUEHD) throw e
            trueHdOutputConfig(formatConfig)
        }

    override fun getAudioOutput(outputConfig: AudioOutputProvider.OutputConfig): AudioOutput =
        super.getAudioOutput(outputConfig).also { output ->
            if (output is AudioTrackAudioOutput) startEarly(output.audioTrack, outputConfig.encoding, outputConfig.bufferSize)
        }
}

/**
 * The AudioTrack config Media3 1.11.1 gives a TrueHD stream when the TV lists TrueHD (the passthrough branch of
 * AudioTrackAudioOutputProvider.getOutputConfig): the stream's rate and channels (7.1 if unknown), and 250 ms of
 * TrueHD's peak rate as the buffer unless the stream states its bitrate.
 */
private fun trueHdOutputConfig(c: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
    val f = c.format
    val encoding = C.ENCODING_DOLBY_TRUEHD
    val channelMask = Util.getAudioTrackChannelConfig(if (f.channelCount != Format.NO_VALUE) f.channelCount else 8)
    val bufferSize = if (c.preferredBufferSize != C.LENGTH_UNSET) c.preferredBufferSize else {
        DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT.getBufferSizeInBytes(
            AudioTrack.getMinBufferSize(f.sampleRate, channelMask, encoding), encoding, DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH,
            /* pcmFrameSize = */ 1, f.sampleRate, f.bitrate, /* maxAudioTrackPlaybackSpeed = */ 1.0,
        )
    }
    return AudioOutputProvider.OutputConfig.Builder()
        .setEncoding(encoding)
        .setSampleRate(f.sampleRate)
        .setChannelMask(channelMask)
        .setBufferSize(bufferSize)
        .setAudioSessionId(c.audioSessionId)
        .setAudioAttributes(c.audioAttributes)
        .setIsTunneling(c.enableTunneling)
        .setUsePlaybackParameters(c.enablePlaybackParameters)
        .setVirtualDeviceId(c.virtualDeviceId)
        .build()
}

/** What [PlayEngine.take] hands the player: the preloaded source, whether the whole target range was loaded yet, and whose preload it was ([HOME_PRELOAD] or a title page). */
class Handover(val source: MediaSource, val ready: Boolean, val owner: String)

/**
 * Builds every player, and preloads the stream Play would start for a title page or a focused Home tile.
 *
 * A preload only hands its buffer over if the preloader and the player share their parts (renderer
 * capabilities, load control, bandwidth meter, media source factory, playback thread), so both come from one
 * [DefaultPreloadManager] builder. The preload does the network, container parse and sample buffering of
 * [PreloadMediaSource] and nothing else: no codec, no audio sink, no audio focus (the manager only asks the
 * renderers what they could decode). At most one preload lives at a time. Main thread only, except construction.
 *
 * [tunneling] and [trueHd] (TrueHD Passthrough, experimental) are the settings it was built with: ShelfViewModel builds
 * a new engine when either changes.
 */
class PlayEngine(private val app: Context, private val prefs: Prefs, val tunneling: Boolean, val trueHd: Boolean) {
    /** Bytes received from the network, for the player's readout; shared because a preloaded source keeps its data source. */
    val rate = RateMeter()

    /** Every player's and the preload's data sources (see PlexDataSourceFactory), the direct stream's too ([streamSource]). */
    private val dataSources = PlexDataSourceFactory(app, rate)

    private val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

    @Volatile private var target = PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
    private var preloadSelector: DefaultTrackSelector? = null
    private var buildingManager = false

    private val builder: DefaultPreloadManager.Builder
    private val manager: DefaultPreloadManager

    /**
     * 5.1 and 7.1 PCM play as stereo (see [StereoDownmix]). Set for one title (PlayerScreen resets it at each title's start)
     * once the server's own conversion of its multichannel PCM (the direct stream: E-AC3 5.1/7.1) was not available: the
     * stereo downmix is the fallback, not the first choice. Read on the playback thread whenever an audio sink is configured.
     */
    @Volatile var downmix = false

    /**
     * This TV refused a multichannel PCM AudioTrack (a device fact, kept for this engine's life): later titles whose selected
     * audio would decode to such PCM go to the direct stream at once, without the refused start first.
     */
    @Volatile var surroundPcmRefused = false

    /**
     * The TV refused [trueHd]'s TrueHD even untunneled (PlayerScreen's audio fallback). Kept for this engine's life, like
     * [downmix]: later titles find TrueHD unsupported again (Media3's own verdict) instead of failing first. The
     * preloader's renderers and the player's read it alike, so a preload still selects what the player will.
     */
    @Volatile var trueHdRefused = false

    /** TrueHD is offered and sent to the sound system as it is (see [TrueHdPassthrough]). */
    val passesTrueHd: Boolean get() = trueHd && !trueHdRefused

    private class Held(var owner: String, val ratingKey: String, val item: MediaItem, val startMs: Long) {
        var ready = false
        var failed = false
    }

    private var held: Held? = null
    /** The source the player took: stays in the manager until the player is gone (see [finish]). */
    private var handed: MediaSource? = null

    init {
        // No decoder-extension module is in the build: EXTENSION_RENDERER_MODE_ON would only probe for them by reflection.
        val renderers = object : DefaultRenderersFactory(app) {
            // Media3's own sink (same two flags), with passthrough tracks that start early (see QuickStartAudioTracks)
            // and multichannel PCM as stereo once this TV needs it (see downmix). With TrueHD Passthrough on, Media3's
            // own audio output provider wrapped in TrueHdPassthrough, which starts the tracks early itself.
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                    .apply {
                        if (trueHd) setAudioOutputProvider(TrueHdPassthrough(AudioTrackAudioOutputProvider.Builder(context).build()) { passesTrueHd })
                        else setAudioTrackProvider(QuickStartAudioTracks())
                    }
                    .setAudioProcessors(arrayOf<AudioProcessor>(StereoDownmix { downmix }))
                    .build()
        }
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        // 4K remuxes peak at 60-80 Mbps; Exo's default byte cap (~140 MB) holds only ~13 s of that,
        // so a Wi-Fi hiccup drains it. Buffer by bytes as much as the heap safely allows.
        val heap = Runtime.getRuntime().maxMemory()
        val targetBytes = (heap * 0.55).toLong().coerceIn(96L shl 20, 340L shl 20).toInt()
        val loadControl = DefaultLoadControl.Builder()
            // Start at 1 s (Media3's own default): 2.5 s of a 60-80 Mbps remux is 20-25 MB, seconds of waiting
            // before the first picture. 5 s after a stall: shorter thresholds just re-stall a moment later on a slow link.
            .setBufferDurationsMs(30_000, 180_000, 1_000, 5_000)
            // The last 10 s stay in memory (from their keyframe): a rewind of a step or two plays at once instead of loading again.
            .setBackBuffer(10_000, /* retainBackBufferFromKeyframe = */ true)
            .setTargetBufferBytes(targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        builder = DefaultPreloadManager.Builder(app, TargetPreloadStatusControl<Int, PreloadStatus> { target })
            .setRenderersFactory(renderers)
            .setLoadControl(loadControl)
            // Direct-play files come through several parallel range requests (much
            // faster on lossy Wi-Fi); everything else (HLS, subtitles) uses the default.
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources).setLoadErrorHandlingPolicy(RefusalsEndAtOnce))
            .setTrackSelectorFactory { c ->
                DefaultTrackSelector(c).apply {
                    // Tunneled playback hands frames straight to the TV's video pipeline: the panel
                    // paces 23.976p itself (no 3:2 judder from the UI's 60 Hz clock) and CPU/GPU stay free.
                    // debug.shelf.noaudio (DebugProps): no audio track is ever selected, so no audio output is opened.
                    parameters = buildUponParameters().setTunnelingEnabled(tunneling)
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, dev.shelf.tv.data.DebugProps.noAudio).build()
                    if (!buildingManager && dev.shelf.tv.data.DebugProps.noAudio) Log.w(TAG, "player without audio (debug.shelf.noaudio=1)")
                    // The first selector the builder asks for is the preloader's own (build() below); the rest are players'.
                    if (buildingManager) preloadSelector = this
                }
            }
        buildingManager = true
        manager = builder.build()
        buildingManager = false
        preloadSelector?.setAudioAttributes(audioAttributes)
        manager.addListener(object : PreloadManagerListener {
            override fun onCompleted(mediaItem: MediaItem) {
                val h = held ?: return
                if (h.item == mediaItem) { h.ready = true; Log.i(TAG, "preload ready startMs=${h.startMs}") }
            }
            override fun onError(error: PreloadException) {
                // Never reaches the UI: Play falls back to the normal start (see take).
                val h = held ?: return
                if (h.item == error.mediaItem) { h.failed = true; Log.w(TAG, "preload failed", error) }
            }
        })
    }

    fun createPlayer(): ExoPlayer = builder.buildExoPlayer(
        ExoPlayer.Builder(app)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true),
    )

    /**
     * The direct stream's source (PlayerScreen): one HTTP response the server writes as it converts, readable once. A
     * failed load is not retried here, which would ask the same session again from a byte offset: the player's error
     * starts a new session where it was instead. Plain data source (not a "/library/parts/" URL). The sidecar subtitles
     * count from the title's start and the stream from its offset: their cues come [offsetUs] earlier. A track the stream carries itself
     * (an embedded subtitle the server muxed in) already counts from the stream's start and is not shifted.
     */
    fun streamSource(item: MediaItem, offsetUs: Long): MediaSource =
        DefaultMediaSourceFactory(dataSources)
            .setSubtitleParserFactory(ShiftedSubtitles(DefaultSubtitleParserFactory(), offsetUs))
            .setLoadErrorHandlingPolicy(NoRetry)
            .createMediaSource(item)

    /** True while a preload of [ratingKey] is held (loading or loaded): a page whose Play target it is can adopt it at once. */
    fun holds(ratingKey: String): Boolean = held?.let { h -> !h.failed && h.ratingKey == ratingKey } == true

    /**
     * Preloads [mediaItem] (what Play would start for [item]) from [startMs], replacing any other preload. The very same
     * item and start already held is kept and just changes owner: that is how a title page adopts a Home tile's preload.
     */
    fun preload(owner: String, item: PlexItem, mediaItem: MediaItem, startMs: Long) {
        val h = held
        if (h != null && !h.failed && h.item == mediaItem && h.startMs == startMs) { h.owner = owner; return }
        manager.reset() // one at a time (this also lets go of a source whose player is already gone)
        // Select the same audio/subtitle tracks the player will, so the buffer holds the ones it plays.
        preloadSelector?.let { s -> s.setParameters(trackParamsFor(s.parameters, prefs, item, tunneling)) }
        target = PreloadStatus.specifiedRangeLoaded(startMs, PRELOAD_MS)
        held = Held(owner, item.ratingKey, mediaItem, startMs)
        manager.add(mediaItem, 0)
        manager.invalidate()
        Log.i(TAG, "preload start key=${item.ratingKey} startMs=$startMs")
    }

    /** Lets go of the preload unless one of the owners [keepFor] holds it: its network is cancelled and its buffer freed. */
    fun drop(vararg keepFor: String) {
        val h = held ?: return
        if (h.owner in keepFor) return
        held = null
        manager.reset()
        Log.i(TAG, "preload dropped startMs=${h.startMs}")
    }

    /**
     * Play: the preloaded source if it is exactly [mediaItem] at [startMs] and has not failed, else null (and the
     * preload is dropped). A preload still loading is handed over as it is: the player carries it on.
     */
    fun take(mediaItem: MediaItem, startMs: Long): Handover? {
        val h = held ?: return null
        held = null
        val source = if (!h.failed && h.item == mediaItem && h.startMs == startMs) manager.getMediaSource(mediaItem) else null
        if (source == null) { manager.reset(); return null }
        handed = source
        return Handover(source, h.ready, h.owner)
    }

    /**
     * The player that was handed [source] is gone: release it for good. Not before: an entry released while its
     * player is still starting up would throw the buffer away. A newer [preload] may have released it already.
     */
    fun finish(source: MediaSource) {
        if (handed !== source) return
        handed = null
        manager.remove(source)
    }

    fun release() {
        held = null
        handed = null
        manager.release()
    }
}

/** Every load error ends the load at once (PlayEngine.streamSource). */
private object NoRetry : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
}

/**
 * Media3's own retries, but none for a direct play file the server refuses ([isRefusalStatus]): the same answer three more
 * times only makes the person wait for it. HLS and the subtitle files keep Media3's rules.
 */
internal object RefusalsEndAtOnce : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (isRefusedFile(loadErrorInfo.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
}

/** True for a direct play file ([readsInParallel]) whose request the server answered with a refusal. */
internal fun isRefusedFile(e: java.io.IOException): Boolean =
    e is HttpDataSource.InvalidResponseCodeException && isRefusalStatus(e.responseCode) && readsInParallel(e.dataSpec.uri.path, e.dataSpec.uri.query)

/** [base]'s subtitle parsers with every cue of a sidecar file [offsetUs] earlier (PlayEngine.streamSource). */
private class ShiftedSubtitles(private val base: SubtitleParser.Factory, private val offsetUs: Long) : SubtitleParser.Factory {
    override fun supportsFormat(format: Format): Boolean = base.supportsFormat(format)
    override fun getCueReplacementBehavior(format: Format): Int = base.getCueReplacementBehavior(format)
    override fun create(format: Format): SubtitleParser {
        val parser = base.create(format)
        // A subtitle track inside the stream already counts from its start: only the sidecar files are shifted.
        if (!isSidecarFormat(format)) return parser
        return object : SubtitleParser {
            override fun parse(
                data: ByteArray, offset: Int, length: Int, outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>,
            ) {
                // A start asked for is in the shifted time: in the file it is that much later.
                val options = when {
                    outputOptions.startTimeUs == C.TIME_UNSET -> outputOptions
                    outputOptions.outputAllCues -> SubtitleParser.OutputOptions.cuesAfterThenRemainingCuesBefore(outputOptions.startTimeUs + offsetUs)
                    else -> SubtitleParser.OutputOptions.onlyCuesAfter(outputOptions.startTimeUs + offsetUs)
                }
                parser.parse(data, offset, length, options) { c ->
                    output.accept(if (c.startTimeUs == C.TIME_UNSET) c else CuesWithTiming(c.cues, c.startTimeUs - offsetUs, c.durationUs))
                }
            }
            override fun getCueReplacementBehavior(): Int = parser.cueReplacementBehavior
            override fun reset() = parser.reset()
        }
    }
}

/** Counts bytes actually received from the network by the player. */
class RateMeter : androidx.media3.datasource.TransferListener {
    val bytes = java.util.concurrent.atomic.AtomicLong()
    override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
    override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
    override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork) bytes.addAndGet(bytesTransferred.toLong())
    }
    override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
}

/** Parallel ranged reads for Plex direct-play files, OkHttp for everything else (HLS, the direct stream, subtitles). */
private class PlexDataSourceFactory(
    ctx: Context,
    private val rate: RateMeter,
) : androidx.media3.datasource.DataSource.Factory {
    // Derived from the shared client: same connection pool, so keep-alive and TLS sessions carry over.
    private val client = Http.client.newBuilder()
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 16; maxRequestsPerHost = 8 })
        .build()
    private val default = androidx.media3.datasource.DefaultDataSource.Factory(ctx, OkHttpDataSource.Factory(client)).setTransferListener(rate)
    private val parallel = dev.shelf.tv.plex.ParallelHttpDataSource.Factory(client, rate)

    override fun createDataSource(): androidx.media3.datasource.DataSource = SwitchingSource(default.createDataSource(), parallel.createDataSource())
}

/** Picks the parallel reader only for direct play file URLs (see [readsInParallel]). */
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
        val useParallel = (s == "http" || s == "https") && readsInParallel(dataSpec.uri.path, dataSpec.uri.query)
        val src = if (useParallel) parallel else fallback
        active = src
        return src.open(dataSpec)
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active!!.read(buffer, offset, length)
    override fun getUri(): android.net.Uri? = active?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()
    override fun close() { active?.close(); active = null }
}

/** A direct play file URL, read with parallel ranged requests: Plex's "/library/parts/…", Jellyfin's "/Videos/<id>/stream?static=true…". */
internal fun readsInParallel(path: String?, query: String?): Boolean =
    path != null && (path.contains("/library/parts/") ||
        (Regex("^/Videos/[^/]+/stream$").matches(path) && query?.split('&')?.any { p -> p.equals("static=true", ignoreCase = true) } == true))
