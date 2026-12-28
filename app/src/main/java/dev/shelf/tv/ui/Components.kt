@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.shelf.tv.ui

import androidx.compose.animation.core.animateFloatAsState
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.core.animate
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.imageLoader
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusGroup
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import dev.shelf.tv.apps.TvApp
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.isCatalog
import kotlinx.coroutines.delay
import java.util.Date

// ---------------------------------------------------------------- tokens

object Tok {
    val Bg = Color(0xFF000000)
    val Text = Color(0xFFFFFFFF)
    val Text2 = Color(0xFFB4B4BA)
    val Text3 = Color(0x80FFFFFF)
    val Card = Color(0xFF1C1C1E)
    val Pill = Color(0x26FFFFFF)
    val Accent = Color(0xFFE5A00D) // Plex amber, used sparingly for progress
    val Edge = 56.dp
    val Radius = 14.dp
    val CardShape = RoundedCornerShape(Radius)
}

// ---------------------------------------------------------------- backdrop

private const val FADE_MS = 500
private const val MAX_LAYERS = 3

/** What the debounced backdrop wants to show: the art url and the tiny url its scrim colour comes from. */
private data class BackdropArt(val url: String?, val tintUrl: String?)

/** One decoded art image; [image] null = plain black. [alpha] is frozen when a newer fade interrupts this one. */
private class ArtLayer(val image: ImageBitmap?, val alpha: Float = 1f)

/**
 * Everything the backdrop draws, held so the draw phase is the only reader: art layers and the
 * scrim change without recomposing, and each fade runs as one explicit float (no offscreen layer).
 * All writes happen on the main thread and never suspend between related fields.
 */
@Stable
private class BackdropStage(dim: Float) {
    /** What the stage last committed; null until the first art arrives. */
    var shown: BackdropArt? = null
    var tint: Color = Color.Black
    var dim: Float = dim

    /** Older layers still visible under [top] while it fades in (empty once settled). */
    var base by mutableStateOf<List<ArtLayer>>(emptyList())
    var top by mutableStateOf<ArtLayer?>(null)
    var artP by mutableFloatStateOf(1f)

    var scrim by mutableStateOf(scrimBitmap(Color.Black, dim))
    var scrimFrom by mutableStateOf(scrim)
    var scrimP by mutableFloatStateOf(1f)

    private var artJob: Job? = null
    private var scrimJob: Job? = null

    /** New art and its scrim start fading on the same frame. */
    fun show(scope: CoroutineScope, art: ArtLayer, scrim: ImageBitmap, tint: Color, dim: Float) {
        this.tint = tint; this.dim = dim
        fadeArt(scope, art)
        fadeScrim(scope, scrim)
    }

    fun fadeArt(scope: CoroutineScope, next: ArtLayer) {
        artJob?.cancel()
        // Fold the fade in flight into the layers below: an interrupted fade continues from what
        // is on screen instead of snapping.
        top?.let { t ->
            val p = artP
            val kept = if (p >= 1f) listOf(ArtLayer(t.image)) else base + ArtLayer(t.image, p)
            base = if (kept.size > MAX_LAYERS) kept.drop(1).let { listOf(ArtLayer(it[0].image)) + it.drop(1) } else kept
        }
        top = next
        artP = 0f
        artJob = scope.launch {
            animate(0f, 1f, animationSpec = tween(FADE_MS, easing = Glide)) { v, _ -> artP = v }
            base = emptyList()
        }
    }

    fun fadeScrim(scope: CoroutineScope, next: ImageBitmap) {
        scrimJob?.cancel()
        scrimFrom = scrim
        scrim = next
        scrimP = 0f
        scrimJob = scope.launch {
            animate(0f, 1f, animationSpec = tween(FADE_MS, easing = Glide)) { v, _ -> scrimP = v }
        }
    }
}

/**
 * Full-screen art that slowly follows focus, with Apple-TV-style scrims tinted by the
 * artwork's own colour, and an optional muted trailer fading in on top of the still.
 *
 * A new image is decoded in memory at screen size first and only then cross-faded in, together
 * with its scrim colour, so the screen never dips to black while art loads.
 * [tintUrl]: a tiny transcode of the same artwork (e.g. 64×36) used only to pick the scrim colour,
 * so the colour never costs a second full-size download. Null = derive from [url].
 *
 * [full]: the trailer is being watched (Screen.Trailer). The scrims fade out and the same player for the same URL goes on,
 * now with sound: no second decoder, no black gap.
 */
@Composable
fun Backdrop(
    url: String?,
    dim: Float = 0f,
    trailer: String? = null,
    tintUrl: String? = null,
    full: TrailerShow? = null,
    onTrailerEnded: () -> Unit = {},
    onTrailerError: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val stage = remember { BackdropStage(dim) }
    val latestTint by rememberUpdatedState(tintUrl)

    // Debounce so fast scrolling doesn't thrash image loads.
    var shown by remember { mutableStateOf(BackdropArt(url, tintUrl)) }
    LaunchedEffect(url) { delay(220); shown = BackdropArt(url, latestTint) }

    LaunchedEffect(shown, dim) {
        if (shown != stage.shown) {
            val u = shown.url
            if (u == null) {
                if (stage.top != null) stage.fadeArt(scope, ArtLayer(null))
                stage.shown = shown
                return@LaunchedEffect
            }
            val (art, tint) = coroutineScope {
                val tinted = shown.tintUrl?.let { t -> async { loadTint(ctx, t) } }
                val art = loadArt(ctx, u) ?: return@coroutineScope null to null
                // Without a tiny transcode the art is on disk by now, so this is a small local decode.
                art to (if (tinted != null) tinted.await() else loadTint(ctx, u))
            }
            if (art == null) return@LaunchedEffect // keep what is on screen: never dip on a failed load
            val c = tint ?: stage.tint
            val scrim = withContext(Dispatchers.Default) { scrimBitmap(c, dim) }
            stage.show(scope, ArtLayer(art), scrim, c, dim)
            if (dim == 0f) ArtCovers.put(u, ArtCover(art, scrim))
            stage.shown = shown
        } else if (dim != stage.dim) {
            val scrim = withContext(Dispatchers.Default) { scrimBitmap(stage.tint, dim) }
            stage.dim = dim
            stage.fadeScrim(scope, scrim)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().drawBehind {
                val p = stage.artP
                if (p < 1f) stage.base.forEach { drawArt(it.image, it.alpha) }
                stage.top?.let { drawArt(it.image, p) }
            }
        )
        if (trailer != null) androidx.compose.runtime.key(trailer, full?.attempt ?: 0) {
            TrailerVideo(trailer, Modifier.fillMaxSize(), still = { stage.top?.image }, full, onTrailerEnded, onTrailerError)
        }
        // Both scrims baked into one tiny bitmap and stretched: a single full-screen draw
        // instead of two gradient fills (fill-rate is the bottleneck on this TV's GPU).
        // Built once per colour; the old one dissolves into the new one in the draw phase only
        // (no per-frame bitmap rebuild, no recomposition, no offscreen layer).
        val watched = animateFloatAsState(if (full != null) 1f else 0f, tween(FADE_MS), label = "scrimAway")
        Box(
            Modifier.fillMaxSize().drawBehind {
                val dst = IntSize(size.width.toInt(), size.height.toInt())
                val p = stage.scrimP
                val there = 1f - watched.value
                if (there <= 0f) return@drawBehind
                // The old scrim lingers (1 - p^4) so the combined darkness stays level and nothing pops at the end.
                if (p < 1f) drawImage(stage.scrimFrom, dstSize = dst, alpha = (1f - p * p * p * p) * there, filterQuality = FilterQuality.Low)
                drawImage(stage.scrim, dstSize = dst, alpha = p * there, filterQuality = FilterQuality.Low)
            }
        )
    }
}

/** A decoded backdrop with its baked scrim (no extra dim): the picture Backdrop shows, drawn as one unit. */
@Stable
class ArtCover(val art: ImageBitmap, val scrim: ImageBitmap)

/**
 * The last few covers Backdrop showed, by art url. The play transition starts from the very picture
 * the title already has behind Home or Detail, so it is on screen in its first frame.
 */
private object ArtCovers {
    private val recent = android.util.LruCache<String, ArtCover>(3)
    fun peek(url: String): ArtCover? = recent.get(url)
    fun put(url: String, cover: ArtCover) { recent.put(url, cover) }
}

/** Same art and scrim as Backdrop (without its dim). Instant when Backdrop already showed [url]; otherwise loaded, null until then. */
@Composable
fun rememberArtCover(url: String?, tintUrl: String?): ArtCover? {
    val ctx = LocalContext.current
    var cover by remember(url) { mutableStateOf(url?.let { ArtCovers.peek(it) }) }
    LaunchedEffect(url) {
        if (url != null && cover == null) cover = loadArtCover(ctx, url, tintUrl)
    }
    return cover
}

private suspend fun loadArtCover(ctx: Context, url: String, tintUrl: String?): ArtCover? = coroutineScope {
    val tinted = async { loadTint(ctx, tintUrl ?: url) }
    val art = loadArt(ctx, url) ?: return@coroutineScope null
    val scrim = withContext(Dispatchers.Default) { scrimBitmap(tinted.await() ?: Color.Black, 0f) }
    ArtCover(art, scrim).also { ArtCovers.put(url, it) }
}

/** The cover at [alpha]: two plain draws (art, scrim), no offscreen layer. */
fun DrawScope.drawArtCover(cover: ArtCover, alpha: Float) {
    drawCropped(cover.art, alpha)
    drawImage(
        cover.scrim, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
        alpha = alpha, filterQuality = FilterQuality.Low,
    )
}

private fun DrawScope.drawArt(image: ImageBitmap?, alpha: Float) {
    if (alpha <= 0f) return
    if (image == null) drawRect(Color.Black, alpha = alpha) else drawCropped(image, alpha)
}

/** ContentScale.Crop with Alignment.TopEnd, drawn straight from the bitmap (no layer, no extra node). */
private fun DrawScope.drawCropped(image: ImageBitmap, alpha: Float) {
    val iw = image.width; val ih = image.height
    val scale = maxOf(size.width / iw, size.height / ih)
    val sw = (size.width / scale).roundToInt().coerceIn(1, iw)
    val sh = (size.height / scale).roundToInt().coerceIn(1, ih)
    drawImage(
        image,
        srcOffset = IntOffset(iw - sw, 0),
        srcSize = IntSize(sw, sh),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        alpha = alpha,
        filterQuality = FilterQuality.Low,
    )
}

/** Art decoded at screen size into memory (hardware bitmap, already a GPU texture); null on failure. */
private suspend fun loadArt(ctx: Context, url: String): ImageBitmap? {
    val dm = ctx.resources.displayMetrics
    val req = ImageRequest.Builder(ctx).data(url).size(dm.widthPixels, dm.heightPixels).build()
    return ((ctx.imageLoader.execute(req) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap?.asImageBitmap()
}

/** Scrim colour from a tiny software decode (the visible image stays a GPU bitmap); null on failure. */
private suspend fun loadTint(ctx: Context, url: String): Color? {
    val req = ImageRequest.Builder(ctx).data(url).size(48, 27).allowHardware(false).build()
    val bmp = ((ctx.imageLoader.execute(req) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return null
    return withContext(Dispatchers.Default) { artworkTint(bmp) }
}

/** 96×54 premultiplied scrim: left-to-right and top-to-bottom darkening, tinted by the art. */
private fun scrimBitmap(tint: Color, dim: Float): ImageBitmap {
    val w = 96; val h = 54
    val left = lerp(Color.Black, tint, 0.25f)
    val floor = lerp(Color.Black, tint, 0.22f)
    fun ramp(x: Float, stops: List<Pair<Float, Float>>): Float {
        if (x <= stops.first().first) return stops.first().second
        for (i in 1 until stops.size) {
            val (x1, a1) = stops[i]; val (x0, a0) = stops[i - 1]
            if (x <= x1) return a0 + (a1 - a0) * ((x - x0) / (x1 - x0))
        }
        return stops.last().second
    }
    val hStops = listOf(0f to 0.92f, 0.45f to 0.55f, 0.8f to 0f, 1f to 0f)
    val vStops = listOf(0f to 0.35f, 0.18f to 0f, 0.5f to 0.35f, 0.72f to 0.92f, 1f to 1f)
    val px = IntArray(w * h)
    for (y in 0 until h) {
        val va = ramp(y / (h - 1f), vStops)
        val vTop = y < h * 0.18f // the top band darkens with plain black (behind the clock/tabs)
        for (x in 0 until w) {
            val ha = ramp(x / (w - 1f), hStops)
            // "over" compositing of: horizontal(left colour) then vertical(floor colour) then dim(black)
            var r = 0f; var g = 0f; var b = 0f; var a = 0f
            fun over(c: Color, ca: Float) {
                r = c.red * ca + r * (1 - ca); g = c.green * ca + g * (1 - ca); b = c.blue * ca + b * (1 - ca); a = ca + a * (1 - ca)
            }
            over(left, ha)
            over(if (vTop) Color.Black else floor, va)
            if (dim > 0f) over(Color.Black, dim)
            val ai = (a * 255).toInt().coerceIn(0, 255)
            val un = if (a > 0f) 1f / a else 0f // ARGB_8888 pixels are stored un-premultiplied
            px[y * w + x] = (ai shl 24) or ((r * un * 255).toInt().coerceIn(0, 255) shl 16) or
                ((g * un * 255).toInt().coerceIn(0, 255) shl 8) or (b * un * 255).toInt().coerceIn(0, 255)
        }
    }
    return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** A deep, desaturated version of the artwork's dominant colour, safe under white text. */
private fun artworkTint(bmp: android.graphics.Bitmap): Color {
    val small = android.graphics.Bitmap.createScaledBitmap(bmp, 48, 27, true)
    val p = androidx.palette.graphics.Palette.from(small).maximumColorCount(12).generate()
    val rgb = (p.darkVibrantSwatch ?: p.darkMutedSwatch ?: p.mutedSwatch ?: p.dominantSwatch)?.rgb
        ?: return Color.Black
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(rgb, hsv)
    hsv[1] = hsv[1].coerceAtMost(0.7f)
    hsv[2] = hsv[2].coerceIn(0.18f, 0.32f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/** A muted run longer than this starts again from the beginning when the trailer is opened. */
private const val TRAILER_KEEPS_MS = 4_000L

/**
 * Looping-free background video, muted unless [full] (the trailer is being watched: sound with audio focus, the whole
 * picture, the screen kept on). PlayerView's SurfaceView ignores Compose alpha, so the fade is a still ([still], the art
 * underneath) drawn above the video: opaque until the first frame renders, then dissolving away; it comes back when the
 * trailer ends.
 */
@Composable
fun TrailerVideo(
    url: String,
    modifier: Modifier = Modifier,
    still: (() -> ImageBitmap?)? = null,
    full: TrailerShow? = null,
    onEnded: () -> Unit = {},
    onError: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var playing by remember(url) { mutableStateOf(false) }
    val reveal = animateFloatAsState(if (playing) 1f else 0f, tween(1200), label = "trailerReveal")
    val watching by rememberUpdatedState(full)
    val ended by rememberUpdatedState(onEnded)
    val failed by rememberUpdatedState(onError)
    val player = remember(url) {
        androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            // debug.shelf.noaudio (DebugProps): muted is not enough for a silent test, no audio output is opened at all.
            if (dev.shelf.tv.data.DebugProps.noAudio) {
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build()
            }
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF
            setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
            addListener(object : androidx.media3.common.Player.Listener {
                private var rendered = false
                override fun onRenderedFirstFrame() { rendered = true; playing = true }
                override fun onPlaybackStateChanged(state: Int) {
                    // Started again from its end (opened as the muted run finished): the picture comes back over the still.
                    if (state == androidx.media3.common.Player.STATE_READY && rendered) playing = true
                    if (state == androidx.media3.common.Player.STATE_ENDED) {
                        playing = false
                        if (watching != null) ended()
                    }
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    android.util.Log.w("Shelf", "trailer: ${error.errorCodeName}")
                    if (watching != null) failed()
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    // Something else took the sound (a call, the assistant): shown as paused, OK goes on.
                    if (reason == androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) watching?.paused = true
                }
            })
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose {
            // This runs on a D-pad press / Play / app launch, and release() blocks the main thread
            // up to 500 ms: stop() hands the teardown to the playback thread, release() follows later.
            player.volume = 0f
            player.stop()
            Handler(Looper.getMainLooper()).postDelayed({ player.release() }, 1500)
        }
    }
    // Standby, HOME, another app: silent at once, whether or not this is recomposed before it stops.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        player.volume = 0f
        player.pause()
    }
    LaunchedEffect(player, full != null) {
        if (full == null) {
            player.volume = 0f
            return@LaunchedEffect
        }
        if (player.playerError != null) { failed(); return@LaunchedEffect } // it had failed while muted, unnoticed
        if (player.playbackState == androidx.media3.common.Player.STATE_ENDED || player.currentPosition > TRAILER_KEEPS_MS) player.seekTo(0)
        player.setAudioAttributes(
            androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true, // the trailer takes audio focus
        )
        player.playWhenReady = !full.paused
        launch { animate(0f, 1f, animationSpec = tween(600)) { v, _ -> player.volume = v } }
        while (true) {
            val length = player.duration
            watching?.progress = if (length > 0) (player.currentPosition.toFloat() / length).coerceIn(0f, 1f) else 0f
            delay(250)
        }
    }
    LaunchedEffect(player, full?.paused) {
        val paused = full?.paused ?: return@LaunchedEffect
        player.playWhenReady = !paused
    }
    Box(if (full != null) modifier.background(Color.Black) else modifier) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c ->
                androidx.media3.ui.PlayerView(c).apply {
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    this.player = player
                }
            },
            update = { view ->
                view.resizeMode = if (full != null) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                view.keepScreenOn = full != null && !full.paused // a still picture must not keep an OLED awake
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (still != null) {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    val a = 1f - reveal.value
                    if (a > 0f) still()?.let { drawCropped(it, a) }
                }
            )
        }
    }
}

// ---------------------------------------------------------------- top bar

@Composable
fun TopBar(
    tabs: List<String>,
    /** The tab that is open. Its pill is where the focus comes in, and it stays open while the focus only passes over the others. */
    selected: Int,
    onSelect: (Int) -> Unit,
    onSettings: () -> Unit,
    memory: FocusMemory,
    onSearch: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = Tok.Edge, end = Tok.Edge, top = 28.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Clock(Modifier.width(120.dp))
        Spacer(Modifier.weight(1f))
        // Focus always comes in on the tab that is open. A restorer brings back the pill it last left, and a pill opens its
        // tab by keeping the focus: after HOME, Up from the rows (or a tile that went while it had focus) opened that other tab.
        val pills = remember(tabs.size) { List(tabs.size) { FocusRequester() } }
        // The pill with the focus, read in the effect only: walking over the pills recomposes nothing here.
        val on = remember { mutableStateOf<Int?>(null) }
        val open by rememberUpdatedState(selected)
        val select by rememberUpdatedState(onSelect)
        LaunchedEffect(Unit) {
            androidx.compose.runtime.snapshotFlow { on.value }.collectLatest { pill ->
                if (pill == null) return@collectLatest
                delay(TAB_REST_MS)
                val tab = tabOpened(open, pill, TAB_REST_MS, entered = false)
                if (tab != open) select(tab)
            }
        }
        Row(
            Modifier
                .focusProperties { onEnter = { pills.getOrNull(selected)?.let { r -> val _ = runCatching { r.requestFocus() } } } }
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEachIndexed { i, label ->
                Pill(
                    text = label,
                    selected = i == selected,
                    modifier = Modifier
                        .remembersFocus(tabTile(i), memory)
                        .focusRequester(pills[i])
                        .onFocusChanged { if (it.isFocused) on.value = i else if (on.value == i) on.value = null },
                    onClick = { onSelect(tabOpened(selected, i, 0, entered = true)) },
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.width(120.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            if (onSearch != null) IconCircle(Icons.Filled.Search, "Search", Modifier.remembersFocus("search", memory), onSearch)
            Surface(
                onClick = onSettings,
                modifier = Modifier.size(40.dp).remembersFocus("settings", memory),
                shape = ClickableSurfaceDefaults.shape(CircleShape),
                colors = ClickableSurfaceDefaults.colors(
                    containerColor = Color.Transparent,
                    contentColor = Tok.Text2,
                    focusedContainerColor = Color.White,
                    focusedContentColor = Color.Black,
                ),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f, pressedScale = 0.96f),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Settings, contentDescription = "Settings", modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

@Composable
private fun IconCircle(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(40.dp),
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = Tok.Text2,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f, pressedScale = 0.96f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
fun Pill(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Tok.Pill else Color.Transparent,
            contentColor = if (selected) Tok.Text else Tok.Text2,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f, pressedScale = 0.96f),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 9.dp),
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun Clock(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(clockText(ctx)) }
    // The system ticks exactly on each minute boundary; a time/zone change or coming back from
    // Settings (12/24-hour switch) refreshes it too.
    DisposableEffect(ctx) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { now = clockText(c) }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ctx.registerReceiver(receiver, filter)
        onDispose { ctx.unregisterReceiver(receiver) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { now = clockText(ctx) }
    Text(now, modifier = modifier, color = Tok.Text, fontSize = 22.sp, fontWeight = FontWeight.Medium)
}

/** Current time in the system's 12/24-hour style and locale. */
fun clockText(context: Context): String =
    android.text.format.DateFormat.getTimeFormat(context).format(Date())

// ---------------------------------------------------------------- rows

@Composable
fun ShelfRow(
    title: String,
    state: LazyListState,
    memory: FocusMemory,
    /** The focus keys of the row's tiles in their order: how it learns that they changed. */
    tiles: List<String>,
    modifier: Modifier = Modifier,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    // Not focusRestorer: once the row scrolls off Home (its item leaves composition) it comes back
    // restoring a stale tile. The key is saveable, so it survives that.
    val rowFocus = rememberRowFocus()
    // A lazy row holds on to the tile it showed first: what arrives in front would stay off the left edge. Saveable: the list
    // may change while the row is scrolled off Home. Before the layout, so the first frame is right already.
    val first = tiles.firstOrNull()
    val firstSeen = androidx.compose.runtime.saveable.rememberSaveable { arrayOf(first) }
    if (firstSeen[0] != first) {
        val was = firstSeen[0]
        firstSeen[0] = first
        // Read without observing: a scroll must not recompose the row.
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            val atStart = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
            if (rowGoesToStart(was, first, atStart, memory.place(Screen.Home.toString()))) state.requestScrollToItem(0)
        }
    }
    // The tile the person is on may have moved to another slot (Up Next in a new order, an app being moved): the row goes with it.
    val tilesSeen = remember { arrayOf(tiles) }
    LaunchedEffect(tiles) {
        if (tilesSeen[0] == tiles) return@LaunchedEffect
        tilesSeen[0] = tiles
        memory.place(Screen.Home.toString())?.let { state.keepInView(it, tiles.indexOf(it)) }
    }
    Column(modifier.padding(bottom = 26.dp)) {
        Text(
            title,
            modifier = Modifier.padding(start = Tok.Edge, bottom = 10.dp),
            color = Tok.Text2,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides EdgeGlide,
            LocalRowFocus provides rowFocus,
        ) {
            LazyRow(
                state = state,
                modifier = Modifier.restoresRowFocus(rowFocus),
                contentPadding = PaddingValues(horizontal = Tok.Edge, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                content = content,
            )
        }
    }
}

private val progressScrim = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f)))

private val focusBorder = Border(BorderStroke(2.dp, Color.White.copy(alpha = 0.9f)), inset = 0.dp, shape = Tok.CardShape)

@Composable
private fun cardColors() = CardDefaults.colors(containerColor = Tok.Card, focusedContainerColor = Tok.Card)

/** 16:9 "Up Next" card with progress, title underneath. */
@Composable
fun ContinueCard(
    item: PlexItem,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    /** For the card as a whole (the lazy item's root): animateItem only works there, not on the inner Card [modifier] reaches. */
    itemModifier: Modifier = Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    /** A mark at the top corner. */
    badge: String? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val tilt = rememberTilt(focused)
    Column(itemModifier.width(300.dp)) {
        Card(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier
                .width(300.dp)
                .height(169.dp)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() },
            shape = CardDefaults.shape(Tok.CardShape),
            colors = cardColors(),
            scale = CardDefaults.scale(focusedScale = 1.05f, pressedScale = 0.95f),
            border = CardDefaults.border(focusedBorder = focusBorder),
        ) {
            Box(Modifier.fillMaxSize().sheen(tilt)) {
                AsyncImage(
                    model = imageUrl,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (item.progress > 0f) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(48.dp)
                            .background(progressScrim)
                    )
                    ProgressBar(
                        item.progress,
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
                if (badge != null) Badge(badge, Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            item.headline,
            color = if (focused) Tok.Text else Tok.Text2,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOfNotNull(item.episodeLabel, if (item.isEpisode) item.title else remaining(item)).joinToString("  ·  "),
            color = Tok.Text3,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 2:3 poster card used for movies and shows. */
@Composable
fun PosterCard(
    item: PlexItem,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    width: Dp? = 150.dp,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    /** A mark of the caller's own at the top corner, in place of the unwatched count and watched tick. */
    badge: String? = null,
    /** The watched tick; a title that is not in the library has the account's own (WatchlistStore.watchedOnline). */
    watched: Boolean = item.watched,
) {
    val sized = if (width != null) Modifier.width(width).height(width * 1.5f)
    else Modifier.fillMaxWidth().aspectRatio(2f / 3f)
    var focused by remember { mutableStateOf(false) }
    var failed by remember(imageUrl) { mutableStateOf(false) }
    val tilt = rememberTilt(focused)
    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier
            .then(sized)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() },
        shape = CardDefaults.shape(Tok.CardShape),
        colors = cardColors(),
        scale = CardDefaults.scale(focusedScale = 1.06f, pressedScale = 0.95f),
        border = CardDefaults.border(focusedBorder = focusBorder),
    ) {
        Box(Modifier.fillMaxSize().sheen(tilt)) {
            // Title stands in for the art only when there is none (or it failed to load).
            if (imageUrl == null || failed) {
                Text(
                    item.title,
                    modifier = Modifier.align(Alignment.Center).padding(12.dp),
                    color = Tok.Text3,
                    fontSize = 14.sp,
                )
            }
            AsyncImage(
                model = imageUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
            when {
                badge != null -> Badge(badge, Modifier.align(Alignment.TopEnd).padding(8.dp))
                item.isShow && item.unwatchedCount > 0 -> Badge(
                    item.unwatchedCount.toString(),
                    Modifier.align(Alignment.TopEnd).padding(8.dp),
                )
                watched -> WatchedMark(Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
            if (item.progress > 0f) {
                ProgressBar(item.progress, Modifier.align(Alignment.BottomCenter).padding(10.dp))
            }
        }
    }
}

/** What a tile of [item] says while the film is being deleted. Only that film's tile is drawn again for it. */
@Composable
fun deletingBadge(vm: ShelfViewModel, item: PlexItem): String? {
    val deleting by remember(vm, item.ratingKey) { derivedStateOf { vm.isDeleting(item) } }
    return if (deleting) "Deleting" else null
}

private val Scrim70 = Color.Black.copy(alpha = 0.7f)

@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .drawBehind { drawRoundRect(Scrim70, cornerRadius = CornerRadius(size.height / 2f)) }
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(text, color = Tok.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun WatchedMark(modifier: Modifier = Modifier) {
    Box(
        modifier.size(24.dp).drawBehind { drawCircle(Scrim70) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Check, contentDescription = "Watched", tint = Tok.Text, modifier = Modifier.size(16.dp))
    }
}

@Composable
fun ProgressBar(progress: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(4.dp)
            .drawBehind {
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(Color.White.copy(alpha = 0.3f), cornerRadius = r)
                drawRoundRect(Color.White, size = Size(size.width * progress.coerceIn(0.02f, 1f), size.height), cornerRadius = r)
            }
    )
}

// ---------------------------------------------------------------- apps

/**
 * App tile. Long-press enters "move mode" (tile wiggles): ←/→ reorder, OK or Back to finish.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AppTile(
    app: TvApp,
    modifier: Modifier = Modifier,
    /** For the tile as a whole (the lazy item's root): animateItem only works there, not on the inner Card [modifier] reaches. */
    itemModifier: Modifier = Modifier,
    moving: Boolean = false,
    checked: Boolean? = null,
    alwaysShowLabel: Boolean = false,
    /** Gets the tile's rect in window coordinates (null if it is not placed), worked out only now, at click time. */
    onClick: (Rect?) -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMove: ((Int) -> Unit)? = null,
    onMoveDone: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    var okArmed by remember { mutableStateOf(false) }
    val tilt = rememberTilt(focused && !moving)
    // Held as State and read in the layer block: the wiggle never recomposes the tile.
    val wiggle = if (moving) {
        val t = rememberInfiniteTransition(label = "wiggle")
        t.animateFloat(-1.4f, 1.4f, infiniteRepeatable(tween(130), RepeatMode.Reverse), label = "rot")
    } else null
    // Only the reference is kept per placement; the rect is computed on click.
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Column(itemModifier.width(200.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Card(
            onClick = {
                if (!moving) onClick(placed[0]?.takeIf { it.isAttached }?.let { Rect(it.positionInWindow(), it.size.toSize()) })
            },
            onLongClick = onLongClick,
            modifier = modifier
                .width(200.dp)
                .height(112.dp)
                .onPlaced { placed[0] = it }
                .then(if (wiggle != null) Modifier.graphicsLayer { rotationZ = wiggle.value } else Modifier)
                .onFocusChanged {
                    // The tile that is moved keeps the focus: once it has lost it (HOME, another screen) the move is over.
                    if (focused && !it.isFocused && moving) onMoveDone?.invoke()
                    focused = it.isFocused
                }
                .onPreviewKeyEvent { e ->
                    if (!moving) { okArmed = false; return@onPreviewKeyEvent false }
                    val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    if (e.type == KeyEventType.KeyUp) {
                        // The release of the long-press that started move mode must not end it.
                        if (ok && okArmed) { okArmed = false; onMoveDone?.invoke() }
                        return@onPreviewKeyEvent true
                    }
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                    when {
                        ok -> { if (e.nativeKeyEvent.repeatCount == 0) okArmed = true; true }
                        e.key == Key.DirectionLeft -> { onMove?.invoke(-1); true }
                        e.key == Key.DirectionRight -> { onMove?.invoke(1); true }
                        e.key == Key.Back || e.key == Key.Escape -> { onMoveDone?.invoke(); true }
                        else -> true
                    }
                },
            shape = CardDefaults.shape(Tok.CardShape),
            colors = cardColors(),
            scale = CardDefaults.scale(focusedScale = if (moving) 1.1f else 1.06f, pressedScale = 0.95f),
            border = CardDefaults.border(focusedBorder = focusBorder),
        ) {
            Box(Modifier.fillMaxSize().sheen(tilt)) {
                val banner = app.banner
                if (banner != null) {
                    Image(banner, app.label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.linearGradient(listOf(Color(0xFF2C2C2E), Color(0xFF1C1C1E)))
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val icon = app.icon
                        if (app.isInput) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (icon != null) Image(icon, null, Modifier.size(34.dp))
                                Spacer(Modifier.height(6.dp))
                                Text(app.label, color = Tok.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        } else if (icon != null) Image(icon, app.label, Modifier.size(56.dp))
                        else Text(app.label, color = Tok.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (checked != null) {
                    if (!checked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(26.dp)
                            .drawBehind { drawCircle(if (checked) Color.White else Color.Black.copy(alpha = 0.5f)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (checked) Icon(Icons.Filled.Check, null, tint = Color.Black, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            app.label,
            color = when {
                focused -> Tok.Text
                alwaysShowLabel -> Tok.Text2
                else -> Color.Transparent
            },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---------------------------------------------------------------- buttons

@Composable
fun ActionButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    /** The next press does the opposite (Add / Remove, Mark Watched / Unwatched): a double one counts once. */
    toggles: Boolean = false,
    onClick: () -> Unit,
) {
    val pressed = remember { longArrayOf(0L) }
    Surface(
        onClick = {
            val now = android.os.SystemClock.uptimeMillis()
            if (!toggles || now - pressed[0] >= DOUBLE_PRESS_MS) {
                pressed[0] = now
                onClick()
            }
        },
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (primary) Color.White.copy(alpha = 0.9f) else Tok.Pill,
            contentColor = if (primary) Color.Black else Tok.Text,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f, pressedScale = 0.96f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.White.copy(alpha = 0.2f), 14.dp)),
    ) {
        Row(
            Modifier.padding(horizontal = 26.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * False for a moment after [step] came on screen: the second half of the double OK that opened it must not press a button of
 * it that does something (a sign-in, a download).
 */
@Composable
fun rememberSettled(step: Any?): () -> Boolean {
    val since = remember(step) { android.os.SystemClock.uptimeMillis() }
    return { android.os.SystemClock.uptimeMillis() - since >= DOUBLE_PRESS_MS }
}

// ---------------------------------------------------------------- text helpers

fun remaining(item: PlexItem): String? {
    val d = item.duration ?: return null
    val o = item.viewOffset ?: 0L
    val mins = ((d - o) / 60_000).toInt()
    return when {
        o > 0 && mins <= 0 -> "Almost done"
        o > 0 -> "${formatMinutes(mins)} left"
        else -> formatMinutes((d / 60_000).toInt())
    }
}

/** What is asked before a show or a season is marked as a whole: it takes the place in the series with it. */
fun markAllQuestion(item: PlexItem, watched: Boolean): String {
    val n = item.leafCount ?: 0
    val which = when {
        n == 1 -> "the 1 episode"
        n > 1 -> "all $n episodes"
        else -> "every episode"
    } + if (item.isSeason) " of ${item.title}" else ""
    return "Mark $which as ${if (watched) "watched" else "unwatched"}?"
}

/** What is said before a sign-out: what goes from the TV, and what coming back takes. [downloads]: Seerr is signed in with the same account. */
fun signOutQuestion(jellyfin: Boolean, downloads: Boolean): String =
    if (jellyfin) "Home is emptied. Signing in again takes the Jellyfin app on a phone or computer, or your password."
    else "Home and the Watchlist are emptied" + (if (downloads) ", and Downloads disconnected" else "") + ". Signing in again takes a phone or computer."

fun formatMinutes(mins: Int): String = when {
    mins >= 60 && mins % 60 == 0 -> "${mins / 60} h"
    mins >= 60 -> "${mins / 60} h ${mins % 60} min"
    else -> "$mins min"
}

/** [watched]: said in words, for a title without the library's own marks. */
fun metaLine(item: PlexItem, watched: Boolean = false): String = listOfNotNull(
    // A title not out yet says when it is, not only its year.
    (if (item.isCatalog) releaseLine(item.originallyAvailableAt, java.time.LocalDate.now()) else null) ?: item.year?.toString(),
    item.contentRating?.takeIf { it.isNotBlank() },
    item.duration?.takeIf { !item.isShow }?.let { formatMinutes((it / 60_000).toInt()) },
    item.childCount?.takeIf { item.isShow }?.let { if (it == 1) "1 season" else "$it seasons" },
    item.genres.take(2).joinToString(", ") { it.tag }.takeIf { it.isNotBlank() },
    "Watched".takeIf { watched },
).joinToString("  ·  ")
