package dev.shelf.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay

private const val OVERLAY_MS = 4_000L
private val overlayScrim = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))

/** The keys and the few words over a trailer; the picture itself is the backdrop's player, brought to the front (YouTube's: [YoutubeTrailer]). */
@Composable
fun TrailerScreen(vm: ShelfViewModel) {
    // The last one stays while the screen leaves: with it gone the focus would drop at once, land on a poster of the row above
    // and scroll Home there, instead of going to the tile the trailer was opened from.
    val last = remember { arrayOfNulls<TrailerShow>(1) }
    vm.trailer?.let { last[0] = it }
    val show = last[0] ?: return
    show.youtube?.let { return key(show) { YoutubeTrailer(vm, show, it) } } // a player is one show's
    // The second half of the double OK that opened it does not pause it.
    val settled = rememberSettled(Unit)
    var pressed by remember { mutableIntStateOf(0) }
    var overlay by remember { mutableStateOf(true) }
    LaunchedEffect(pressed, show.key) {
        overlay = true
        delay(OVERLAY_MS)
        overlay = false
    }
    Box(
        Modifier
            .fillMaxSize()
            .remembersFocus("trailer-screen", vm.focus, isDefault = true)
            .onPreviewKeyEvent { e ->
                val step = when (e.key) {
                    Key.DirectionRight -> 1
                    Key.DirectionLeft -> -1
                    else -> 0
                }
                val toggle = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.MediaPlayPause
                val media = e.key == Key.MediaPlay || e.key == Key.MediaPause
                if (step == 0 && !toggle && !media && e.key != Key.DirectionUp && e.key != Key.DirectionDown) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                    pressed++
                    if (step != 0) vm.hopTrailer(step)
                    if (toggle && settled()) show.paused = !show.paused
                    if (media) show.paused = e.key == Key.MediaPause
                }
                true
            }
            .focusable(),
    ) {
        FadeVisibility(vm.trailer != null && (overlay || show.paused), Modifier.align(Alignment.BottomStart)) {
            Column(Modifier.fillMaxWidth().background(overlayScrim).padding(start = Tok.Edge, end = Tok.Edge, top = 80.dp, bottom = 40.dp)) {
                Text(show.item.title, color = Tok.Text, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                MetaRow(vm.imdb(show.item), metaLine(show.item))
                Spacer(Modifier.height(16.dp))
                TrailerProgress(show)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(if (show.paused) "Paused" else "", color = Tok.Text2, fontSize = 14.sp)
                    Spacer(Modifier.weight(1f))
                    Text(if (show.next) "Right for the next trailer" else "", color = Tok.Text2, fontSize = 14.sp)
                }
            }
        }
    }
}

/** Its own scope: the position moves a few times a second. */
@Composable
private fun TrailerProgress(show: TrailerShow) {
    ProgressBar(show.progress)
}
