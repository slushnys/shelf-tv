package dev.shelf.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.delay

/**
 * Per-screen focus memory. Each focusable tile registers a stable key; when a
 * screen is (re)entered, the last focused key — or the screen's default tile —
 * grabs focus once it is composed.
 */
class FocusMemory {
    private val last = HashMap<String, String>()
    /** Screen whose tiles may take focus right now (matches [Screen.toString]). */
    var current by mutableStateOf(Screen.Home.toString())
        private set

    private var pendingKey by mutableStateOf<String?>(DEFAULT)

    /** Counts the requests: the same tile asked for again (it could not take the focus the first time) is a new one. */
    internal var asks by mutableIntStateOf(0)
        private set

    /** Key presses seen on tiles of the current screen; a press after [pending] was set means the user took over. */
    private var presses = 0
    private var pendingAtPress = 0

    /** Key that should take focus next; [DEFAULT] means "the screen's default tile". */
    var pending: String?
        get() = pendingKey
        set(v) { pendingKey = v; pendingAtPress = presses; asks++ }

    fun enter(screen: Screen) {
        current = screen.toString()
        pending = last[current] ?: DEFAULT
    }

    /** Re-focus the remembered tile of the current screen (after an overlay closes). */
    fun restore() { pending = last[current] ?: DEFAULT }

    fun lastKey(): String? = last[current]
    fun lastKey(screen: String): String? = last[screen]

    /**
     * The tile the user is on: the last that had focus, but not while focus is on its way back to one. A menu that closes lends
     * it to the tab bar for a moment, and whatever asks then would take that for the user's place. Null: on its way to the
     * screen's default tile.
     */
    fun place(screen: String = current): String? {
        val p = pendingKey
        return (if (screen != current || p == null || userMoved()) last[screen] else p).takeIf { it != DEFAULT }
    }

    fun focused(key: String) {
        last[current] = key
        moved.remove("$current|$key")
        left.remove(current)
    }

    /** The tile [screen] lands on the next time it is entered. */
    fun remember(screen: String, key: String) { last[screen] = key; left.remove(screen) }

    /** [screen] opens on its default tile the next time, not on the one it was left on. */
    fun forget(screen: String) { last.remove(screen); left.remove(screen) }

    /** Tiles that left their screen, and which took their place (an overlay that closes later still names the old one). */
    private val moved = HashMap<String, String>()

    /** Per screen the tile the person was on when it left: a neighbour only holds its place until the focus comes to one. */
    private val left = HashMap<String, String>()

    fun gone(screen: String, key: String, successor: String) {
        moved["$screen|$key"] = successor
        if (last[screen] != key) return
        last[screen] = successor
        left.putIfAbsent(screen, key)
    }

    /**
     * The tiles of [screen] changed. One that left while another screen lay over it (removed from the Watchlist on its own page)
     * and [isThere] again is the person's place as before: they come back to where they went from, not to the neighbour.
     */
    fun returned(screen: String, isThere: (String) -> Boolean) {
        if (screen == current) return // the focus is on the neighbour, or on its way there: it stays
        val key = left[screen]?.takeIf(isThere) ?: return
        moved.remove("$screen|$key")
        remember(screen, key)
    }

    /** [key] of the current screen, or what took its place (which may have left in its turn). */
    fun resolve(key: String): String {
        val seen = hashSetOf(key)
        var at = key
        while (true) at = moved["$current|$at"]?.takeIf { seen.add(it) } ?: return at
    }

    fun consumed() {
        if (pendingKey != null) untouched = pendingKey == DEFAULT && !userMoved()
        pendingKey = null
    }

    /** The focus came to the default tile by itself, and no key was pressed on this screen since. */
    var untouched = false
        private set

    /** Gives up on a remembered key that never composed (list changed). Not a new request: keeps [userMoved]. */
    fun fallback() { if (pendingKey != null && pendingKey != DEFAULT) pendingKey = DEFAULT }

    internal fun pressed() { presses++; untouched = false }

    /** True once the user pressed a key after the pending request was made: never pull focus back then. */
    internal fun userMoved() = presses != pendingAtPress

    companion object { const val DEFAULT = "\u0000default" }
}

/** Which screen the tiles below belong to (provided per layer by the root). */
val LocalFocusScope = androidx.compose.runtime.staticCompositionLocalOf { Screen.Home.toString() }

/**
 * Whether tiles below may take focus right now. Provided per tab by the root: the tab fading out
 * answers false, so none of its tiles (whatever focus group they sit in) can be the target of a move.
 * A lambda so flipping it recomposes nothing: it is read when a focus search happens.
 */
val LocalTilesFocusable = androidx.compose.runtime.staticCompositionLocalOf<() -> Boolean> { { true } }

@Composable
fun Modifier.remembersFocus(key: String, memory: FocusMemory, isDefault: Boolean = false): Modifier {
    val requester = remember { FocusRequester() }
    val hasFocus = remember { booleanArrayOf(false) }
    // The screen this tile belongs to; a tile on a layer that's animating away must not
    // answer focus requests meant for the screen underneath.
    val owner = LocalFocusScope.current
    val focusable = LocalTilesFocusable.current
    val default by rememberUpdatedState(isDefault)
    val row = LocalRowFocus.current
    if (row != null) DisposableEffect(row, key) {
        row.requesters[key] = requester
        onDispose { if (row.requesters[key] === requester) row.requesters.remove(key) }
    }
    // Non-null only while this tile is the one asked to take focus. Derived, so a pending change
    // recomposes just the tile it concerns instead of every tile on the screen.
    val request by remember(key, owner) {
        derivedStateOf {
            val p = memory.pending
            if (owner == memory.current && (p == key || (p == FocusMemory.DEFAULT && default))) memory.asks else null
        }
    }
    val asked = request
    if (asked != null) {
        LaunchedEffect(asked) {
            // Re-assert for a moment: when the previously focused tile was removed, the framework
            // may hand focus to the first focusable (top bar) a beat later. Stops for good as soon
            // as the user presses a key, and once focus has stayed put long enough.
            delay(30)
            var heldFor = 0
            var waited = 0
            while (waited < 600 && heldFor < 200) {
                if (memory.userMoved()) break
                if (hasFocus[0]) heldFor += 40 else { heldFor = 0; val _ = runCatching { requester.requestFocus() } }
                delay(40)
                waited += 40
            }
            if (hasFocus[0] || memory.userMoved()) memory.consumed()
        }
    }
    return this
        // Only ever sets false: an enclosing canFocus = true would override a tile that is disabled itself.
        .focusProperties { if (!focusable()) canFocus = false }
        .focusRequester(requester)
        .onFocusChanged { hasFocus[0] = it.isFocused; if (it.isFocused) { memory.focused(key); row?.last?.value = key } }
        .onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && owner == memory.current) memory.pressed()
            false
        }
}

/**
 * A held Up or Down keeps its column in [grid]. It outruns the scroll, and of a row that is not laid out yet the grid builds one
 * tile at a time, going up the last one first: the focus jumped to that column. The repeats wait until the row is there.
 * [tiles]: the focus keys of the grid's tiles; [first]: the grid's item the first of them is.
 */
fun Modifier.keepsColumn(grid: LazyGridState, columns: Int, tiles: List<String>, memory: FocusMemory, first: Int = 1): Modifier =
    onPreviewKeyEvent { e ->
        val step = when (e.key) { Key.DirectionUp -> -columns; Key.DirectionDown -> columns; else -> 0 }
        if (step == 0 || e.type != KeyEventType.KeyDown || e.nativeKeyEvent.repeatCount == 0) return@onPreviewKeyEvent false
        gridWaitsFor(tiles.indexOf(memory.place()), step, tiles.size) { to -> grid.layoutInfo.visibleItemsInfo.any { it.index == to + first } } != null
    }

/** The remote's Play (Play/Pause) on a tile, or anywhere on a page. Held it counts once; over another app's music it stays that app's. */
fun Modifier.onPlayKey(vm: ShelfViewModel, play: () -> Unit): Modifier = onKeyEvent { e ->
    if (e.key !in PLAY_KEYS || vm.musicElsewhere()) return@onKeyEvent false
    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) vm.playKey(play)
    true
}

val PLAY_KEYS = setOf(Key.MediaPlay, Key.MediaPlayPause)

/** Screen-level safety net: if the remembered tile is gone, fall back to default. */
@Composable
fun FocusFallback(memory: FocusMemory) {
    val pending = memory.pending
    LaunchedEffect(pending) {
        if (pending != null && pending != FocusMemory.DEFAULT) {
            delay(600)
            memory.fallback()
        }
    }
}

/**
 * The tiles of [rows] hand the focus on: when the one the person is on leaves, [focusAfterChange] says which takes it. Every
 * list that can change under the focus has one, at a place that stays composed when a whole row goes. [landing]: the screen's
 * default tile; one that takes over counts as landed on by itself ([FocusMemory.untouched]), not as the person's choice.
 */
@Composable
fun KeepFocus(
    vm: ShelfViewModel, rows: List<FocusRow>, landing: String? = null, finished: () -> String? = { null }, watching: () -> String? = { null },
) {
    val mem = vm.focus
    val screen = LocalFocusScope.current
    val before = remember { arrayOf(rows) }
    val moveTo = remember { arrayOfNulls<String>(1) }
    // Worked out while composing: the list drops the tile later, and whatever takes focus then would be remembered instead.
    val was = before[0]
    if (was != rows) {
        before[0] = rows
        mem.returned(screen) { key -> rows.any { key in it.keys } }
        val place = mem.place(screen)
        val next = place?.let { focusAfterChange(was, it, rows, finished(), watching()) }
        if (place != null && next != null) {
            mem.gone(screen, place, next)
            moveTo[0] = next
        }
    }
    LaunchedEffect(rows) {
        val next = moveTo[0] ?: return@LaunchedEffect
        moveTo[0] = null
        // Under a menu or another screen the successor is remembered: it takes the focus when they give it back.
        if (mem.current == screen && vm.menuFor == null) mem.pending = if (next == landing) FocusMemory.DEFAULT else next
    }
}

/** One row's last focused tile: its key (saveable, owned by the row) and the live tiles' requesters. */
class RowFocus(val last: androidx.compose.runtime.MutableState<String?>) {
    val requesters = HashMap<String, FocusRequester>()
    /** Where focus lands when none of the row's tiles had it before (or that one is gone); null: the nearest tile. */
    var entry: String? = null
    /** Focus always comes in on [entry]: a row of choices, where the tile left last may be another than the one that holds. */
    var always = false
}

@Composable
fun rememberRowFocus(entry: String? = null, always: Boolean = false): RowFocus {
    val last = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    return remember { RowFocus(last) }.also { it.entry = entry; it.always = always }
}

/** The row the tiles below sit in, if it restores focus ([remembersFocus] reports to it). */
val LocalRowFocus = androidx.compose.runtime.staticCompositionLocalOf<RowFocus?> { null }

/**
 * Up/Down into the row lands on its last focused tile, else on its [RowFocus.entry], else the default search goes on. Left and Right stay
 * in the row: past the end of a short one the search found the top bar's icons.
 */
fun Modifier.restoresRowFocus(row: RowFocus): Modifier = this
    .focusProperties {
        onExit = {
            if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Left ||
                requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right
            ) cancelFocusChange()
        }
        onEnter = {
            if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Up ||
                requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Down
            ) {
                val tile = row.last.value?.takeIf { !row.always }?.let { row.requesters[it] } ?: row.entry?.let { row.requesters[it] }
                tile?.let { r -> val _ = runCatching { r.requestFocus() } }
            }
        }
    }
    .focusGroup()
