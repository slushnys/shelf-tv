@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.shelf.tv.ui

import dev.shelf.tv.server.ServerKind
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import dev.shelf.tv.plex.PlexItem
import kotlinx.coroutines.flow.collectLatest

val TABS = listOf("Home", "Movies", "TV Shows")
/** Same on every tab so the title sits at the same spot when you switch. */
val HERO_HEIGHT = 270.dp
val TOP_BAR_HEIGHT = 80.dp
/** Hero text starts this far below the content top; the detail page matches it exactly. */
val HERO_TOP = 34.dp
val LIBRARY_HERO_HEIGHT = 228.dp

/** A title's logo in Home's header and on its page: the same on both, so the title does not move between them. */
val HERO_LOGO_HEIGHT = 104.dp

/** Minimal IMDb mark: the yellow wordmark chip followed by the score. */
@Composable
fun ImdbRating(
    value: Double,
    fontSize: androidx.compose.ui.unit.TextUnit = 15.sp,
    color: androidx.compose.ui.graphics.Color = Tok.Text2,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Quiet: a small grey wordmark and the score in the line's own colour and weight, so it reads as part of the line.
        Text(
            "IMDb",
            color = Tok.Text3,
            fontSize = fontSize * 0.8f,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.3.sp,
        )
        Spacer(Modifier.width(5.dp))
        Text(String.format(java.util.Locale.US, "%.1f", value), color = color, fontSize = fontSize)
    }
}

@Composable
fun MetaRow(
    imdb: Double?,
    meta: String,
    fontSize: androidx.compose.ui.unit.TextUnit = 15.sp,
    color: androidx.compose.ui.graphics.Color = Tok.Text2,
) {
    if (imdb == null && meta.isBlank()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (imdb != null) {
            ImdbRating(imdb, fontSize, color)
            if (meta.isNotBlank()) Text("   ·  ", color = color, fontSize = fontSize)
        }
        if (meta.isNotBlank()) Text(meta, color = color, fontSize = fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One top bar shared by all tabs, floating above the content, so switching tabs never drops focus. */
@Composable
fun HomeTopBar(vm: ShelfViewModel) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(TOP_BAR_HEIGHT)
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f), androidx.compose.ui.graphics.Color.Transparent)
                )
            )
    ) {
        TopBar(TABS, vm.tab, { vm.tab = it }, { vm.push(Screen.Settings) }, vm.focus, onSearch = { vm.push(Screen.Search) })
    }
}

// ---------------------------------------------------------------- hero

/**
 * Where a title's logo lies decoded in Coil's memory cache, by URL and the height it was decoded for. A logo that was just on
 * screen (in Home's header, before the player) is there from the first frame, without its text first.
 */
private object DecodedLogos {
    private val keys = HashMap<String, coil.memory.MemoryCache.Key>()

    fun note(url: String, height: Dp, key: coil.memory.MemoryCache.Key?) { if (key != null) keys["$height $url"] = key }

    /** Null: never decoded at this size, or no longer in memory. */
    fun find(context: android.content.Context, url: String, height: Dp): androidx.compose.ui.graphics.ImageBitmap? {
        val key = keys["$height $url"] ?: return null
        val bitmap = context.imageLoader.memoryCache?.get(key)?.bitmap
        if (bitmap == null) keys.remove("$height $url")
        return bitmap?.asImageBitmap()
    }
}

/**
 * Title as the show/movie's own logo artwork, falling back to bold text. The text stays until the
 * logo is decoded, then the two cross-fade (never a blank frame); a logo already in memory is there at once. Once a logo
 * URL is known the logo's height is reserved, so nothing below moves when it fades in.
 */
@Composable
fun TitleArt(text: String, logoUrl: String?, fontSize: androidx.compose.ui.unit.TextUnit, logoHeight: Dp, maxWidth: Dp = 480.dp) {
    val context = LocalContext.current
    val held = remember(logoUrl) { logoUrl?.let { DecodedLogos.find(context, it, logoHeight) } }
    var failed by remember(logoUrl) { mutableStateOf(false) }
    var ready by remember(logoUrl) { mutableStateOf(held != null) }
    val hasLogo = logoUrl != null && !failed
    // Read in the layers only: a fade recomposes nothing but the moment the text is no longer needed.
    val logoShown = animateFloatAsState(if (hasLogo && ready) 1f else 0f, tween(220, easing = Glide), label = "titleLogo")
    val textNeeded by remember { derivedStateOf { logoShown.value < 1f } }
    Box(
        if (hasLogo) Modifier.heightIn(min = logoHeight) else Modifier,
        contentAlignment = Alignment.BottomStart,
    ) {
        if (textNeeded) {
            Text(
                text,
                modifier = Modifier.graphicsLayer {
                    alpha = 1f - logoShown.value
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
                color = Tok.Text,
                fontSize = fontSize,
                lineHeight = fontSize * 1.1f,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasLogo) {
            val art = Modifier
                .height(logoHeight)
                .widthIn(max = maxWidth)
                .graphicsLayer {
                    alpha = logoShown.value
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
            if (held != null) androidx.compose.foundation.Image(
                bitmap = held,
                contentDescription = text,
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                alignment = Alignment.BottomStart,
                modifier = art,
            )
            else coil.compose.AsyncImage(
                model = logoUrl,
                contentDescription = text,
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                alignment = Alignment.BottomStart,
                modifier = art,
                onSuccess = { DecodedLogos.note(logoUrl, logoHeight, it.result.memoryCacheKey); ready = true },
                onError = { failed = true },
            )
        }
    }
}

/** Power-on entrance: each row fades in while rising, slightly after the one above. */
@Composable
fun Modifier.introRise(vm: ShelfViewModel, index: Int): Modifier {
    if (!vm.introPlaying) return this
    val p = remember(vm.introKey) { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(vm.introKey) {
        delay(90L * index)
        p.animateTo(1f, tween(700, easing = Glide))
    }
    return this.graphicsLayer {
        fadeWithoutBuffer(p.value)
        translationY = (1f - p.value) * 36.dp.toPx()
    }
}

/** Isolated reader of vm.spotlight: only this recomposes when focus moves. */
@Composable
private fun SpotlightHero(vm: ShelfViewModel, height: Dp, summaryLines: Int) {
    val spot = vm.spotlight
    Hero(spot, height = if (spot == null) 24.dp else height, summaryLines = summaryLines, logo = vm::logo, imdb = vm::imdb, watchedOnline = vm.watchlist::watchedOnline)
}

private const val HERO_OUT_MS = 110

@Composable
fun Hero(
    item: PlexItem?,
    height: Dp,
    kicker: String? = null,
    summaryLines: Int = 3,
    logo: (PlexItem) -> String? = { null },
    imdb: (PlexItem) -> Double? = { null },
    /** The Plex account has watched it: for a title that is not in the library. */
    watchedOnline: (PlexItem) -> Boolean = { false },
) {
    Box(
        Modifier.fillMaxWidth().height(height).padding(start = Tok.Edge, end = Tok.Edge, top = HERO_TOP),
        contentAlignment = Alignment.TopStart,
    ) {
        val shownBefore = remember { booleanArrayOf(false) }
        var settled by remember { mutableStateOf(item) }
        val latest by rememberUpdatedState(item)
        // Another title settles after a beat (key repeat across tiles starts no transition); the same title's new data
        // (position after playback, a refresh) goes straight in, and the transition does not replay for it.
        LaunchedEffect(item?.ratingKey) { delay(140); settled = latest }
        LaunchedEffect(item) { if (item?.ratingKey == settled?.ratingKey) settled = item }
        AnimatedContent(
            targetState = settled,
            contentKey = { it?.ratingKey },
            // Children animate themselves (staggered rise), the container just cross-fades out.
            // No size transition: it would relayout every frame and clip the rising children.
            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(null) },
            label = "hero",
        ) { it ->
            if (it == null) return@AnimatedContent
            val density = LocalDensity.current
            val rise = with(density) { 22.dp.roundToPx() }
            // The new text starts only once the old one is gone, so the two never overlap
            // (nothing to wait for when the hero first appears).
            val wait = remember { (if (shownBefore[0]) HERO_OUT_MS else 0).also { shownBefore[0] = true } }
            // The fades are ModulateAlpha ones (fadeWithoutBuffer): AnimatedContent's own fadeIn/fadeOut would render the
            // hero into an offscreen buffer mid-fade. The leaving content fades as a whole; the lines fade in staggered.
            val leaving = transition.animateFloat(transitionSpec = { tween(HERO_OUT_MS) }, label = "heroOut") {
                if (it == EnterExitState.PostExit) 0f else 1f
            }
            @Composable
            fun stagger(i: Int): Modifier {
                val delayMs = wait + 70 * i
                val shown = transition.animateFloat(transitionSpec = { tween(380, delayMillis = delayMs) }, label = "heroIn") {
                    if (it == EnterExitState.PreEnter) 0f else 1f
                }
                return Modifier
                    .animateEnterExit(
                        enter = slideInVertically(tween(600, delayMillis = delayMs, easing = Glide)) { rise },
                        exit = ExitTransition.None,
                    )
                    .graphicsLayer { fadeWithoutBuffer(shown.value) }
            }
            Column(Modifier.width(640.dp).graphicsLayer { fadeWithoutBuffer(leaving.value) }) {
                if (kicker != null) {
                    Text(kicker.uppercase(), color = Tok.Text3, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(8.dp))
                }
                Box(stagger(0)) { TitleArt(it.headline, logo(it), 44.sp, logoHeight = HERO_LOGO_HEIGHT) }
                if (it.isEpisode) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        modifier = stagger(1),
                        text =
                        listOfNotNull(it.episodeLabel, it.title).joinToString("   "),
                        color = Tok.Text,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                val meta = listOfNotNull(metaLine(it, watched = watchedOnline(it)).takeIf { s -> s.isNotBlank() }, if (it.progress > 0f) remaining(it) else null)
                    .joinToString("  ·  ")
                Box(stagger(1)) { MetaRow(imdb(it), meta) }
                val summary = it.summary
                if (!summary.isNullOrBlank() && summaryLines > 0) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        summary,
                        modifier = stagger(2),
                        color = Tok.Text2,
                        fontSize = 16.sp,
                        lineHeight = 23.sp,
                        // An episode adds its own "S5 · E2 Title" line above: two lines of summary keep the gap to the row below.
                        maxLines = if (it.isEpisode) minOf(summaryLines, 2) else summaryLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- home tab

/** Rows prefetch about a screen-width of tiles when they are about to scroll into view. */
@Composable
private fun rememberRow(tiles: Int): LazyListState {
    // Remembered: the strategy is a key of the saved state, a new instance per recomposition would reset the scroll.
    // Deprecated for LazyLayoutCacheWindow, which has no nested prefetch count: a default row would start at 2 tiles.
    @Suppress("DEPRECATION")
    val strategy = remember(tiles) { LazyListPrefetchStrategy(nestedPrefetchItemCount = tiles) }
    @Suppress("DEPRECATION")
    return rememberLazyListState(prefetchStrategy = strategy)
}

/**
 * Placement + fades for items that get reordered, added or removed. animateItem's own fades have no
 * compositing control (they render into an offscreen buffer mid-fade), so the fade-in is ours
 * ([fadeInIfAdded], ModulateAlpha); the fade-out stays animateItem's, as only it keeps a removed item on screen.
 * [added] null = no fade-in (a tile that is always there).
 */
@Composable
internal fun LazyItemScope.motion(added: AddedKeys? = null, key: Any = "", on: Boolean = true): Modifier =
    if (on) Modifier.animateItem(fadeInSpec = null, placementSpec = ItemSlide, fadeOutSpec = ItemFadeOut).let { m ->
        if (added != null) m.fadeInIfAdded(added, key) else m
    } else Modifier

@Composable
private fun LazyGridItemScope.motion(added: AddedKeys, key: Any): Modifier =
    Modifier.animateItem(fadeInSpec = null, placementSpec = ItemSlide, fadeOutSpec = ItemFadeOut).fadeInIfAdded(added, key)

/**
 * Warms Coil's memory cache for tiles about to scroll in. The request size has to be the one the
 * tile's AsyncImage will resolve (its laid-out px), or it would only warm the disk cache. Each
 * URL once. How many at a time is the caller's: always bounded, never a flood.
 */
private class ImagePrefetcher(private val context: android.content.Context) {
    private val done = HashSet<String>()

    /** Where it lies decoded; null: nothing was loaded (done before, or it failed). */
    suspend fun warm(url: String?, w: Int, h: Int, scale: Scale = Scale.FILL): coil.memory.MemoryCache.Key? {
        if (url == null || w <= 0 || h <= 0 || !done.add(url)) return null
        return try {
            val result = context.imageLoader.execute(ImageRequest.Builder(context).data(url).size(w, h).scale(scale).build())
            (result as? coil.request.SuccessResult)?.memoryCacheKey
        } catch (e: kotlinx.coroutines.CancellationException) {
            done.remove(url); throw e
        }
    }
}

/** Glides a row just far enough that a tile that moved to slot [at] is not left at (or past) the edge; -1: it is not in the row. */
internal suspend fun LazyListState.keepInView(key: Any, at: Int) {
    if (at < 0) return
    androidx.compose.runtime.withFrameNanos { } // after the layout that put the tile in its new slot
    if (layoutInfo.visibleItemsInfo.none { it.key == key }) scrollToItem(at)
    val info = layoutInfo
    val tile = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return
    val lead = tile.size * 0.6f
    val end = tile.offset + tile.size
    val viewport = info.viewportSize.width
    val delta = when {
        tile.offset < lead -> tile.offset - lead
        end > viewport - lead -> end - (viewport - lead)
        else -> 0f
    }
    if (delta != 0f) animateScrollBy(delta, EdgeGlideSpring)
}

/** What the root asks of the tab on screen when Back is pressed: false = it is at its top already. */
class BackToTop { var go: () -> Boolean = { false } }

/**
 * The tile a screen lands on by default can only take the focus once it is on screen, and a lazy list or grid comes back at the
 * scroll it was left at. Whatever asks for that tile (a screen opened anew, HOME, Back from below, a remembered tile that is
 * gone) brings the screen to its top with [toTop]: a glide, or a cut on a screen or tab that was just built.
 */
@Composable
internal fun DefaultTileInView(vm: ShelfViewModel, toTop: suspend (glide: Boolean) -> Unit) {
    val mem = vm.focus
    val here = LocalTilesFocusable.current // the tab that fades out keeps its place
    val screen = LocalFocusScope.current
    LaunchedEffect(Unit) {
        var fresh = true
        // Collected, not restarted: the glide goes on when the tile has taken the focus.
        snapshotFlow { (mem.current == screen && mem.pending == FocusMemory.DEFAULT) to vm.homeReset }.collect { (asked, _) ->
            val glide = !fresh
            fresh = false
            if (asked && here()) launch { toTop(glide) }
        }
    }
}

/** Every row of Home hands the focus on when the tile under it leaves. Its own scope: only a change of the lists runs it. */
@Composable
private fun KeepHomeFocus(vm: ShelfViewModel, asks: Boolean, landing: String) {
    val listed = if (vm.watchlist.visible) vm.watchlist.items else null
    val rows = remember(vm.continueWatching, asks, vm.pinned, listed, vm.recent) {
        buildList {
            // The line that stands in for an empty Up Next is the same row: its button hands the focus to the cards that arrive.
            add(
                FocusRow(
                    "cw", vm.continueWatching.map { "cw" + it.ratingKey }.ifEmpty { if (asks) listOf(STATUS_BUTTON) else emptyList() },
                    shows = vm.continueWatching.mapNotNull { e -> showOf(e)?.let { "cw" + e.ratingKey to it } }.toMap(),
                ),
            )
            add(FocusRow("apps", vm.pinned.map { "app" + it.packageName }, entry = vm.pinned.firstOrNull()?.let { "app" + it.packageName } ?: ADD_APP))
            if (listed != null) add(FocusRow("watchlist", listed.map { watchlistTile(it.ratingKey) }, entry = FIND_TILE))
            vm.recent.forEach { shelf -> add(FocusRow("recent" + shelf.section.key, shelf.items.map { "r" + shelf.section.key + it.ratingKey })) }
        }
    }
    KeepFocus(vm, rows, landing, finished = { vm.finishedUpNextTile()?.let { "cw" + it } }, watching = { vm.watchedShow })
}

/**
 * The hero never shows a title that is not on Home: Back from Search or from another tab to a tile without a title (the
 * Search button, a pill, an app) and a title that leaves its row without another taking the focus bring Home's own back.
 */
@Composable
private fun HomeHeroStays(vm: ShelfViewModel) {
    LaunchedEffect(Unit) {
        snapshotFlow {
            val front = vm.screen == Screen.Home && vm.tab == 0
            listOf(front, vm.spotlight?.ratingKey, vm.continueWatching, vm.recent, if (vm.watchlist.visible) vm.watchlist.items else null)
        }.collectLatest {
            // KeepFocus hands the focus on in the composition that follows a change: only then is the person's place known.
            repeat(2) { withFrameNanos { } }
            vm.showHomeTitle()
        }
    }
}

@Composable
fun HomeTab(vm: ShelfViewModel, back: BackToTop, onMoveEnded: () -> Unit) {
    val list = rememberLazyListState()
    val cwState = rememberRow(5)
    val appsState = rememberRow(6)
    val watchlistState = rememberRow(8)
    var moving by remember { mutableStateOf<String?>(null) }
    val mem = vm.focus
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val prefetch = remember { ImagePrefetcher(context) }

    // Retry is pressed: its button stays while the server is asked, the focus is on it.
    var retrying by remember { mutableStateOf(false) }
    val state = vm.plexState
    LaunchedEffect(state) { if (state !is PlexState.Error && state != PlexState.Connecting) retrying = false }
    val asks = statusAsks(state) || (retrying && state == PlexState.Connecting)
    val landing = homeLanding(vm.continueWatching.firstOrNull()?.let { "cw" + it.ratingKey }, asks, vm.pinned.firstOrNull()?.let { "app" + it.packageName })
    KeepHomeFocus(vm, asks, landing)
    HomeHeroStays(vm)
    val landed = remember { arrayOf(landing) }
    LaunchedEffect(landing) {
        val was = landed[0]
        landed[0] = landing
        if (was == landing || vm.screen != Screen.Home || vm.menuFor != null) return@LaunchedEffect
        val place = mem.place() ?: return@LaunchedEffect // on its way to the default tile already
        if (place == was && followsLanding(was, landing, mem.untouched)) { mem.pending = FocusMemory.DEFAULT; return@LaunchedEffect }
        // The person is on another row: Up Next that arrives above it (or goes) must not push it off the screen.
        if (place.startsWith("app")) { withFrameNanos { }; list.animateScrollToItem(if (vm.continueWatching.isEmpty()) 0 else 1) }
    }

    DefaultTileInView(vm) { glide ->
        if (glide) coroutineScope {
            launch { cwState.animateScrollToItem(0) }
            if (vm.continueWatching.isEmpty()) launch { appsState.animateScrollToItem(0) }
            list.animateScrollToItem(0)
        } else {
            cwState.scrollToItem(0)
            if (vm.continueWatching.isEmpty()) appsState.scrollToItem(0)
            list.scrollToItem(0)
        }
    }
    // Back below Up Next does what HOME does: up to the first card. There, Back does nothing.
    SideEffect {
        back.go = {
            val up = backGoesUp(mem.place(), landing, below = list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0)
            if (up) mem.pending = FocusMemory.DEFAULT
            up
        }
    }
    // A tile is moved while the person is on it, here: HOME, another screen or standby ends it (losing the focus does too).
    LaunchedEffect(vm.screen, vm.homeReset, vm.foreground) { moving = null }
    // Back from the player the title just watched is first in Up Next (the row goes to its start for it, see ShelfRow).
    // That reorder happens while Home is still hidden under the player: it must not play as
    // motion once Home is revealed, so Up Next items hold still until the player is gone.
    var upNextSettled by remember { mutableIntStateOf(vm.upNextToStart) }
    LaunchedEffect(vm.upNextToStart, vm.playerExiting, vm.screen) {
        if (!vm.playerExiting && vm.screen == Screen.Home) upNextSettled = vm.upNextToStart
    }
    val upNextQuiet = upNextSettled != vm.upNextToStart
    val cwAdded = rememberAddedKeys(vm.continueWatching) { "cw" + it.ratingKey }
    val appsAdded = rememberAddedKeys(vm.pinned) { "app" + it.packageName }

    // Rows below the fold: their first posters and the titles' logos load before they scroll in.
    LaunchedEffect(list, vm.server) {
        val w = with(density) { 150.dp.roundToPx() }
        val h = with(density) { (150.dp * 1.5f).roundToPx() }
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collect { last ->
            // Item 0 is Up Next (or its status line), 1 is Apps, then the Watchlist when it is shown, then the recent rows.
            val watchlist = vm.watchlist.visible
            for (idx in (last + 1)..(last + 2)) {
                if (watchlist && idx == 2) {
                    for (item in vm.watchlist.items.take(8)) prefetch.warm(vm.image(item.poster, 300, 450), w, h)
                }
                val shelf = vm.recent.getOrNull(idx - if (watchlist) 3 else 2) ?: continue
                for (item in shelf.items.take(8)) prefetch.warm(vm.image(item.poster, 300, 450), w, h)
            }
        }
    }
    LaunchedEffect(vm.continueWatching, vm.recent) {
        val titles = vm.continueWatching + vm.recent.flatMap { it.items.take(12) }
        vm.prefetchTitleMeta(titles)
        // Once a logo URL is known, fetch the image at the size the hero will lay it out at.
        val w = with(density) { 480.dp.roundToPx() }
        val h = with(density) { HERO_LOGO_HEIGHT.roundToPx() }
        snapshotFlow { titles.mapNotNull { vm.logoIfKnown(it) }.distinct() }.collect { urls ->
            for (url in urls) DecodedLogos.note(url, HERO_LOGO_HEIGHT, prefetch.warm(url, w, h, Scale.FIT))
        }
    }

    // The status line's height, for when it is scrolled away: how far up the very top is.
    val statusHeight = remember { intArrayOf(0) }
    // Fixed header (never scrolls away); only the rows below it move.
    Column(Modifier.fillMaxSize()) {
    Box(Modifier.introRise(vm, 0)) { SpotlightHero(vm, HERO_HEIGHT, summaryLines = 3) }
    val headroom = with(density) { 52.dp.toPx() }
    val snap = remember(headroom) {
        homeSnap { offset ->
            val rows = list.layoutInfo.visibleItemsInfo
            val apps = rows.firstOrNull { it.key == "apps" }?.takeIf { vm.continueWatching.isEmpty() }
            val status = rows.firstOrNull { it.key == "plex-status" }
            if (status != null) statusHeight[0] = status.size
            homeScroll(
                offset, headroom, apps?.let { it.offset.toFloat()..(it.offset + it.size).toFloat() },
                toTop = (status?.offset ?: ((apps?.offset ?: 0) - statusHeight[0])).toFloat(),
            )
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides snap) {
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 400.dp)) {

        if (vm.continueWatching.isNotEmpty()) {
            item("cw") {
                // Restores its last card like the other rows. The row's memory pins nothing (unlike focusRestorer, whose
                // pinned item broke focus once that title left Up Next): a card that is gone just falls back to the nearest.
                // A server that does not answer is said in the row's own line, so nothing moves for it (as the Watchlist's sign-in is).
                val trouble = troubleText(vm)
                ShelfRow(if (trouble == null) "Up Next" else "Up Next - $trouble", cwState, mem, vm.continueWatching.map { "cw" + it.ratingKey }, Modifier.introRise(vm, 1)) {
                    items(vm.continueWatching, key = { "cw" + it.ratingKey }) { item ->
                        val thumb = if (item.isEpisode) item.thumb else item.art ?: item.thumb
                        ContinueCard(
                            item = item,
                            imageUrl = vm.image(thumb, 600, 338),
                            itemModifier = motion(cwAdded, "cw" + item.ratingKey, !upNextQuiet),
                            modifier = Modifier.remembersFocus(
                                "cw" + item.ratingKey, mem,
                                isDefault = landing == "cw" + item.ratingKey,
                            ).onPlayKey(vm) { vm.open(item) },
                            onFocus = { vm.onHomeTile("cw" + item.ratingKey, item) },
                            onClick = { vm.open(item) },
                            onLongClick = { vm.openMenu(item, okPlays = !item.isShow && !item.isSeason) },
                            badge = deletingBadge(vm, item),
                        )
                    }
                }
            }
        } else {
            item("plex-status") { PlexStatus(vm, retrying, landing == STATUS_BUTTON) { retrying = true } }
        }

        item("apps") {
            ShelfRow("Apps", appsState, mem, vm.pinned.map { "app" + it.packageName }, Modifier.introRise(vm, 2)) {
                // The tile being moved keeps focus (same key) and glides to its new slot; the row keeps it clear of its edge.
                items(vm.pinned, key = { "app" + it.packageName }) { app ->
                    AppTile(
                        app = app,
                        itemModifier = motion(appsAdded, "app" + app.packageName),
                        modifier = Modifier.remembersFocus(
                            "app" + app.packageName, mem,
                            isDefault = landing == "app" + app.packageName,
                        ),
                        moving = moving == app.packageName,
                        onClick = { from -> vm.apps.launch(app, view, from) },
                        onLongClick = { moving = app.packageName },
                        onMove = { d -> vm.movePin(app.packageName, d) },
                        onMoveDone = { moving = null; onMoveEnded() },
                    )
                }
                item("app-add") { AddTile(Modifier.remembersFocus(ADD_APP, mem, isDefault = landing == ADD_APP), motion()) { vm.push(Screen.ManageApps) } }
            }
        }

        val watchlist = vm.watchlist.visible
        if (watchlist) item("watchlist") { WatchlistRow(vm, watchlistState, Modifier.introRise(vm, 3)) }

        vm.recent.forEachIndexed { idx, shelf ->
            item("recent" + shelf.section.key) {
                val rowState = rememberRow(8)
                ShelfRow(
                    "Recently Added in ${shelf.section.title}", rowState, mem, shelf.items.map { "r" + shelf.section.key + it.ratingKey },
                    Modifier.introRise(vm, (if (watchlist) 4 else 3) + idx),
                ) {
                    items(shelf.items, key = { "r" + shelf.section.key + it.ratingKey }) { item ->
                        PosterCard(
                            item = item,
                            imageUrl = vm.image(item.poster, 300, 450),
                            modifier = Modifier.remembersFocus("r" + shelf.section.key + item.ratingKey, mem).onPlayKey(vm) { vm.open(item) },
                            onFocus = { vm.onHomeTile("r" + shelf.section.key + item.ratingKey, item) },
                            onClick = { vm.details(item) },
                            onLongClick = { vm.openMenu(item, okPlays = false) },
                            badge = deletingBadge(vm, item),
                        )
                    }
                }
            }
        }
    }
    }
    }
}

@Composable
private fun AddTile(modifier: Modifier = Modifier, itemModifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(itemModifier.width(200.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Card(
            onClick = onClick,
            modifier = modifier.width(200.dp).height(112.dp),
            shape = CardDefaults.shape(Tok.CardShape),
            colors = CardDefaults.colors(
                containerColor = Tok.Pill, contentColor = Tok.Text2,
                focusedContainerColor = androidx.compose.ui.graphics.Color.White, focusedContentColor = androidx.compose.ui.graphics.Color.Black,
            ),
            scale = CardDefaults.scale(focusedScale = 1.1f, pressedScale = 0.95f),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, "Choose apps", modifier = Modifier.size(36.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("Choose Apps", color = Tok.Text3, fontSize = 14.sp)
    }
}

internal fun serverName(vm: ShelfViewModel): String = if (vm.prefs.activeBackend == ServerKind.JELLYFIN) "Jellyfin" else "Plex"

/** Times as the TV writes them, in its 12/24-hour style. */
internal fun momentsOf(context: android.content.Context) = Moments(
    time = { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it)) },
    day = {
        android.text.format.DateUtils.formatDateTime(
            context, it,
            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_NO_YEAR or android.text.format.DateUtils.FORMAT_ABBREV_MONTH,
        )
    },
)

/** That the server does not answer, and from when Home is then; null while it does. */
@Composable
private fun troubleText(vm: ShelfViewModel): String? {
    val context = LocalContext.current
    val health = vm.health
    val showing = vm.continueWatching.isNotEmpty() || vm.recent.isNotEmpty()
    return remember(health, showing) { troubleLine(health, serverName(vm), showing, System.currentTimeMillis(), momentsOf(context)) }
}

/** The line in Up Next's place has a button: Connect, Retry, Choose a Server. */
internal fun statusAsks(state: PlexState): Boolean = when (state) {
    is PlexState.Ready, PlexState.Connecting, PlexState.Unknown -> false
    is PlexState.Error, PlexState.SignedOut, is PlexState.Linking -> true
}

/** [retrying]: Retry was pressed, it stays while the server is asked. */
@Composable
private fun PlexStatus(vm: ShelfViewModel, retrying: Boolean, isDefault: Boolean, onRetry: () -> Unit) {
    val state = vm.plexState
    // The server shown: its own name, and its own sign-in (a Plex link here would land on the Jellyfin sign-in after it).
    val jf = vm.prefs.activeBackend == ServerKind.JELLYFIN
    val name = serverName(vm)
    val (msg, action) = when (state) {
        is PlexState.Ready -> emptyUpNextLine(vm.health, name, troubleText(vm)) to null
        PlexState.Connecting, PlexState.Unknown -> "Connecting to $name…" to if (retrying) ("Retry" to { }) else null
        is PlexState.Error -> state.message to ("Retry" to { onRetry(); vm.retry() })
        // No server ever chosen (the first run's list was left): back to the list, not straight to a Plex link.
        else -> if (vm.firstRun) "Connect Plex or Jellyfin to see what you're watching." to ("Choose a Server" to { vm.push(Screen.ServerPick) })
        else "Connect $name to see what you're watching." to ("Connect $name" to { if (jf) vm.typeJellyfinAddress() else vm.push(Screen.Login) })
    }
    Row(
        Modifier.padding(start = Tok.Edge, top = 8.dp, bottom = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(msg, color = Tok.Text2, fontSize = 17.sp)
        if (action != null) ActionButton(action.first, Modifier.remembersFocus(STATUS_BUTTON, vm.focus, isDefault = isDefault), onClick = action.second)
    }
}

// ---------------------------------------------------------------- library tabs

private val SORTS = listOf("Recently Added" to "addedAt:desc", "A–Z" to "titleSort", "Release Date" to "originallyAvailableAt:desc")

/** Library items re-read together when watched marks may be stale: aligned blocks of this size (+ one more block). */
private const val WINDOW = 35

/** Posters in a row of the grid. */
private const val COLUMNS = 7

@Composable
fun LibraryTab(vm: ShelfViewModel, type: String, back: BackToTop) {
    val grid = rememberLazyGridState()
    // The sort per type outlives the tab and the app; the grid's scroll position is the one saved for that sort (see below).
    var sort by remember(type) { mutableStateOf(SORTS.firstOrNull { it.second == vm.prefs.librarySort(type) }?.second ?: SORTS[0].second) }
    val scope = rememberCoroutineScope()
    val cacheKey = "$type|$sort"
    val cached = vm.libraryCache[cacheKey]
    // The grid on screen: a sort change keeps showing the previous one until the new arrives. Never another server's.
    val serverId = vm.server?.id
    val lastShown = remember(type, serverId) { arrayOfNulls<List<PlexItem>>(1) }
    if (cached != null) lastShown[0] = cached
    // The first pages while the rest is still coming, or did not come: on screen, but never kept as the library.
    var partial by remember(cacheKey, serverId) { mutableStateOf<List<PlexItem>?>(null) }
    val items = cached ?: partial ?: lastShown[0]
    val gridAdded = rememberAddedKeys(items ?: emptyList()) { "g" + it.ratingKey }
    var failed by remember(cacheKey, serverId) { mutableStateOf(false) }
    val mem = vm.focus
    val context = LocalContext.current
    val prefetch = remember { ImagePrefetcher(context) }

    // Reload only when the library's content changed (or this sort was never loaded). The first
    // page shows as soon as it arrives when there is nothing on screen yet; otherwise the new list
    // replaces the old in one step once complete. One that failed loads again when the server is back.
    val stamp = vm.libraryStamp(type)
    LaunchedEffect(cacheKey, stamp, vm.serverBack) {
        if (vm.server == null || vm.sections.isEmpty()) return@LaunchedEffect
        val have = vm.libraryCache[cacheKey]
        if (have != null && vm.libraryLoads[cacheKey]?.stamp == stamp) return@LaunchedEffect
        val load = ShelfViewModel.LibraryLoad(stamp, vm.dataVersion)
        try {
            // A second try starts at the first page again: what is on screen grows by it, it never shrinks.
            val all = vm.loadLibrary(type, sort) { page -> if (have == null && page.size >= (partial?.size ?: 0)) partial = page }
            if (vm.libraryCache[cacheKey] != all) vm.libraryCache[cacheKey] = all
            vm.libraryLoads[cacheKey] = load
            partial = null
            failed = false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            android.util.Log.w("Shelf", "library $cacheKey: ${dev.shelf.tv.server.safeError(e)} after ${partial?.size ?: 0} titles")
            vm.loadFailed()
        }
    }

    // Watched marks and progress change without the library changing (playback, Mark Watched):
    // re-read just the rows around the visible ones, once per refresh, and patch them in place.
    LaunchedEffect(cacheKey, cached != null) {
        if (cached == null) return@LaunchedEffect
        val refreshedAt = HashMap<Int, Int>() // block -> dataVersion it was re-read at
        snapshotFlow { vm.dataVersion to ((grid.firstVisibleItemIndex - 1).coerceAtLeast(0) / WINDOW) }.collectLatest { (version, block) ->
            val load = vm.libraryLoads[cacheKey] ?: return@collectLatest
            if (maxOf(load.version, refreshedAt[block] ?: -1) >= version) return@collectLatest
            delay(300) // let a scroll settle and a burst of refreshes pass
            val current = vm.libraryCache[cacheKey] ?: return@collectLatest
            val from = block * WINDOW
            if (from >= current.size) return@collectLatest
            val fresh = loadOrNull { vm.loadLibraryWindow(type, sort, from, 2 * WINDOW) }
            val aligned = fresh != null && fresh.indices.all { i -> current.getOrNull(from + i)?.ratingKey == fresh[i].ratingKey }
            if (aligned) {
                val patched = current.toMutableList()
                fresh.forEachIndexed { i, item -> patched[from + i] = item }
                if (patched != current) vm.libraryCache[cacheKey] = patched
                refreshedAt[block] = version
            } else {
                // Several sections, or the library moved under us: a full (silent) reload.
                val all = loadOrNull { vm.loadLibrary(type, sort) }
                if (all != null) {
                    if (all != current) vm.libraryCache[cacheKey] = all
                    load.version = version
                }
            }
        }
    }

    val tiles = remember(items) { items?.map { "g" + it.ratingKey }.orEmpty() }
    KeepFocus(vm, remember(tiles, sort) { listOf(FocusRow("sorts", SORTS.map { "sort" + it.second }, "sort$sort"), FocusRow("grid", tiles)) })
    // A refresh may bring the grid in another order: the poster the person is on stays in view. (Item 0 is the sorts.)
    LaunchedEffect(tiles) {
        val at = tiles.indexOf(mem.place(Screen.Home.toString()) ?: return@LaunchedEffect) // also under the page opened from it
        if (at < 0) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        if (grid.layoutInfo.visibleItemsInfo.none { it.index == at + 1 }) grid.scrollToItem(at + 1)
    }
    DefaultTileInView(vm) { glide -> if (glide) grid.animateScrollToItem(0) else grid.scrollToItem(0) }
    // Back deep in the grid goes to its first poster; from the top rows (or the bar) it leaves for Home as ever.
    SideEffect {
        back.go = {
            val place = mem.place()
            val up = backGoesUp(place, tiles.firstOrNull(), below = tiles.indexOf(place) >= COLUMNS)
            if (up) mem.pending = FocusMemory.DEFAULT
            up
        }
    }

    // The hero shows a title of this grid, as Home's shows one of Home: also back from Search, on a tile without a title.
    val here = LocalTilesFocusable.current // not the tab that fades out
    val lastTile = remember(type) { arrayOfNulls<String>(1) }
    LaunchedEffect(items) {
        val first = items?.firstOrNull() ?: return@LaunchedEffect
        snapshotFlow { vm.screen == Screen.Home && here() }.collect { front ->
            if (!front || items.any { it.ratingKey == vm.spotlight?.ratingKey }) return@collect
            vm.spotlight = homeHero(mem.place(Screen.Home.toString()), lastTile[0], first) { tile -> items.firstOrNull { "g" + it.ratingKey == tile } }
        }
    }

    // Posters of the next two rows load before they scroll in (sizes taken from the laid-out cells), a row's worth at once: one by
    // one, a walk down the grid overtook them. A step on stops only what has come in, which its own tile loads now.
    LaunchedEffect(grid, items) {
        val all = items ?: return@LaunchedEffect
        val loads = HashMap<Int, Job>()
        val atOnce = Semaphore(COLUMNS)
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull { it.key is String && (it.key as String).startsWith("g") }?.index ?: -1 }
            .collect { last ->
                if (last < 0) return@collect
                // Grid item g shows items[g - 1], in column (g - 1) % COLUMNS.
                val ahead = last until minOf(last + 2 * COLUMNS, all.size)
                loads.entries.removeAll { (i, load) -> (i !in ahead).also { past -> if (past) load.cancel() } }
                val cells = grid.layoutInfo.visibleItemsInfo.filter { it.key is String && (it.key as String).startsWith("g") }
                    .associateBy { it.column }
                for (i in ahead) {
                    if (i in loads) continue
                    val cell = cells[i % COLUMNS] ?: continue
                    loads[i] = launch { atOnce.withPermit { prefetch.warm(vm.image(all[i].poster, 300, 450), cell.size.width, cell.size.height) } }
                }
            }
    }

    // The sorts are entered on the one that holds, from the bar and from the posters: an OK on another changes the saved order.
    val sortFocus = rememberRowFocus("sort$sort", always = true)
    val note = gridNote(complete = cached != null, partial = partial != null, previous = lastShown[0] != null, failed = failed)
    Column(Modifier.fillMaxSize()) {
    // Same top anchor as Home, so the title doesn't move between tabs; shorter, to fit the grid.
    SpotlightHero(vm, LIBRARY_HERO_HEIGHT, summaryLines = 2)
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberRowSnap(18.dp)) {
    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Fixed(COLUMNS),
        modifier = Modifier.fillMaxSize().keepsColumn(grid, COLUMNS, tiles, mem),
        contentPadding = PaddingValues(start = Tok.Edge, end = Tok.Edge, top = 6.dp, bottom = 400.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item("sorts", span = { GridItemSpan(maxLineSpan) }) {
            CompositionLocalProvider(LocalRowFocus provides sortFocus) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 6.dp, bottom = 4.dp).restoresRowFocus(sortFocus),
            ) {
                SORTS.forEach { (label, key) ->
                    Pill(label, selected = sort == key, modifier = Modifier.remembersFocus("sort$key", mem, isDefault = items.isNullOrEmpty() && sort == key)) {
                        if (sort != key) {
                            sort = key
                            vm.prefs.saveLibrarySort(type, key)
                            // The new order starts at its top: the position that was shown belonged to the old one.
                            scope.launch { grid.scrollToItem(0) }
                        }
                    }
                }
                note.beside?.let { Text(it, color = Tok.Text2, fontSize = 15.sp, modifier = Modifier.padding(start = 14.dp)) }
            }
            }
        }
        when {
            vm.server == null -> item("none", span = { GridItemSpan(maxLineSpan) }) {
                Text("Connect ${serverName(vm)} in Settings to browse your library.", color = Tok.Text2, fontSize = 17.sp)
            }
            items != null -> items(items, key = { "g" + it.ratingKey }) { item ->
                PosterCard(
                    item = item,
                    imageUrl = vm.image(item.poster, 300, 450),
                    width = null,
                    modifier = motion(gridAdded, "g" + item.ratingKey).remembersFocus("g" + item.ratingKey, mem, isDefault = item == items.first())
                        .onPlayKey(vm) { vm.open(item) },
                    onFocus = { lastTile[0] = "g" + item.ratingKey; vm.spotlight = item },
                    onClick = { vm.details(item) },
                    onLongClick = { vm.openMenu(item, okPlays = false) },
                    badge = deletingBadge(vm, item),
                )
            }
        }
        if (vm.server != null) note.under?.let { said ->
            item("note", span = { GridItemSpan(maxLineSpan) }) {
                // Before the libraries themselves are known there is nothing to load: what Home says of the server stands here too.
                val trouble = if (items == null && !failed) troubleText(vm) else null
                Text(trouble ?: said, color = if (failed || trouble != null) Tok.Text2 else Tok.Text3, fontSize = 17.sp)
            }
        }
    }
    }
    }
}
