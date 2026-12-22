package dev.shelf.tv.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import dev.shelf.tv.plex.PlexItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** One card of the player's episode strip: the episode and its label ("E3 · Title", "S6 · E1 · Title" from another season). */
internal class StripEntry(val item: PlexItem, val label: String)

/** Height of the strip's row (cards, their titles and the room the focus scale needs). The progress bar moves up by about this much. */
internal val STRIP_HEIGHT = 236.dp

private val STRIP_CARD_WIDTH = 256.dp
private val STRIP_CARD_HEIGHT = 144.dp

/**
 * The current season in order, for the strip under the player's progress bar. At a season's edge the neighbouring
 * season's last/first episode joins it, the same boundaries as [ShelfViewModel.previousEpisode]/[ShelfViewModel.nextEpisode]
 * (Specials are never stepped into backwards). Empty when there is nothing to show; the requests run off the main thread.
 */
internal suspend fun loadEpisodeStrip(vm: ShelfViewModel, ep: PlexItem): List<StripEntry> {
    val s = vm.server ?: return emptyList()
    val seasonKey = ep.parentRatingKey ?: return emptyList()
    val c = vm.clientFor(s)
    return try {
        val eps = c.children(s, seasonKey).filter { e -> e.isEpisode }
        if (eps.none { e -> e.ratingKey == ep.ratingKey }) return emptyList()
        val at = ep.index ?: 0
        val atStart = eps.none { e -> (e.index ?: 0) < at }
        val atEnd = eps.none { e -> (e.index ?: 0) > at }
        val seasonNo = ep.parentIndex ?: 0
        var before: StripEntry? = null
        var after: StripEntry? = null
        val showKey = ep.grandparentRatingKey
        if ((atStart || atEnd) && showKey != null) {
            val seasons = c.children(s, showKey).filter { e -> e.isSeason }
            if (atStart) {
                seasons.filter { e -> (e.index ?: 0) > 0 }.lastOrNull { e -> (e.index ?: 0) < seasonNo }?.let { prev ->
                    c.children(s, prev.ratingKey).lastOrNull { e -> e.isEpisode }?.let { e -> before = StripEntry(e, otherSeasonLabel(prev, e)) }
                }
            }
            if (atEnd) {
                seasons.firstOrNull { e -> (e.index ?: 0) > seasonNo }?.let { next ->
                    c.children(s, next.ratingKey).firstOrNull { e -> e.isEpisode }?.let { e -> after = StripEntry(e, otherSeasonLabel(next, e)) }
                }
            }
        }
        listOfNotNull(before) + eps.map { e -> StripEntry(e, listOfNotNull(e.index?.let { n -> "E$n" }, e.title).joinToString(" · ")) } + listOfNotNull(after)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
}

private fun otherSeasonLabel(season: PlexItem, e: PlexItem): String =
    listOfNotNull("S${season.index ?: e.parentIndex ?: ""}", e.index?.let { n -> "E$n" }, e.title).joinToString(" · ")

/** Index of the card focus lands on: the next episode's, or the playing one's when it is the last. */
internal fun stripEntryIndex(entries: List<StripEntry>, playingKey: String): Int {
    val playing = entries.indexOfFirst { e -> e.item.ratingKey == playingKey }.coerceAtLeast(0)
    return if (playing + 1 < entries.size) playing + 1 else playing
}

/**
 * The row of episode cards. Focus is driven from the player's key handler: it puts focus on [entryFocus] (the card at
 * [stripEntryIndex]), consumes Up/Down/Back, and lets ←/→ walk the cards; the group never lets focus out. [onRowFocus]
 * reports whether a card holds focus. The row starts one card before the entry, so landing on it does not scroll.
 */
@Composable
internal fun EpisodeStrip(
    vm: ShelfViewModel,
    entries: List<StripEntry>,
    playingKey: String,
    entryFocus: FocusRequester,
    onRowFocus: (Boolean) -> Unit,
    onPick: (PlexItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entry = stripEntryIndex(entries, playingKey)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (entry - 1).coerceAtLeast(0))
    // The card that rests focus for a moment gets its metadata warmed (the prefetch cache holds 4: not on every step of a held key).
    var focused by remember { mutableStateOf<PlexItem?>(null) }
    LaunchedEffect(focused) {
        val f = focused ?: return@LaunchedEffect
        if (f.ratingKey == playingKey) return@LaunchedEffect
        delay(250)
        vm.prefetchPlayable(f)
    }
    // A row that goes (controls hidden, episode switched) must not leave the screen thinking a card has focus.
    DisposableEffect(Unit) { onDispose { onRowFocus(false) } }
    CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides EdgeGlide) {
        LazyRow(
            state = state,
            modifier = modifier
                .fillMaxWidth()
                .onFocusChanged { f -> onRowFocus(f.hasFocus) }
                .focusProperties { onExit = { cancelFocusChange() } }
                .focusGroup(),
            contentPadding = PaddingValues(horizontal = Tok.Edge, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            items(entries, key = { s -> "s" + s.item.ratingKey }) { s ->
                val e = s.item
                val playing = e.ratingKey == playingKey
                EpisodeCard(
                    e,
                    vm.image(e.thumb, 560, 316),
                    if (e.ratingKey == entries[entry].item.ratingKey) Modifier.focusRequester(entryFocus) else Modifier,
                    onFocus = { focused = e },
                    onClick = { onPick(e) },
                    width = STRIP_CARD_WIDTH,
                    height = STRIP_CARD_HEIGHT,
                    label = s.label,
                    caption = if (playing) "Now Playing" else remaining(e) ?: "",
                    captionColor = if (playing) Tok.Text else Tok.Text3,
                    marks = !playing,
                    imdbSlot = true,
                    imdb = if (playing) null else vm.episodeImdb(e), // loaded with the strip (see PlayerScreen)
                )
            }
        }
    }
}
