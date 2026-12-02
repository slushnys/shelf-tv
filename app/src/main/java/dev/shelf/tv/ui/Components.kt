@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.shelf.tv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRestorer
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
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

/**
 * Full-screen art that slowly follows focus, with Apple-TV-style scrims tinted by the
 * artwork's own colour, and an optional muted trailer fading in on top of the still.
 */
/**
 * [tintUrl]: a tiny transcode of the same artwork (e.g. 64×36) used only to pick the scrim colour,
 * so the colour never costs a second full-size download. Null = derive from [url].
 */
@Composable
fun Backdrop(url: String?, dim: Float = 0f, trailer: String? = null, tintUrl: String? = null) {
    // Debounce so fast scrolling doesn't thrash image loads.
    var shown by remember { mutableStateOf(url) }
    LaunchedEffect(url) { delay(220); shown = url }
    var tint by remember { mutableStateOf(Color.Black) }
    val ctx = LocalContext.current

    LaunchedEffect(shown) {
        val u = shown ?: return@LaunchedEffect
        // Tiny software decode just for the colour; the visible image stays a GPU bitmap.
        val req = ImageRequest.Builder(ctx).data(u).size(48, 27).allowHardware(false).build()
        val bmp = (coil.Coil.imageLoader(ctx).execute(req).drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        if (bmp != null) {
            val c = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { artworkTint(bmp) }
            tint = c
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Cached layer: the artwork is rasterised once and then just blitted each frame
        // (this TV's GPU can't afford to repaint full-screen layers on every focus move).
        Box(Modifier.fillMaxSize()) {
            Crossfade(targetState = shown, animationSpec = tween(450), label = "backdrop") { u ->
                if (u != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(ctx).data(u).crossfade(false).build(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopEnd,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        if (trailer != null) TrailerVideo(trailer, Modifier.fillMaxSize())
        // Both scrims baked into one tiny bitmap and stretched: a single full-screen draw
        // instead of two gradient fills (fill-rate is the bottleneck on this TV's GPU).
        // Built once per colour; the old one dissolves into the new one in the draw phase only
        // (no per-frame bitmap rebuild, no recomposition, no offscreen layer).
        val scrim = remember(tint, dim) { scrimBitmap(tint, dim) }
        val prev = remember { arrayOf(scrim) }
        val mix = remember { androidx.compose.animation.core.Animatable(1f) }
        var from by remember { mutableStateOf(scrim) }
        LaunchedEffect(scrim) {
            if (prev[0] === scrim) return@LaunchedEffect
            from = prev[0]; prev[0] = scrim
            mix.snapTo(0f)
            mix.animateTo(1f, tween(600))
        }
        Box(
            Modifier.fillMaxSize().drawBehind {
                val dst = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt())
                // Until the effect has started the dissolve, keep showing the old scrim (no 1-frame flash).
                val pending = prev[0] !== scrim
                val p = if (pending) 0f else mix.value
                if (p < 1f) drawImage(if (pending) prev[0] else from, dstSize = dst, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
                drawImage(scrim, dstSize = dst, alpha = if (p < 1f) p else 1f, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
            }
        )
    }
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

/** Muted, looping-free background video that fades in once the first frame renders. */
@Composable
fun TrailerVideo(url: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var visible by remember(url) { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(1200), label = "trailerAlpha")
    val player = remember(url) {
        androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF
            setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onRenderedFirstFrame() { visible = true }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == androidx.media3.common.Player.STATE_ENDED) visible = false
                }
            })
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c ->
            androidx.media3.ui.PlayerView(c).apply {
                useController = false
                resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                this.player = player
            }
        },
        modifier = modifier.graphicsLayer { this.alpha = alpha },
    )
}

// ---------------------------------------------------------------- top bar

@Composable
fun TopBar(
    tabs: List<String>,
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
        Row(
            Modifier.focusRestorer().focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEachIndexed { i, label ->
                Pill(
                    text = label,
                    selected = i == selected,
                    modifier = Modifier
                        .remembersFocus("tab$i", memory)
                        .onFocusChanged { if (it.isFocused && i != selected) onSelect(i) },
                    onClick = { onSelect(i) },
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
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var now by remember { mutableStateOf(fmt.format(Date())) }
    LaunchedEffect(Unit) {
        while (true) { now = fmt.format(Date()); delay(5_000) }
    }
    Text(now, modifier = modifier, color = Tok.Text, fontSize = 22.sp, fontWeight = FontWeight.Medium)
}

// ---------------------------------------------------------------- rows

@Composable
fun ShelfRow(
    title: String,
    state: LazyListState,
    modifier: Modifier = Modifier,
    restoreFocus: Boolean = true,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(modifier.padding(bottom = 26.dp)) {
        Text(
            title,
            modifier = Modifier.padding(start = Tok.Edge, bottom = 10.dp),
            color = Tok.Text2,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides EdgeGlide
        ) {
            LazyRow(
                state = state,
                modifier = if (restoreFocus) Modifier.focusRestorer() else Modifier,
                contentPadding = PaddingValues(horizontal = Tok.Edge, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                content = content,
            )
        }
    }
}

private val focusBorder = Border(BorderStroke(2.dp, Color.White.copy(alpha = 0.9f)), inset = 0.dp, shape = Tok.CardShape)

@Composable
private fun cardColors() = CardDefaults.colors(containerColor = Tok.Card, focusedContainerColor = Tok.Card)

/** 16:9 "Up Next" card with progress, title underneath. */
@Composable
fun ContinueCard(
    item: PlexItem,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onLaunch: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val tilt = rememberTilt(focused)
    val bounds = remember { arrayOfNulls<androidx.compose.ui.geometry.Rect>(1) }
    Column(Modifier.width(300.dp)) {
        Card(
            onClick = { bounds[0]?.let { b -> onLaunch?.invoke(b) }; onClick() },
            onLongClick = onLongClick,
            modifier = modifier
                .width(300.dp)
                .height(169.dp)
                .onGloballyPositioned { c -> bounds[0] = c.boundsInRoot() }
                .tilt(tilt)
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
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                    )
                    ProgressBar(
                        item.progress,
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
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
    onLaunch: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
) {
    val bounds = remember { arrayOfNulls<androidx.compose.ui.geometry.Rect>(1) }
    val sized = if (width != null) Modifier.width(width).height(width * 1.5f)
    else Modifier.fillMaxWidth().aspectRatio(2f / 3f)
    var focused by remember { mutableStateOf(false) }
    val tilt = rememberTilt(focused)
    Card(
        onClick = { bounds[0]?.let { b -> onLaunch?.invoke(b) }; onClick() },
        onLongClick = onLongClick,
        modifier = modifier
            .then(sized)
            .onGloballyPositioned { c -> bounds[0] = c.boundsInRoot() }
            .tilt(tilt)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() },
        shape = CardDefaults.shape(Tok.CardShape),
        colors = cardColors(),
        scale = CardDefaults.scale(focusedScale = 1.06f, pressedScale = 0.95f),
        border = CardDefaults.border(focusedBorder = focusBorder),
    ) {
        Box(Modifier.fillMaxSize().sheen(tilt)) {
            Text(
                item.title,
                modifier = Modifier.align(Alignment.Center).padding(12.dp),
                color = Tok.Text3,
                fontSize = 14.sp,
            )
            AsyncImage(
                model = imageUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            when {
                item.isShow && item.unwatchedCount > 0 -> Badge(
                    item.unwatchedCount.toString(),
                    Modifier.align(Alignment.TopEnd).padding(8.dp),
                )
                item.watched -> WatchedMark(Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
            if (item.progress > 0f) {
                ProgressBar(item.progress, Modifier.align(Alignment.BottomCenter).padding(10.dp))
            }
        }
    }
}

@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.7f))
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(text, color = Tok.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun WatchedMark(modifier: Modifier = Modifier) {
    Box(
        modifier.size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.7f)),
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
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.3f))
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress.coerceIn(0.02f, 1f))
                .clip(RoundedCornerShape(50))
                .background(Color.White)
        )
    }
}

// ---------------------------------------------------------------- apps

private val bannerCache = HashMap<String, ImageBitmap?>()

@Composable
private fun bannerFor(app: TvApp): ImageBitmap? = remember(app.packageName) {
    bannerCache.getOrPut(app.packageName) {
        runCatching { app.banner?.toBitmap(480, 270)?.asImageBitmap() }.getOrNull()
    }
}

@Composable
private fun iconFor(app: TvApp): ImageBitmap? = remember(app.packageName + "#icon") {
    bannerCache.getOrPut(app.packageName + "#icon") {
        runCatching { app.icon?.toBitmap(192, 192)?.asImageBitmap() }.getOrNull()
    }
}

/**
 * App tile. Long-press enters "move mode" (tile wiggles): ←/→ reorder, OK or Back to finish.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AppTile(
    app: TvApp,
    modifier: Modifier = Modifier,
    moving: Boolean = false,
    checked: Boolean? = null,
    alwaysShowLabel: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMove: ((Int) -> Unit)? = null,
    onMoveDone: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    var okArmed by remember { mutableStateOf(false) }
    val tilt = rememberTilt(focused && !moving)
    val wiggle = if (moving) {
        val t = rememberInfiniteTransition(label = "wiggle")
        t.animateFloat(-1.4f, 1.4f, infiniteRepeatable(tween(130), RepeatMode.Reverse), label = "rot").value
    } else 0f
    Column(Modifier.width(200.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Card(
            onClick = { if (!moving) onClick() },
            onLongClick = onLongClick,
            modifier = modifier
                .width(200.dp)
                .height(112.dp)
                .rotate(wiggle)
                .tilt(tilt)
                .onFocusChanged { focused = it.isFocused }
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
                val banner = bannerFor(app)
                if (banner != null) {
                    Image(banner, app.label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.linearGradient(listOf(Color(0xFF2C2C2E), Color(0xFF1C1C1E)))
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val icon = iconFor(app)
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
                            .clip(CircleShape)
                            .background(if (checked) Color.White else Color.Black.copy(alpha = 0.5f)),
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
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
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

fun formatMinutes(mins: Int): String = when {
    mins >= 60 && mins % 60 == 0 -> "${mins / 60} h"
    mins >= 60 -> "${mins / 60} h ${mins % 60} min"
    else -> "$mins min"
}

fun metaLine(item: PlexItem): String = listOfNotNull(
    item.year?.toString(),
    item.contentRating?.takeIf { it.isNotBlank() },
    item.duration?.takeIf { !item.isShow }?.let { formatMinutes((it / 60_000).toInt()) },
    item.childCount?.takeIf { item.isShow }?.let { if (it == 1) "1 season" else "$it seasons" },
    item.genres.take(2).joinToString(", ") { it.tag }.takeIf { it.isNotBlank() },
).joinToString("  ·  ")
