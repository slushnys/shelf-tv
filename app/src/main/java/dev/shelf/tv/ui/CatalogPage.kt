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
    // Something did not answer (the library, plex.tv, Seerr), or the library does not list the download yet: asked again for
    // as long as the page waits for it.
    val waiting = list.downloadState(key).let { it == DownloadState.Checking || it == DownloadState.Downloaded }
    LaunchedEffect(key, waiting, vm.foreground) {
        while (waiting && vm.foreground) {
            delay(RETRY_MS)
            list.lookUp(key)
        }
    }
    LaunchedEffect(item) { vm.spotlight = item }
    LaunchedEffect(key, item.guid) { vm.trailerUrl(item) }

    val state = list.downloadState(key)
    val held = list.heldItem(key)
    val label = downloadLabel(state, item.isShow)
    val onList = list.onList(key)

    // Download went (no Seerr after all): its focus goes to the first button.
    LaunchedEffect(label == null) {
        val screen = Screen.Detail(key).toString()
        if (label != null || mem.lastKey(screen) != "download") return@LaunchedEffect
        mem.gone(screen, "download", "trailer")
        if (vm.screen == Screen.Detail(key) && vm.menuFor == null) mem.pending = "trailer"
    }

    TitleHeader(vm, item, rise, width = 900.dp) {
        Row(
            // The remote's Play: the title itself once the library has it, else its trailer.
            modifier = rise(3).onPlayKey(vm) { if (state == DownloadState.InLibrary && held != null) vm.open(held) else vm.playTrailer(item, fromPage = true) },
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            // Always here and always the one focus starts on: a second quick OK on a poster never reaches Download.
            ActionButton(
                vm.trailerWay(item).label,
                Modifier.remembersFocus("trailer", mem, isDefault = true),
                primary = true,
                icon = Icons.Filled.PlayArrow,
            ) { vm.playTrailer(item, fromPage = true) }
            if (label != null) {
                ActionButton(label, Modifier.remembersFocus("download", mem), toggles = true) {
                    if (state == DownloadState.InLibrary) held?.let { if (item.isShow) vm.details(it) else vm.play(it) }
                    else if (downloadPressable(state)) vm.download(item)
                }
            }
            ActionButton(
                if (onList) "Remove from Watchlist" else "Add to Watchlist",
                Modifier.remembersFocus("wlist", mem),
                toggles = true,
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
