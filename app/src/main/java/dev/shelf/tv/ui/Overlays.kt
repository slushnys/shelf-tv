@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.shelf.tv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.shelf.tv.plex.PlexItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Detail rises out of Home's header (and sinks back into it): both layers draw the same title at
 * the same spot, so the title must stay opaque and still while Detail's other text and Home's
 * header text never show together. [fromHome] and [anew] (opened, not come back to: [Arrival]) are fixed when Detail is
 * composed; [leaving] is true while Detail is being handed back to Home.
 */
class HeroHandoff(val fromHome: Boolean, val anew: Boolean, val leaving: () -> Boolean)

val LocalHeroHandoff = staticCompositionLocalOf<HeroHandoff?> { null }

/** How long a notice stays: what a few words need, and longer for a long one, as it is read from the sofa. */
internal fun noticeMs(text: String): Long = (NOTICE_MS + (text.length - NOTICE_SHORT).coerceAtLeast(0) * NOTICE_CHAR_MS).coerceAtMost(NOTICE_MOST_MS)

private const val NOTICE_MS = 4_000L
/** Up to this many characters are read in [NOTICE_MS]; each one more takes [NOTICE_CHAR_MS]. */
private const val NOTICE_SHORT = 50
private const val NOTICE_CHAR_MS = 60L
private const val NOTICE_MOST_MS = 10_000L

/** A line at the bottom of the screen for what happens after its page was left: a refused request or change. */
@Composable
fun NoticeHost(vm: ShelfViewModel) {
    val notice = vm.notice
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(notice?.id) {
        if (notice == null) return@LaunchedEffect
        // Not over YouTube's player, and not in standby or behind another app: said when somebody can read it.
        snapshotFlow { vm.youtubeOnScreen || !vm.foreground }.first { !it }
        shown = true
        delay(noticeMs(notice.text))
        shown = false
    }
    LaunchedEffect(vm.youtubeOnScreen) { if (vm.youtubeOnScreen) shown = false }
    Box(Modifier.fillMaxSize().padding(bottom = 36.dp), contentAlignment = Alignment.BottomCenter) {
        FadeVisibility(shown) {
            Text(
                notice?.text.orEmpty(),
                color = Tok.Text,
                fontSize = 16.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 820.dp).clip(RoundedCornerShape(50)).background(Color(0xF02C2C2E))
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }
}

/** Hosts the hold-OK menu so it can fade in and out; it keeps its item while it fades away. */
@Composable
fun ContextMenuHost(vm: ShelfViewModel) {
    val open = vm.menuFor
    var last by remember { mutableStateOf(open) }
    if (open != null && open !== last) last = open
    val p by animateFloatAsState(if (open != null) 1f else 0f, tween(if (open != null) 180 else 120), label = "menu")
    val item = last
    // Keyed by opening: a card opened while the last one fades (a show's seasons) starts afresh. A question that takes the
    // place of an open card is the same card with other entries: the focus never leaves it (it went to a poster meanwhile).
    val opening = remember { intArrayOf(0) }
    val wasOpen = remember { booleanArrayOf(false) }
    if (open != null && !wasOpen[0]) opening[0]++
    wasOpen[0] = open != null
    if (item != null && (open != null || p > 0f)) androidx.compose.runtime.key(opening[0]) { ContextMenu(vm, item, vm.menuSeq) { p } }
}

/** Hold-OK menu: a small floating card of actions; focus is trapped inside it. [seq] counts what it was opened for (its entries). */
@Composable
fun ContextMenu(vm: ShelfViewModel, item: PlexItem, seq: Int, progress: () -> Float = { 1f }) {
    val actions = remember(seq, item.ratingKey, item.viewOffset, item.viewCount) { vm.menuChoices ?: vm.menuActions(item) }
    val first = remember { FocusRequester() }
    val inMenu = remember { booleanArrayOf(false) }
    // Focus has to be in the menu while it is open, or D-pad keys move the page behind it. One request after 30 ms
    // can miss (the page is busy composing, or the request lands before the menu is attached), so keep it up:
    // cheap, and it also pulls focus back if something else takes it.
    LaunchedEffect(item.ratingKey) {
        delay(30)
        while (vm.menuFor != null) {
            if (!inMenu[0]) { val _ = runCatching { first.requestFocus() } }
            delay(50)
        }
    }
    // The press that opened the menu (OK held) is still going: its repeats and its release reach the menu's first item
    // once it has focus, and the release would click it. Nothing counts until a fresh OK press starts.
    val okArmed = remember(seq) { booleanArrayOf(false) }
    // A question a button asked (which seasons): its answer needs a press of its own, not the second half of a double one.
    val settled = rememberSettled(seq)
    val asks = remember(seq) { vm.menuChoices != null }
    val question = remember(seq) { vm.menuQuestion }
    // Remember the tile the menu was opened from before focus moves into the menu.
    val returnTo = remember { vm.focus.place() }
    val openedOn = remember { vm.screen }
    val handedBack = remember { booleanArrayOf(false) }
    fun handBack() {
        if (handedBack[0]) return
        handedBack[0] = true
        // A tile the action removed has a successor; a screen the action opened has a memory of its own.
        if (vm.screen == openedOn) vm.focus.pending = returnTo?.let { vm.focus.resolve(it) } ?: FocusMemory.DEFAULT
        else vm.focus.restore()
    }
    // Focus goes back as the card starts to fade. Once the card had gone with it, the framework picked a place of its own first
    // (a poster of the row above), and Home scrolled there and back.
    val closing = vm.menuFor == null
    LaunchedEffect(closing) { if (closing) handBack() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { if (vm.menuFor == null) handBack() } }
    Box(
        // Dim is a plain alpha-modulated fill: no full-screen offscreen buffer while it fades.
        Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.6f * progress()) },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .graphicsLayer {
                    val p = progress()
                    alpha = p
                    scaleX = 0.94f + 0.06f * p; scaleY = scaleX
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                .width(420.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF02C2C2E))
                .padding(18.dp)
                .focusProperties { onExit = { if (vm.menuFor != null) cancelFocusChange() } }
                .onFocusChanged { inMenu[0] = it.hasFocus }
                .focusGroup()
                .onPreviewKeyEvent { e ->
                    if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                    if (vm.menuFor == null) return@onPreviewKeyEvent true // on its way out: it takes no press any more
                    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) okArmed[0] = !asks || settled()
                    !okArmed[0]
                },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                item.headline,
                color = Tok.Text,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp),
            )
            item.episodeLabel?.let {
                Text("$it  ·  ${item.title}", color = Tok.Text2, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
            }
            question?.let { Text(it, color = Tok.Text2, fontSize = 16.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) }
            Spacer(Modifier.height(8.dp))
            actions.forEachIndexed { i, a ->
                Surface(
                    onClick = {
                        // The entry before has changed the card already, and these are not on screen any more: a press for none of them.
                        if (vm.menuSeq != seq) return@Surface
                        vm.runFromMenu(a)
                        // It asked something: the harmless answer has the focus before the entries change.
                        if (vm.menuFor != null) { val _ = runCatching { first.requestFocus() } }
                    },
                    modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = Color.Transparent,
                        contentColor = Tok.Text,
                        focusedContainerColor = Color.White,
                        focusedContentColor = Color.Black,
                    ),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f, pressedScale = 0.96f),
                ) {
                    Text(a.label, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                }
            }
        }
    }
}
