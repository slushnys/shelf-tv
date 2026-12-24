package dev.shelf.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import dev.shelf.tv.server.ServerKind
import kotlinx.coroutines.delay

private const val RETRY_MS = 8_000L

/** The page of a title that is not (known to be) in the library: its trailer, Download, and the Watchlist. */
@Composable
fun CatalogPage(vm: ShelfViewModel, key: String) {
    val list = vm.watchlist
    val mem = vm.focus
    val item = list.title(key)
    val rise = rememberRise(key)
    // Details, the library's answer and Seerr's: again after anything that changed the library.
    LaunchedEffect(key, vm.dataVersion) { list.lookUp(key) }
    if (item == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (list.failedToLoad(key)) "Couldn't load this title." else "", color = Tok.Text2, fontSize = 18.sp)
        }
        return
    }
    // Something did not answer (the library, plex.tv, Seerr): asked again for as long as the page waits for it.
    val waiting = list.downloadState(key) == DownloadState.Checking
    LaunchedEffect(key, waiting, vm.foreground) {
        while (waiting && vm.foreground) {
            delay(RETRY_MS)
            list.lookUp(key)
        }
    }
    LaunchedEffect(item) { vm.spotlight = item }
    LaunchedEffect(key, item.guid) { vm.trailerUrl(item) }

    val trailer = vm.knownTrailer(item) // null: not looked up yet, the button is there all the same
    val youtube = if (trailer == "") list.youtubeTrailer(key) else null
    val hasTrailer = trailer != "" || youtube != null
    val state = list.downloadState(key)
    val held = list.heldItem(key)
    val label = downloadLabel(state, item.isShow)
    val onList = list.onList(key)

    // A button that went (no trailer after all, no Download without Seerr) hands its focus to the first one left.
    val buttons = listOfNotNull("trailer".takeIf { hasTrailer }, "download".takeIf { label != null }, "wlist")
    LaunchedEffect(buttons) {
        val screen = Screen.Detail(key).toString()
        val last = mem.lastKey(screen) ?: return@LaunchedEffect
        if (last in buttons) return@LaunchedEffect
        mem.gone(screen, last, buttons.first())
        if (vm.screen == Screen.Detail(key) && vm.menuFor == null) mem.pending = buttons.first()
    }

    TitleHeader(vm, item, rise, width = 900.dp) {
        Row(modifier = rise(3), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (hasTrailer) {
                ActionButton(
                    if (youtube != null) "Trailer on YouTube" else "Trailer",
                    Modifier.remembersFocus("trailer", mem, isDefault = true),
                    primary = true,
                    icon = Icons.Filled.PlayArrow,
                ) { if (youtube != null) vm.openYoutube(youtube) else vm.openTrailer(item, fromPage = true) }
            }
            if (label != null) {
                ActionButton(label, Modifier.remembersFocus("download", mem, isDefault = !hasTrailer), primary = !hasTrailer) {
                    if (vm.justAfterTrailer(key)) return@ActionButton
                    if (state == DownloadState.InLibrary) held?.let { if (item.isShow) vm.details(it) else vm.play(it) }
                    else if (downloadPressable(state)) vm.download(item)
                }
            }
            ActionButton(
                if (onList) "Remove from Watchlist" else "Add to Watchlist",
                Modifier.remembersFocus("wlist", mem, isDefault = !hasTrailer && label == null),
            ) { list.setListed(item, !onList) }
        }
        Spacer(Modifier.height(14.dp))
        // Fixed height: nothing moves when the line changes.
        Box(rise(3).width(640.dp).height(44.dp)) {
            Text(
                statusLine(
                    state, list.link, list.host, list.quality(item.isShow),
                    autoRequest = list.autoRequestFor(item.isShow),
                    onList = onList,
                    server = if (vm.prefs.activeBackend == ServerKind.JELLYFIN) "Jellyfin" else "Plex",
                    libraryFailed = list.matchFailed || vm.server == null,
                    detailsFailed = list.failedToLoad(key),
                ),
                color = Tok.Text2, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
