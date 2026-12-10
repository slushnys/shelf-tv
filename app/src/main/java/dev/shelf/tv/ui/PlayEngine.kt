@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.shelf.tv.ui

import android.content.Context
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.Util
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackProvider
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager.PreloadStatus
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.net.Http
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexServer

private const val TAG = "ShelfPlayer"

/** The owner of a preload started by focus resting on a Home tile; a title page's is its ratingKey. */
internal const val HOME_PRELOAD = "home"

/**
 * How much of the stream a preload loads past its start position, then stops. Play needs 1 s
 * (bufferForPlaybackMs); the rest is margin. At 60-80 Mbps this is ~25-30 MB, far below the player's 30 s minimum.
 */
private const val PRELOAD_MS = 3_000L

/** The sidecar subtitle tracks Plex lists for [part]. */
internal fun subtitleConfigs(plex: PlexClient, server: PlexServer, part: PlexPart?): List<MediaItem.SubtitleConfiguration> =
    part?.streams.orEmpty().filter { s -> s.streamType == 3 && s.key != null }.mapNotNull { s ->
        val mime = when (s.codec?.lowercase()) {
            "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "vtt", "webvtt" -> MimeTypes.TEXT_VTT
            else -> null
        } ?: return@mapNotNull null
        val url = plex.subtitleUrl(server, s) ?: return@mapNotNull null
        MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(url))
            .setMimeType(mime)
            .setLanguage(s.languageCode ?: s.language)
            .setLabel(s.displayTitle)
            .setSelectionFlags(if (s.forced) C.SELECTION_FLAG_FORCED else 0)
            .build()
    }

/** What direct play of [part] plays. The player and the preload both build it here, so the preload is the very same item. */
internal fun directMediaItem(plex: PlexClient, server: PlexServer, part: PlexPart): MediaItem =
    MediaItem.Builder().setUri(plex.directPlayUrl(server, part)).setSubtitleConfigurations(subtitleConfigs(plex, server, part)).build()

/** [base] with the audio/subtitle choice [item] starts with (saved for its show or movie, else Plex's own). */
internal fun trackParamsFor(base: TrackSelectionParameters, prefs: Prefs, item: PlexItem): TrackSelectionParameters {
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
    return base.buildUpon()
        .clearOverrides() // a track picked in the previous episode must not carry over
        .setPreferredAudioLanguage(audioLang)
        .setPreferredTextLanguage(subLang)
        .setSelectUndeterminedTextLanguage(subsOn)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subsOn)
        .build()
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
    ): AudioTrack {
        val track = base.getAudioTrack(config, audioAttributes, audioSessionId, context)
        if (Build.VERSION.SDK_INT >= 31 && !Util.isEncodingLinearPcm(config.encoding)) {
            try {
                val actual = track.setStartThresholdInFrames(minOf(config.bufferSize, PASSTHROUGH_START_BYTES))
                Log.i(TAG, "audio start threshold $actual/${config.bufferSize} enc=${config.encoding}")
            } catch (e: Exception) {
                Log.w(TAG, "audio start threshold not set", e) // the track still plays, just starts later
            }
        }
        return track
    }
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
 */
class PlayEngine(private val app: Context, private val prefs: Prefs, val tunneling: Boolean) {
    /** Bytes received from the network, for the player's readout; shared because a preloaded source keeps its data source. */
    val rate = RateMeter()

    private val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

    @Volatile private var target = PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
    private var preloadSelector: DefaultTrackSelector? = null
    private var buildingManager = false

    private val builder: DefaultPreloadManager.Builder
    private val manager: DefaultPreloadManager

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
            // Media3's own sink (same two flags), with passthrough tracks that start early: see QuickStartAudioTracks.
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                    .setAudioTrackProvider(QuickStartAudioTracks())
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
            .setTargetBufferBytes(targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        builder = DefaultPreloadManager.Builder(app, TargetPreloadStatusControl<Int, PreloadStatus> { target })
            .setRenderersFactory(renderers)
            .setLoadControl(loadControl)
            // Direct-play files come through several parallel range requests (much
            // faster on lossy Wi-Fi); everything else (HLS, subtitles) uses the default.
            .setDataSourceFactory(PlexDataSourceFactory(app, rate))
            .setTrackSelectorFactory { c ->
                DefaultTrackSelector(c).apply {
                    // Tunneled playback hands frames straight to the TV's video pipeline: the panel
                    // paces 23.976p itself (no 3:2 judder from the UI's 60 Hz clock) and CPU/GPU stay free.
                    parameters = buildUponParameters().setTunnelingEnabled(tunneling).build()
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
        preloadSelector?.let { s -> s.setParameters(trackParamsFor(s.parameters, prefs, item)) }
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

/** Parallel ranged reads for Plex direct-play files, OkHttp for everything else (HLS, subtitles). */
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
