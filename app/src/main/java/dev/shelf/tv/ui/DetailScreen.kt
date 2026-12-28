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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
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
    val mem = vm.focus
    val here = Screen.Detail(ratingKey).toString()
    // Opened anew: the page starts at its top, on Play. Come back to (from the player, a trailer, Search): as it was left.
    val anew = LocalHeroHandoff.current?.anew != false
    LaunchedEffect(ratingKey) { if (anew && vm.screen.toString() == here && !mem.userMoved()) { mem.forget(here); mem.pending = FocusMemory.DEFAULT } }
    // The pill that is selected/focused right now; the episodes below follow it after a short settle. Back on a pill or an
    // episode it is the season left (its data follows); elsewhere the one of the episode to watch next.
    val seasonLeft = rememberSaveable(ratingKey) { arrayOfNulls<String>(1) }
    var season by remember(ratingKey) {
        val inSeason = !anew && mem.lastKey(here)?.let { k -> k.startsWith("s") || k.startsWith("e") } == true
        mutableStateOf(if (inSeason) seasonLeft[0]?.let { key -> PlexItem(ratingKey = key, type = "season", title = "") } else null)
    }
    season?.let { s -> seasonLeft[0] = s.ratingKey }
    // Episodes on screen and the season they belong to: they stay until the next season's arrive.
    var episodes by remember(ratingKey) { mutableStateOf<List<PlexItem>?>(null) }
    var episodesSeason by remember(ratingKey) { mutableStateOf<String?>(null) }
    // Per season for the life of the page: season ratingKey -> (dataVersion it was read at, episodes).
    val episodeCache = remember(ratingKey) { HashMap<String, Pair<Int, List<PlexItem>>>() }
    var focusedEp by remember(ratingKey) { mutableStateOf<PlexItem?>(null) }
    var failed by remember(ratingKey) { mutableStateOf(false) }
    // The title (and a show's seasons) have been asked of Plex at least once, whatever came back.
    var loadDone by remember(ratingKey) { mutableStateOf(false) }
    /** Counts the presses on Try Again, on a page that has nothing to show. */
    var tries by remember(ratingKey) { mutableIntStateOf(0) }
    // The server did not answer for the show (its data or its seasons), and for the season on screen.
    var showMissed by remember(ratingKey) { mutableStateOf(false) }
    var seasonMissed by remember(ratingKey) { mutableStateOf<String?>(null) }
    // The dataVersion all of it was last read at: what did not load is read again when the server is back, the rest is not.
    val readAt = remember(ratingKey) { intArrayOf(-1) }
    val page = rememberLazyListState()
    val seasonRow = rememberLazyListState()
    val seasonFocus = rememberRowFocus(season?.let { s -> "s" + s.ratingKey })
    val episodeFocus = rememberRowFocus()
    // Before the first layout: what the page was left like the last time is not for this one.
    // The season row too: it is entered on the season shown (the one with the episode to watch next), not on the pill left last time.
    remember(ratingKey) { if (anew) { page.requestScrollToItem(0); episodeFocus.last.value = null; seasonFocus.last.value = null }; ratingKey }

    LaunchedEffect(ratingKey, vm.dataVersion, vm.serverBack, tries) {
        val version = vm.dataVersion
        if (readAt[0] == version) return@LaunchedEffect
        var whole = true
        var gone = false
        val loaded = loadOrNull(failed = { gone = notThere(it) }) { vm.loadItem(ratingKey) }
        if (loaded != null) {
            item = loaded
            vm.spotlight = loaded
        } else {
            whole = false
            if (item?.let(vm::isDeleted) == true) gone = true // hidden by Shelf before the server has noticed
            if (item == null) {
                failed = true
                loadDone = true
                if (!gone) vm.loadFailed()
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
        showMissed = !whole
        // A server that has no such title (any more) did answer: there is nothing to ask again for.
        if (whole) readAt[0] = version else if (!gone) vm.loadFailed()
    }
    LaunchedEffect(season?.ratingKey, vm.dataVersion, vm.serverBack) {
        val s = season ?: return@LaunchedEffect
        val cached = episodeCache[s.ratingKey]
        if (cached != null) {
            episodes = cached.second
            episodesSeason = s.ratingKey
            seasonMissed = null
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
            seasonMissed = if (fresh == null) s.ratingKey else null
        }
    }

    // The visible season's episodes get their own IMDb scores; a season or page change cancels what is still running.
    LaunchedEffect(episodes) { episodes?.let { vm.loadEpisodeScores(it) } }

    val it = item
    if (it == null) return NothingToShow(vm, failed) { failed = false; tries++ }

    val next: PlexItem? = when {
        // Until the show itself was asked, the season on screen does not say what comes next in the series.
        it.isShow -> it.onDeck?.metadata?.firstOrNull()
            ?: episodes?.takeIf { loadDone }?.let { eps -> eps.firstOrNull { e -> !e.watched } ?: eps.firstOrNull() }
        else -> it
    }
    // Everything was asked: a Play that still has nothing to play (a show without episodes, or Plex failing) says so.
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

    val resume = (next?.viewOffset ?: 0L) > 0L
    val markable = it.isMovie || it.isShow
    // For choosing what to watch and for tidying up after it, so not once it is started: then Start Over and the progress are here.
    val hasTrailer = markable && !resume && !vm.knownTrailer(it).isNullOrEmpty()
    val deletable = vm.mayDelete(it)
    // What the page is made of, top to bottom: a tile that leaves (another season's episodes, a button that no longer applies)
    // hands the focus on.
    val entry = (episodes?.firstOrNull { e -> e.ratingKey == next?.ratingKey } ?: episodes?.firstOrNull())?.let { e -> "e" + e.ratingKey }
    episodeFocus.entry = entry
    KeepFocus(
        vm,
        listOf(
            FocusRow("buttons", listOfNotNull("play", "restart".takeIf { resume }, "watched".takeIf { markable }, "trailer".takeIf { hasTrailer }, "wlist".takeIf { markable && !resume && listed != null }, "delete".takeIf { deletable })),
            FocusRow("seasons", if (seasons.size > 1) seasons.map { s -> "s" + s.ratingKey } else emptyList(), season?.takeIf { seasons.size > 1 }?.let { s -> "s" + s.ratingKey }),
            FocusRow("episodes", episodes.orEmpty().map { e -> "e" + e.ratingKey }, entry),
        ),
    )
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val leaving = LocalHeroHandoff.current?.leaving
    // The Play button's OK, and the remote's Play wherever the focus is on the page (on an episode's card: that episode).
    val playNext = {
        if (vm.justAfterTrailer(ratingKey)) Unit
        else if (next != null) vm.play(next)
        else if (settled) vm.say(noEpisodeLine(it.title, missed = showMissed || seasonMissed != null, serverName(vm)))
    }

    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides CalmScroll) {
    LazyColumn(Modifier.fillMaxSize().onPlayKey(vm, playNext), state = page, contentPadding = PaddingValues(bottom = 60.dp)) {
        item("info") {
            val badges = (if (it.isShow) next?.qualityBadges() else it.qualityBadges()).orEmpty()
            // The buttons alone are in view while the title above them is cut off: with the focus on them the whole header is.
            val header = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            Box(Modifier.bringIntoViewRequester(header)) {
            // Scrolled, the title is not where Home's header has it: it goes with the rest instead of staying over the tab bar.
            TitleHeader(vm, it, rise, badges, width = 900.dp, titleGone = {
                leaving?.invoke() == true && (page.firstVisibleItemIndex > 0 || page.firstVisibleItemScrollOffset > 0)
            }) {
                Row(
                    modifier = rise(3).onFocusChanged { f -> if (f.hasFocus) scope.launch { header.bringIntoView() } },
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Always here and always the one focus starts on, also before the show's next episode is known.
                    ActionButton(
                        listOfNotNull(if (resume) "Resume" else "Play", next?.episodeLabel).joinToString("  "),
                        Modifier.remembersFocus("play", mem, isDefault = true),
                        primary = true,
                        icon = Icons.Filled.PlayArrow,
                        onClick = playNext,
                    )
                    if (next != null && resume) {
                        ActionButton("Start Over", Modifier.remembersFocus("restart", mem)) { vm.play(next, fromStart = true) }
                    }
                    if (markable) {
                        // A film at once; a show asks first (menuActions).
                        ActionButton(
                            if (it.watched) "Mark Unwatched" else "Mark Watched",
                            Modifier.remembersFocus("watched", mem),
                            toggles = true,
                        ) { vm.menuActions(it).firstOrNull { a -> a.label.startsWith("Mark") }?.run?.invoke() }
                        if (!resume) {
                            if (hasTrailer) {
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
                        // The last one, and it only asks.
                        if (deletable) ActionButton("Delete", Modifier.remembersFocus("delete", mem)) { vm.askDelete(it) }
                    }
                    if (next != null && resume) {
                        Box(Modifier.width(220.dp)) {
                            Column {
                                ProgressBar(next.progress, Modifier.width(220.dp))
                                Spacer(Modifier.height(6.dp))
                                Text(remaining(next) ?: "", color = Tok.Text2, fontSize = 14.sp)
                            }
                        }
                    }
                }
                if (deletable) DeleteLine(vm, it, rise(3))
            }
            }
        }

        if (it.isShow && seasons.size > 1) {
            item("seasons") {
                LaunchedEffect(season?.ratingKey, seasons) {
                    val idx = seasons.indexOfFirst { x -> x.ratingKey == season?.ratingKey }
                    if (idx >= 0 && seasonRow.layoutInfo.visibleItemsInfo.none { v -> v.index == idx }) seasonRow.scrollToItem(idx)
                }
                androidx.compose.runtime.CompositionLocalProvider(LocalRowFocus provides seasonFocus) {
                LazyRow(
                    state = seasonRow,
                    modifier = rise(4).padding(top = 40.dp).restoresRowFocus(seasonFocus),
                    contentPadding = PaddingValues(horizontal = Tok.Edge),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(seasons, key = { s -> "s" + s.ratingKey }) { s ->
                        val sel = s.ratingKey == season?.ratingKey
                        Pill(
                            s.title,
                            selected = sel,
                            modifier = Modifier
                                .remembersFocus("s" + s.ratingKey, mem)
                                .onFocusChanged { f -> if (f.isFocused) season = s },
                        ) { season = s }
                    }
                }
                }
            }
        }

        if (it.isShow) {
            item("episodes") {
                val rowState = rememberLazyListState()
                // A new season starts at its first episode (or the one to watch next). The card the person is on (or comes back to)
                // stays in view whatever comes next meanwhile; a refresh of the same season keeps the scroll.
                LaunchedEffect(episodesSeason, next?.ratingKey) {
                    val keys = episodes?.map { e -> "e" + e.ratingKey } ?: return@LaunchedEffect
                    val on = keys.indexOf(mem.place(here))
                    if (on < 0) rowState.scrollToItem(keys.indexOf(entry).coerceAtLeast(0))
                    else if (rowState.layoutInfo.visibleItemsInfo.none { v -> v.index == on }) rowState.scrollToItem(on)
                }
                // A focused card alone is "visible" while its title and the summary sit below the screen:
                // bring the whole block (cards, titles, summary) into view instead.
                val blockView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                Column(rise(5).padding(top = if (seasons.size > 1) 8.dp else 40.dp)
                    .bringIntoViewRequester(blockView)) {
                    // The page's CalmScroll stops 48px short of the row start on the way back; rows glide like Home's.
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides EdgeGlide, LocalRowFocus provides episodeFocus) {
                        Box {
                        if (episodes?.isEmpty() == true) Text(
                            emptySeasonLine(missed = seasonMissed != null, serverName(vm)),
                            color = Tok.Text2, fontSize = 17.sp, modifier = Modifier.padding(start = Tok.Edge, top = 24.dp),
                        )
                        LazyRow(
                            state = rowState,
                            // Room for the cards before they arrive: the page below does not collapse and regrow.
                            modifier = Modifier.heightIn(min = EPISODE_ROW_HEIGHT).restoresRowFocus(episodeFocus),
                            contentPadding = PaddingValues(horizontal = Tok.Edge, vertical = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                        ) {
                            items(episodes.orEmpty(), key = { e -> "e" + e.ratingKey }) { e ->
                                EpisodeCard(
                                    e,
                                    vm.image(e.thumb, 560, 316),
                                    Modifier.remembersFocus("e" + e.ratingKey, mem).onPlayKey(vm) { vm.play(e) },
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

/** What is said of a delete, in room of its own below the buttons: nothing moves when it comes and goes. */
@Composable
private fun DeleteLine(vm: ShelfViewModel, film: PlexItem, modifier: Modifier) {
    Spacer(Modifier.height(14.dp))
    Box(modifier.width(720.dp).height(66.dp)) {
        Text(vm.deleteLine(film), color = Tok.Text2, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** In place of a season's episodes. Only an answer says there are none: a server that did not give one is asked again. */
internal fun emptySeasonLine(missed: Boolean, server: String): String =
    if (missed) "$server did not answer. Shelf keeps trying." else "This season has no episodes."

/** Play on a show's page with nothing to play, once everything was asked. */
internal fun noEpisodeLine(show: String, missed: Boolean, server: String): String =
    if (missed) "$server did not answer. The episodes of $show are not here yet." else "$show has no episode to play."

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
 * [titleGone] (read while drawing): the name is not to be seen, though the page is still on top.
 */
@Composable
internal fun TitleHeader(
    vm: ShelfViewModel,
    item: PlexItem,
    rise: (Int) -> Modifier,
    badges: List<String> = emptyList(),
    width: Dp = 640.dp,
    titleGone: () -> Boolean = { false },
    actions: @Composable () -> Unit,
) {
    Column(Modifier.padding(start = Tok.Edge, top = TOP_BAR_HEIGHT + HERO_TOP, end = Tok.Edge).width(width)) {
        Column(Modifier.width(640.dp).keepsRoom(vm, item.ratingKey)) {
            Box(Modifier.graphicsLayer { fadeWithoutBuffer(if (titleGone()) 0f else 1f) }) {
                TitleArt(item.title, vm.logo(item), 44.sp, logoHeight = HERO_LOGO_HEIGHT)
            }
            Spacer(Modifier.height(8.dp))
            Box(rise(0)) { MetaRow(vm.imdb(item), metaLine(item, watched = vm.watchlist.watchedOnline(item))) }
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

/** The height of a library title's header is told, and the page that takes its place is given it at least ([ShelfViewModel.headerRoom]). */
private fun Modifier.keepsRoom(vm: ShelfViewModel, key: String) = layout { content, limits ->
    val least = if (isCatalogKey(key)) vm.headerRoom[key] ?: 0 else 0
    val placed = content.measure(limits.copy(minHeight = least.coerceIn(limits.minHeight, limits.maxHeight)))
    if (!isCatalogKey(key)) vm.headerRoom[key] = placed.height
    layout(placed.width, placed.height) { placed.place(0, 0) }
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
