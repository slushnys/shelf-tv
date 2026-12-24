@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.shelf.tv.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.relocation.bringIntoViewRequester
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.isCatalogKey
import dev.shelf.tv.plex.qualityBadges

/** Episode cards (158) + title lines + the row's vertical padding. */
private val EPISODE_ROW_HEIGHT = 236.dp

@Composable
fun DetailScreen(vm: ShelfViewModel, ratingKey: String) {
    // A title known only online has a page of its own; navigation, layers and the backdrop are the same.
    if (isCatalogKey(ratingKey)) return CatalogPage(vm, ratingKey)
    // Start from the tile's data so the header is on screen from the very first frame.
    var item by remember(ratingKey) { mutableStateOf(vm.seedFor(ratingKey)) }
    val rise = rememberRise(ratingKey)
    var seasons by remember(ratingKey) { mutableStateOf<List<PlexItem>>(emptyList()) }
    // The pill that is selected/focused right now; the episodes below follow it after a short settle.
    var season by remember(ratingKey) { mutableStateOf<PlexItem?>(null) }
    // Episodes on screen and the season they belong to: they stay until the next season's arrive.
    var episodes by remember(ratingKey) { mutableStateOf<List<PlexItem>?>(null) }
    var episodesSeason by remember(ratingKey) { mutableStateOf<String?>(null) }
    // Per season for the life of the page: season ratingKey -> (dataVersion it was read at, episodes).
    val episodeCache = remember(ratingKey) { HashMap<String, Pair<Int, List<PlexItem>>>() }
    var focusedEp by remember(ratingKey) { mutableStateOf<PlexItem?>(null) }
    var failed by remember(ratingKey) { mutableStateOf(false) }
    // The title (and a show's seasons) have been asked of Plex at least once, whatever came back.
    var loadDone by remember(ratingKey) { mutableStateOf(false) }
    // The dataVersion all of it was last read at: what did not load is read again when the server is back, the rest is not.
    val readAt = remember(ratingKey) { intArrayOf(-1) }
    val mem = vm.focus
    val seasonFR = remember(ratingKey) { FocusRequester() }
    val episodeFR = remember(ratingKey) { FocusRequester() }
    // A FocusRequester that isn't attached throws when used as a restore fallback.
    val seasonAttached = remember(ratingKey) { booleanArrayOf(false) }
    val episodeAttached = remember(ratingKey) { booleanArrayOf(false) }
    val seasonRow = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(ratingKey, vm.dataVersion, vm.serverBack) {
        val version = vm.dataVersion
        if (readAt[0] == version) return@LaunchedEffect
        var whole = true
        val loaded = loadOrNull { vm.loadItem(ratingKey) }
        if (loaded != null) {
            item = loaded
            vm.spotlight = loaded
        } else {
            whole = false
            if (item == null) {
                failed = true
                loadDone = true
                vm.loadFailed()
                return@LaunchedEffect
            }
        }
        // The seed already knows a show is a show: its seasons load even when the full metadata didn't.
        if ((loaded ?: item)?.isShow == true) {
            val children = loadOrNull { vm.loadChildren(ratingKey) }
            if (children != null) {
                val s = children.filter { it.isSeason }
                seasons = s
                val next = loaded?.onDeck?.metadata?.firstOrNull()
                season = s.firstOrNull { it.ratingKey == season?.ratingKey }
                    ?: s.firstOrNull { it.index == next?.parentIndex }
                    ?: s.firstOrNull { !it.watched && (it.index ?: 0) > 0 }
                    ?: s.firstOrNull()
            } else whole = false
        }
        loadDone = true
        if (whole) readAt[0] = version else vm.loadFailed()
    }
    LaunchedEffect(season?.ratingKey, vm.dataVersion, vm.serverBack) {
        val s = season ?: return@LaunchedEffect
        val cached = episodeCache[s.ratingKey]
        if (cached != null) {
            episodes = cached.second
            episodesSeason = s.ratingKey
            if (cached.first == vm.dataVersion) return@LaunchedEffect // already current
        } else if (episodes != null) {
            delay(280) // focus walking over the pills: only the season it comes to rest on is fetched
        }
        val version = vm.dataVersion
        val fresh = loadOrNull { vm.loadChildren(s.ratingKey) }
        if (fresh != null) episodeCache[s.ratingKey] = version to fresh else vm.loadFailed()
        if (fresh != null || cached == null) {
            episodes = fresh ?: emptyList()
            episodesSeason = s.ratingKey
        }
    }

    // The visible season's episodes get their own IMDb scores; a season or page change cancels what is still running.
    LaunchedEffect(episodes) { episodes?.let { vm.loadEpisodeScores(it) } }

    val it = item
    if (it == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (failed) "Couldn't load this title." else "", color = Tok.Text2, fontSize = 18.sp)
        }
        return
    }

    val next: PlexItem? = when {
        it.isShow -> it.onDeck?.metadata?.firstOrNull()
            ?: episodes?.firstOrNull { e -> !e.watched }
            ?: episodes?.firstOrNull()
        else -> it
    }
    // Nothing to play once loading has settled (a show without episodes, or Plex failing): the page's first
    // button takes focus instead, else focus would stay on the Home tile underneath.
    val settled = loadDone && (!it.isShow || seasons.isEmpty() || episodes != null)
    // Warm what Play will wait for: the metadata of the title it starts (the show's spotlight isn't playable).
    LaunchedEffect(next?.ratingKey, vm.dataVersion) { next?.let { n -> vm.prefetchPlayable(n); vm.prefetchPlexTwin(n) } }
    // And its stream: while this page is the top screen, the first seconds of what Play starts are loaded.
    // The pause lets the page open (and a flick through pages pass) before any work starts, unless the preload
    // that Home's tile started is already this title's: adopting it does no work. The VM drops the
    // preload when the page is left, and a changed resume offset (dataVersion) restarts it.
    val onTop = vm.screen == Screen.Detail(ratingKey)
    LaunchedEffect(onTop, vm.foreground, next?.ratingKey, vm.dataVersion) {
        if (!onTop || !vm.foreground || next == null) return@LaunchedEffect
        if (!vm.holdsPreload(next.ratingKey)) delay(700)
        vm.preloadPlay(ratingKey, next)
    }

    // The Watchlist's title this one is; kept once it was on the list, so Remove can be taken back here.
    var listed by remember(it.ratingKey) { mutableStateOf<PlexItem?>(null) }
    val onWatchlist = if (vm.watchlist.visible) vm.watchlist.listedAs(it) else null
    if (onWatchlist != null && onWatchlist.ratingKey != listed?.ratingKey) listed = onWatchlist
    // Whether there is a Trailer button; the muted one behind the page uses the same answer.
    LaunchedEffect(it.ratingKey, vm.server) { if (it.isMovie || it.isShow) vm.trailerUrl(it) }

    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides CalmScroll) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
        item("info") {
            val badges = (if (it.isShow) next?.qualityBadges() else it.qualityBadges()).orEmpty()
            TitleHeader(vm, it, rise, badges, width = 900.dp) {
                Row(modifier = rise(3), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (next != null) {
                        val resume = (next.viewOffset ?: 0L) > 0L
                        val label = buildString {
                            append(if (resume) "Resume" else "Play")
                            next.episodeLabel?.let { l -> append("  $l") }
                        }
                        ActionButton(
                            label,
                            Modifier.remembersFocus("play", mem, isDefault = true),
                            primary = true,
                            icon = Icons.Filled.PlayArrow,
                        ) { if (!vm.justAfterTrailer(ratingKey)) vm.play(next) }
                        if (resume) {
                            ActionButton("Start Over", Modifier.remembersFocus("restart", mem)) { vm.play(next, fromStart = true) }
                        }
                    }
                    if (it.isMovie || it.isShow) {
                        ActionButton(
                            if (it.watched) "Mark Unwatched" else "Mark Watched",
                            Modifier.remembersFocus("watched", mem, isDefault = next == null && settled),
                            toggles = true,
                        ) { vm.menuActions(it).firstOrNull { a -> a.label.startsWith("Mark") }?.run?.invoke() }
                        // For choosing what to watch and for tidying up after it, so not once it is started: then Start Over and
                        // the progress are here.
                        if ((next?.viewOffset ?: 0L) == 0L) {
                            if (!vm.knownTrailer(it).isNullOrEmpty()) {
                                ActionButton("Trailer", Modifier.remembersFocus("trailer", mem)) { vm.openTrailer(it, fromPage = true) }
                            }
                            listed?.let { title ->
                                val onList = vm.watchlist.onList(title.ratingKey)
                                ActionButton(
                                    if (onList) "Remove from Watchlist" else "Add to Watchlist",
                                    Modifier.remembersFocus("wlist", mem),
                                    toggles = true,
                                ) { vm.watchlist.setListed(title, !onList) }
                            }
                        }
                    }
                    if (next != null && (next.viewOffset ?: 0L) > 0L) {
                        Box(Modifier.width(220.dp)) {
                            Column {
                                ProgressBar(next.progress, Modifier.width(220.dp))
                                Spacer(Modifier.height(6.dp))
                                Text(remaining(next) ?: "", color = Tok.Text2, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        }

        if (it.isShow && seasons.size > 1) {
            item("seasons") {
                LaunchedEffect(season?.ratingKey, seasons) {
                    val idx = seasons.indexOfFirst { x -> x.ratingKey == season?.ratingKey }
                    if (idx >= 0 && seasonRow.layoutInfo.visibleItemsInfo.none { v -> v.index == idx }) seasonRow.scrollToItem(idx)
                }
                LazyRow(
                    state = seasonRow,
                    modifier = rise(4).padding(top = 40.dp).focusRestorerLazy { if (seasonAttached[0]) seasonFR else FocusRequester.Default },
                    contentPadding = PaddingValues(horizontal = Tok.Edge),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(seasons, key = { s -> "s" + s.ratingKey }) { s ->
                        val sel = s.ratingKey == season?.ratingKey
                        Pill(
                            s.title,
                            selected = sel,
                            modifier = Modifier
                                .then(if (sel) Modifier.focusRequester(seasonFR).attachedFlag(seasonAttached) else Modifier)
                                .remembersFocus("s" + s.ratingKey, mem)
                                .onFocusChanged { f -> if (f.isFocused) season = s },
                        ) { season = s }
                    }
                }
            }
        }

        if (it.isShow) {
            item("episodes") {
                val rowState = rememberLazyListState()
                // A new season starts at its first episode (or the one to watch next); a refresh of the same season keeps the scroll.
                LaunchedEffect(episodesSeason, next?.ratingKey) {
                    val idx = episodes?.indexOfFirst { e -> e.ratingKey == next?.ratingKey } ?: -1
                    rowState.scrollToItem(idx.coerceAtLeast(0))
                }
                // A focused card alone is "visible" while its title and the summary sit below the screen:
                // bring the whole block (cards, titles, summary) into view instead.
                val blockView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                Column(rise(5).padding(top = if (seasons.size > 1) 8.dp else 40.dp)
                    .bringIntoViewRequester(blockView)) {
                    // The page's CalmScroll stops 48px short of the row start on the way back; rows glide like Home's.
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides EdgeGlide) {
                        LazyRow(
                            state = rowState,
                            // Room for the cards before they arrive: the page below does not collapse and regrow.
                            modifier = Modifier.heightIn(min = EPISODE_ROW_HEIGHT)
                                .focusRestorerLazy { if (episodeAttached[0]) episodeFR else FocusRequester.Default },
                            contentPadding = PaddingValues(horizontal = Tok.Edge, vertical = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                        ) {
                            val eps = episodes ?: emptyList()
                            val entry = eps.firstOrNull { e -> e.ratingKey == next?.ratingKey } ?: eps.firstOrNull()
                            items(eps, key = { e -> "e" + e.ratingKey }) { e ->
                                EpisodeCard(
                                    e,
                                    vm.image(e.thumb, 560, 316),
                                    Modifier
                                        .then(if (e == entry) Modifier.focusRequester(episodeFR).attachedFlag(episodeAttached) else Modifier)
                                        .remembersFocus("e" + e.ratingKey, mem),
                                    onFocus = { focusedEp = e; scope.launch { blockView.bringIntoView() } },
                                    onClick = { vm.play(e) },
                                    onLongClick = { vm.openMenu(e, okPlays = true) },
                                    // The same card as the player's strip: the episode's IMDb score beside its time.
                                    imdbSlot = true,
                                    imdb = vm.episodeImdb(e),
                                )
                            }
                        }
                    }
                    val f = focusedEp
                    // The focused episode's summary (its score and time are on the card).
                    // Fixed height (3 lines): the summary coming and going moves nothing.
                    Box(Modifier.padding(start = Tok.Edge, end = Tok.Edge, top = 4.dp).width(760.dp).height(63.dp)) {
                        if (f != null && f.parentRatingKey == episodesSeason && !f.summary.isNullOrBlank()) {
                            Text(
                                f.summary,
                                color = Tok.Text2,
                                fontSize = 15.sp,
                                lineHeight = 21.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * What is below a title page's name rises in, staggered ([0] first), as the page "grows" out of Home. Over Home's header
 * the title is shared and stays put; the rest waits until Home's header text has faded out (Home layer fade-out is
 * 260 ms) so two texts never overlap.
 */
@Composable
internal fun rememberRise(key: String): (Int) -> Modifier {
    val reveal = remember(key) { androidx.compose.animation.core.Animatable(0f) }
    val handoff = LocalHeroHandoff.current
    LaunchedEffect(key) {
        delay(if (handoff?.fromHome == true) 260 else 90)
        reveal.animateTo(1f, androidx.compose.animation.core.tween(900, easing = Glide))
    }
    return { i ->
        Modifier.graphicsLayer {
            val t = (reveal.value * 1.8f - i * 0.16f).coerceIn(0f, 1f)
            // Handing back to Home: everything but the title gives way at once to Home's own header.
            fadeWithoutBuffer(if (handoff?.leaving?.invoke() == true) 0f else t)
            translationY = (1f - t) * 24.dp.toPx()
        }
    }
}

/**
 * A title page's header: name, rating line, badges, summary and credits, then [actions]. Same position, size and spacing
 * as the Home header, so title and rating don't move. [width]: what the actions may take; the text stays 640 wide.
 */
@Composable
internal fun TitleHeader(
    vm: ShelfViewModel,
    item: PlexItem,
    rise: (Int) -> Modifier,
    badges: List<String> = emptyList(),
    width: Dp = 640.dp,
    actions: @Composable () -> Unit,
) {
    Column(Modifier.padding(start = Tok.Edge, top = TOP_BAR_HEIGHT + HERO_TOP, end = Tok.Edge).width(width)) {
        Column(Modifier.width(640.dp)) {
            TitleArt(item.title, vm.logo(item), 44.sp, logoHeight = 104.dp)
            Spacer(Modifier.height(8.dp))
            Box(rise(0)) { MetaRow(vm.imdb(item), metaLine(item)) }
            if (badges.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Box(rise(0)) { QualityBadges(badges) }
            }
            item.tagline?.takeIf { t -> t.isNotBlank() }?.let { t ->
                Spacer(Modifier.height(14.dp))
                Text(t, modifier = rise(1), color = Tok.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            item.summary?.takeIf { s -> s.isNotBlank() }?.let { s ->
                Spacer(Modifier.height(10.dp))
                Text(s, modifier = rise(1), color = Tok.Text2, fontSize = 16.sp, lineHeight = 23.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            val credits = listOfNotNull(
                item.roles.take(4).joinToString(", ") { r -> r.tag }.takeIf { s -> s.isNotBlank() }?.let { s -> "Starring $s" },
                item.directors.take(2).joinToString(", ") { d -> d.tag }.takeIf { s -> s.isNotBlank() }?.let { s -> "Directed by $s" },
            )
            if (credits.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                credits.forEach { c -> Text(c, modifier = rise(2), color = Tok.Text3, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Spacer(Modifier.height(26.dp))
        }
        actions()
    }
}

/**
 * The show page's episode card; the player's episode strip uses it too (smaller, with its own label and caption).
 * [marks] = the watched mark and progress bar (off for the episode that is playing).
 */
@Composable
internal fun EpisodeCard(
    e: PlexItem,
    imageUrl: String?,
    modifier: Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    width: Dp = 280.dp,
    height: Dp = 158.dp,
    label: String = "${e.index ?: ""}. ${e.title}",
    caption: String = remaining(e) ?: "",
    captionColor: Color = Tok.Text3,
    marks: Boolean = true,
    /** Reserve a fixed-height caption line for an IMDb score ([imdb], which may arrive late): the player's strip. */
    imdbSlot: Boolean = false,
    imdb: Double? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val tilt = rememberTilt(focused)
    Column(Modifier.width(width)) {
        Card(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier
                .width(width)
                .height(height)
                .onFocusChanged { f -> focused = f.isFocused; if (f.isFocused) onFocus() },
            shape = CardDefaults.shape(Tok.CardShape),
            colors = CardDefaults.colors(containerColor = Tok.Card, focusedContainerColor = Tok.Card),
            scale = CardDefaults.scale(focusedScale = 1.08f, pressedScale = 0.95f),
            border = CardDefaults.border(
                focusedBorder = androidx.tv.material3.Border(
                    androidx.compose.foundation.BorderStroke(2.dp, Color.White.copy(alpha = 0.9f)),
                    shape = Tok.CardShape,
                )
            ),
        ) {
            Box(Modifier.fillMaxSize().sheen(tilt)) {
                AsyncImage(imageUrl, e.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (marks && e.watched) WatchedMark(Modifier.align(Alignment.TopEnd).padding(8.dp))
                if (marks && e.progress > 0f) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(40.dp)
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                    )
                    ProgressBar(e.progress, Modifier.align(Alignment.BottomCenter).padding(12.dp))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            label,
            color = if (focused) Tok.Text else Tok.Text2,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (imdbSlot) {
            // Fixed height: the score arriving late moves nothing.
            Box(Modifier.height(20.dp), contentAlignment = Alignment.CenterStart) {
                if (imdb != null) MetaRow(imdb, caption, fontSize = 13.sp, color = captionColor)
                else Text(caption, color = captionColor, fontSize = 13.sp)
            }
        } else {
            Text(caption, color = captionColor, fontSize = 13.sp)
        }
    }
}

/**
 * focusRestorer whose fallback is only looked up when restoring fails: a requester that is not
 * attached (its tile is scrolled away) throws when asked. The FocusRequester overload takes it up front.
 */
@Suppress("DEPRECATION")
private fun Modifier.focusRestorerLazy(fallback: () -> FocusRequester): Modifier = focusRestorer(onRestoreFailed = fallback)

/** Tracks whether this node is currently in the layout tree (set on placement, cleared on dispose). */
@Composable
private fun Modifier.attachedFlag(flag: BooleanArray): Modifier {
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { flag[0] = false } }
    return this.then(Modifier.onPlaced { flag[0] = true })
}
