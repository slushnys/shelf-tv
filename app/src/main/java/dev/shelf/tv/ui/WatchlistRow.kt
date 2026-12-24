package dev.shelf.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text

/** Home's Watchlist: every title of the Plex Watchlist in its order, then the way to find more. */
@Composable
fun WatchlistRow(vm: ShelfViewModel, state: LazyListState, modifier: Modifier = Modifier) {
    val list = vm.watchlist
    val mem = vm.focus
    val items = list.items
    val added = rememberAddedKeys(items) { watchlistTile(it.ratingKey) }
    // A title added elsewhere arrives in front: a row resting at its start shows it.
    val first = items.firstOrNull()?.ratingKey
    val firstSeen = remember { arrayOf(first) }
    if (firstSeen[0] != first) {
        firstSeen[0] = first
        // Read without observing: a scroll must not recompose the row.
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
        }
    }
    val reveal = vm.revealInWatchlist
    LaunchedEffect(reveal) {
        if (reveal == null) return@LaunchedEffect
        val at = list.items.indexOfFirst { it.ratingKey == reveal }
        if (at >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == at }) state.scrollToItem(at)
        vm.revealInWatchlist = null
    }
    ShelfRow(if (list.signInAgain) "Watchlist - sign in to Plex again in Settings" else "Watchlist", state, modifier) {
        items(items, key = { watchlistTile(it.ratingKey) }) { title ->
            val held = list.heldItem(title.ratingKey)
            val shown = held ?: title
            var focused by remember { mutableStateOf(false) }
            // The hero follows what is learnt about the title while focus rests on it.
            LaunchedEffect(shown, focused) { if (focused) vm.spotlight = shown }
            PosterCard(
                item = shown,
                imageUrl = vm.image(title.poster ?: held?.poster, 300, 450),
                badge = tileBadge(held, list.downloadState(title.ratingKey)),
                modifier = motion(added, watchlistTile(title.ratingKey))
                    .remembersFocus(watchlistTile(title.ratingKey), mem)
                    .onFocusChanged { focused = it.isFocused },
                onFocus = { vm.spotlight = shown },
                onClick = { vm.details(shown) },
                onLongClick = { vm.openMenu(shown, okPlays = false) },
            )
        }
        item(FIND_TILE) { FindTile(Modifier.remembersFocus(FIND_TILE, mem), motion()) { vm.push(Screen.Search) } }
        if (items.isEmpty()) item("wl-empty") {
            Column(Modifier.width(560.dp).height(225.dp), verticalArrangement = Arrangement.Center) {
                val empty = list.loaded && !list.signInAgain
                Text(
                    when {
                        empty -> "Your Watchlist is empty"
                        list.signInAgain -> "Sign in to Plex again in Settings to read your Watchlist."
                        list.unreachable -> "Can't reach Plex to read your Watchlist."
                        else -> "Reading your Watchlist"
                    },
                    color = Tok.Text2, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                )
                if (empty) {
                    Spacer(Modifier.height(8.dp))
                    Text("Add movies in the Plex app on your phone and they show up here. Or press OK and say a title.", color = Tok.Text3, fontSize = 15.sp)
                }
            }
        }
    }
}

/** A poster-sized tile that opens Search. */
@Composable
private fun FindTile(modifier: Modifier, itemModifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = itemModifier.then(modifier).width(150.dp).height(225.dp),
        shape = CardDefaults.shape(Tok.CardShape),
        colors = CardDefaults.colors(containerColor = Tok.Pill, focusedContainerColor = Color.White),
        scale = CardDefaults.scale(focusedScale = 1.06f, pressedScale = 0.95f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Search, null, modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(10.dp))
                Text("Find a Movie", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * A Watchlist tile that leaves the row while it is the one Home remembers (removed here, on its page or on the phone)
 * hands focus to its neighbour, never to the top of Home. Its own scope: only a change of the list runs it.
 */
@Composable
fun KeepWatchlistFocus(vm: ShelfViewModel) {
    val keys = if (vm.watchlist.visible) vm.watchlist.items.map { watchlistTile(it.ratingKey) } else emptyList()
    val mem = vm.focus
    val before = remember { arrayOfNulls<List<String>>(1) }
    val moveTo = remember { arrayOfNulls<String>(1) }
    val home = Screen.Home.toString()
    // Worked out while composing: the row drops the tile later, and whatever takes focus then would be remembered instead.
    val was = before[0]
    if (was != null && was != keys) {
        val last = mem.lastKey(home)
        if (last != null && last.startsWith("wl:") && last !in keys) {
            val next = focusAfterRemoval(was, last, keys.toHashSet())
            mem.gone(home, last, next)
            moveTo[0] = next
        }
    }
    before[0] = keys
    LaunchedEffect(keys) {
        val next = moveTo[0] ?: return@LaunchedEffect
        moveTo[0] = null
        if (vm.screen == Screen.Home && vm.menuFor == null) mem.pending = next
    }
}
