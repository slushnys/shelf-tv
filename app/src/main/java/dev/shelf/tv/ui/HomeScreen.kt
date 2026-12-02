@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.shelf.tv.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.shelf.tv.plex.PlexItem

val TABS = listOf("Home", "Movies", "TV Shows")
/** Same on every tab so the title sits at the same spot when you switch. */
val HERO_HEIGHT = 270.dp
val TOP_BAR_HEIGHT = 80.dp
/** Hero text starts this far below the content top; the detail page matches it exactly. */
val HERO_TOP = 34.dp
val LIBRARY_HERO_HEIGHT = 228.dp

/** Minimal IMDb mark: the yellow wordmark chip followed by the score. */
@Composable
fun ImdbRating(value: Double) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .background(androidx.compose.ui.graphics.Color(0xFFF5C518), androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
                .padding(horizontal = 4.dp, vertical = 0.dp)
        ) {
            Text("IMDb", color = androidx.compose.ui.graphics.Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.width(6.dp))
        Text(String.format(java.util.Locale.US, "%.1f", value), color = Tok.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun MetaRow(imdb: Double?, meta: String, fontSize: androidx.compose.ui.unit.TextUnit = 15.sp) {
    if (imdb == null && meta.isBlank()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (imdb != null) {
            ImdbRating(imdb)
            if (meta.isNotBlank()) Text("   ·  ", color = Tok.Text2, fontSize = fontSize)
        }
        if (meta.isNotBlank()) Text(meta, color = Tok.Text2, fontSize = fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Content fades out under the top bar instead of being cut by a hard edge. */
fun Modifier.fadeTopEdge(): Modifier = this
    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to androidx.compose.ui.graphics.Color.Transparent,
                24.dp.toPx() / size.height to androidx.compose.ui.graphics.Color.Black,
            ),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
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

/** Title as the show/movie's own logo artwork, falling back to bold text. */
@Composable
fun TitleArt(text: String, logoUrl: String?, fontSize: androidx.compose.ui.unit.TextUnit, logoHeight: Dp, maxWidth: Dp = 480.dp) {
    var failed by remember(logoUrl) { mutableStateOf(false) }
    if (logoUrl != null && !failed) {
        coil.compose.AsyncImage(
            model = logoUrl,
            contentDescription = text,
            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            alignment = Alignment.BottomStart,
            modifier = Modifier.height(logoHeight).widthIn(max = maxWidth),
            onError = { failed = true },
        )
    } else {
        Text(
            text,
            color = Tok.Text,
            fontSize = fontSize,
            lineHeight = fontSize * 1.1f,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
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
        alpha = p.value
        translationY = (1f - p.value) * 36.dp.toPx()
    }
}

/** Isolated reader of vm.spotlight: only this recomposes when focus moves. */
@Composable
private fun SpotlightHero(vm: ShelfViewModel, height: Dp, summaryLines: Int) {
    val spot = vm.spotlight
    Hero(spot, height = if (spot == null) 24.dp else height, summaryLines = summaryLines, logo = vm::logo, imdb = vm::imdb)
}

@Composable
fun Hero(
    item: PlexItem?,
    height: Dp,
    kicker: String? = null,
    summaryLines: Int = 3,
    logo: (PlexItem) -> String? = { null },
    imdb: (PlexItem) -> Double? = { null },
) {
    Box(
        Modifier.fillMaxWidth().height(height).padding(start = Tok.Edge, end = Tok.Edge, top = HERO_TOP),
        contentAlignment = Alignment.TopStart,
    ) {
        var settled by remember { mutableStateOf(item) }
        LaunchedEffect(item?.ratingKey) { delay(140); settled = item }
        AnimatedContent(
            targetState = settled,
            contentKey = { it?.ratingKey },
            // Children animate themselves (staggered rise), the container just cross-fades out.
            transitionSpec = { EnterTransition.None togetherWith fadeOut(tween(160)) },
            label = "hero",
        ) { it ->
            if (it == null) return@AnimatedContent
            val density = androidx.compose.ui.platform.LocalDensity.current
            val rise = with(density) { 22.dp.roundToPx() }
            fun stagger(i: Int) = Modifier.animateEnterExit(
                enter = fadeIn(tween(380, delayMillis = 70 * i)) +
                    slideInVertically(tween(600, delayMillis = 70 * i, easing = Glide)) { rise },
                exit = ExitTransition.None,
            )
            Column(Modifier.width(640.dp)) {
                if (kicker != null) {
                    Text(kicker.uppercase(), color = Tok.Text3, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(8.dp))
                }
                Box(stagger(0)) { TitleArt(it.headline, logo(it), 44.sp, logoHeight = 104.dp) }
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
                val meta = listOfNotNull(metaLine(it).takeIf { s -> s.isNotBlank() }, if (it.progress > 0f) remaining(it) else null)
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
                        maxLines = summaryLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- home tab

@Composable
fun HomeTab(vm: ShelfViewModel) {
    val list = rememberLazyListState()
    val cwState = rememberLazyListState()
    val appsState = rememberLazyListState()
    var moving by remember { mutableStateOf<String?>(null) }
    val mem = vm.focus

    // If the focused Up Next card vanished (watched / removed), land on the new first card.
    LaunchedEffect(vm.continueWatching) {
        val last = mem.lastKey() ?: return@LaunchedEffect
        if (last.startsWith("cw") && vm.continueWatching.none { "cw" + it.ratingKey == last }) {
            mem.pending = FocusMemory.DEFAULT
        }
    }

    LaunchedEffect(vm.homeReset) { if (vm.homeReset > 0) { list.scrollToItem(0); cwState.scrollToItem(0) } }
    // Back from the player: the title just watched is now first in Up Next. Applied on the very
    // first layout so the card the movie folds into is already in place.
    val upNextSeen = rememberSaveable { intArrayOf(vm.upNextToStart) }
    if (upNextSeen[0] != vm.upNextToStart) {
        upNextSeen[0] = vm.upNextToStart
        cwState.requestScrollToItem(0)
    }

    // Fixed header (never scrolls away); only the rows below it move.
    Column(Modifier.fillMaxSize()) {
    Box(Modifier.introRise(vm, 0)) { SpotlightHero(vm, HERO_HEIGHT, summaryLines = 3) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberRowSnap(52.dp)) {
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 400.dp)) {

        if (vm.continueWatching.isNotEmpty()) {
            item("cw") {
                // No focus-restorer here: its pinned item breaks focus once that title leaves Up Next.
                ShelfRow("Up Next", cwState, Modifier.introRise(vm, 1), restoreFocus = false) {
                    items(vm.continueWatching, key = { "cw" + it.ratingKey }) { item ->
                        val thumb = if (item.isEpisode) item.thumb else item.art ?: item.thumb
                        ContinueCard(
                            item = item,
                            imageUrl = vm.image(thumb, 600, 338),
                            modifier = Modifier.remembersFocus(
                                "cw" + item.ratingKey, mem,
                                isDefault = vm.continueWatching.firstOrNull()?.ratingKey == item.ratingKey,
                            ),
                            onFocus = { vm.spotlight = item },
                            onClick = { vm.open(item) },
                            onLongClick = { vm.menuFor = item },
                        )
                    }
                }
            }
        } else {
            item("plex-status") { PlexStatus(vm) }
        }

        item("apps") {
            ShelfRow("Apps", appsState, Modifier.introRise(vm, 2)) {
                items(vm.pinned, key = { "app" + it.packageName }) { app ->
                    AppTile(
                        app = app,
                        modifier = Modifier.remembersFocus(
                            "app" + app.packageName, mem,
                            isDefault = vm.contentSettled && vm.continueWatching.isEmpty() && app == vm.pinned.first(),
                        ),
                        moving = moving == app.packageName,
                        onClick = { vm.apps.launch(app) },
                        onLongClick = { moving = app.packageName },
                        onMove = { d -> vm.movePin(app.packageName, d) },
                        onMoveDone = { moving = null },
                    )
                }
                item("app-add") { AddTile(Modifier.remembersFocus("app-add", mem)) { vm.push(Screen.ManageApps) } }
            }
        }

        vm.recent.forEachIndexed { idx, shelf ->
            item("recent" + shelf.section.key) {
                val rowState = rememberLazyListState()
                ShelfRow("Recently Added in ${shelf.section.title}", rowState, Modifier.introRise(vm, 3 + idx)) {
                    items(shelf.items, key = { "r" + shelf.section.key + it.ratingKey }) { item ->
                        PosterCard(
                            item = item,
                            imageUrl = vm.image(item.poster, 300, 450),
                            modifier = Modifier.remembersFocus("r" + shelf.section.key + item.ratingKey, mem),
                            onFocus = { vm.spotlight = item },
                            onClick = { vm.details(item) },
                            onLongClick = { vm.menuFor = item },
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
private fun AddTile(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(Modifier.width(200.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Card(
            onClick = onClick,
            modifier = modifier.width(200.dp).height(112.dp),
            shape = CardDefaults.shape(Tok.CardShape),
            colors = CardDefaults.colors(containerColor = Tok.Pill, focusedContainerColor = androidx.compose.ui.graphics.Color.White),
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

@Composable
private fun PlexStatus(vm: ShelfViewModel) {
    val state = vm.plexState
    val (msg, action) = when (state) {
        is PlexState.Ready -> "Nothing in progress. Start something in Plex and it shows up here." to null
        PlexState.Connecting, PlexState.Unknown -> "Connecting to Plex…" to null
        is PlexState.Error -> "Plex: ${state.message}" to ("Retry" to { vm.retry() })
        else -> "Connect Plex to see what you're watching." to ("Connect Plex" to { vm.push(Screen.Login) })
    }
    Row(
        Modifier.padding(start = Tok.Edge, top = 8.dp, bottom = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(msg, color = Tok.Text2, fontSize = 17.sp)
        if (action != null) ActionButton(action.first, Modifier.remembersFocus("plex-action", vm.focus), onClick = action.second)
    }
}

// ---------------------------------------------------------------- library tabs

private val SORTS = listOf("Recently Added" to "addedAt:desc", "A–Z" to "titleSort", "Release Date" to "originallyAvailableAt:desc")

@Composable
fun LibraryTab(vm: ShelfViewModel, type: String) {
    val grid = rememberLazyGridState()
    var sort by remember(type) { mutableStateOf(SORTS[0].second) }
    val cacheKey = "$type|$sort"
    val items = vm.libraryCache[cacheKey]
    var error by remember(cacheKey) { mutableStateOf<String?>(null) }
    val mem = vm.focus

    LaunchedEffect(cacheKey, vm.sections, vm.server, vm.dataVersion) {
        if (vm.server != null && vm.sections.isNotEmpty()) {
            try {
                vm.libraryCache[cacheKey] = vm.loadLibrary(type, sort)
                error = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    LaunchedEffect(items) {
        val first = items?.firstOrNull() ?: return@LaunchedEffect
        if (items.none { it.ratingKey == vm.spotlight?.ratingKey }) vm.spotlight = first
    }

    Column(Modifier.fillMaxSize()) {
    // Same top anchor as Home, so the title doesn't move between tabs; shorter, to fit the grid.
    SpotlightHero(vm, LIBRARY_HERO_HEIGHT, summaryLines = 2)
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberRowSnap(18.dp)) {
    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Fixed(7),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Tok.Edge, end = Tok.Edge, top = 6.dp, bottom = 400.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item("sorts", span = { GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)) {
                SORTS.forEach { (label, key) ->
                    Pill(label, selected = sort == key, modifier = Modifier.remembersFocus("sort$key", mem)) { sort = key }
                }
            }
        }
        when {
            vm.server == null -> item("none", span = { GridItemSpan(maxLineSpan) }) {
                Text("Connect Plex in Settings to browse your library.", color = Tok.Text2, fontSize = 17.sp)
            }
            error != null -> item("err", span = { GridItemSpan(maxLineSpan) }) {
                Text("Couldn't load library: $error", color = Tok.Text2, fontSize = 17.sp)
            }
            items == null -> item("loading", span = { GridItemSpan(maxLineSpan) }) {
                Text("Loading…", color = Tok.Text3, fontSize = 17.sp)
            }
            else -> items(items, key = { "g" + it.ratingKey }) { item ->
                PosterCard(
                    item = item,
                    imageUrl = vm.image(item.poster, 300, 450),
                    width = null,
                    modifier = Modifier.remembersFocus("g" + item.ratingKey, mem, isDefault = item == items.first()),
                    onFocus = { vm.spotlight = item },
                    onClick = { vm.details(item) },
                    onLongClick = { vm.menuFor = item },
                )
            }
        }
    }
    }
    }
}

/** Lets a full-span grid header ignore the grid's horizontal content padding. */
private fun Modifier.layoutOffsetEdge(): Modifier = this.then(
    Modifier.layout { measurable, constraints ->
        val extra = (Tok.Edge * 2).roundToPx()
        val placeable = measurable.measure(
            constraints.copy(maxWidth = constraints.maxWidth + extra, minWidth = constraints.minWidth + extra)
        )
        layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
    }
)
