package dev.shelf.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.delay

/**
 * Per-screen focus memory. Each focusable tile registers a stable key; when a
 * screen is (re)entered, the last focused key — or the screen's default tile —
 * grabs focus once it is composed.
 */
class FocusMemory {
    private val last = HashMap<String, String>()
    /** Screen whose tiles may take focus right now (matches [Screen.toString]). */
    var current = Screen.Home.toString()
        private set

    /** Key that should take focus next; [DEFAULT] means "the screen's default tile". */
    var pending by mutableStateOf<String?>(DEFAULT)

    fun enter(screen: Screen) {
        current = screen.toString()
        pending = last[current] ?: DEFAULT
    }

    /** Re-focus the remembered tile of the current screen (after an overlay closes). */
    fun restore() { pending = last[current] ?: DEFAULT }

    fun lastKey(): String? = last[current]

    fun focused(key: String) {
        last[current] = key
    }

    fun consumed() { pending = null }

    /** Gives up on a remembered key that never composed (list changed). */
    fun fallback() { if (pending != null && pending != DEFAULT) pending = DEFAULT }

    companion object { const val DEFAULT = "\u0000default" }
}

/** Which screen the tiles below belong to (provided per layer by the root). */
val LocalFocusScope = androidx.compose.runtime.staticCompositionLocalOf { Screen.Home.toString() }

@Composable
fun Modifier.remembersFocus(key: String, memory: FocusMemory, isDefault: Boolean = false): Modifier {
    val requester = remember { FocusRequester() }
    val hasFocus = remember { booleanArrayOf(false) }
    // The screen this tile belongs to; a tile on a layer that's animating away must not
    // answer focus requests meant for the screen underneath.
    val owner = LocalFocusScope.current
    val pending = memory.pending
    val mine = owner == memory.current && (pending == key || (pending == FocusMemory.DEFAULT && isDefault))
    if (mine) {
        LaunchedEffect(pending) {
            // Re-assert a few times: when the previously focused tile was removed, the
            // framework may hand focus to the first focusable (top bar) a beat later.
            delay(30)
            repeat(4) {
                if (!hasFocus[0]) runCatching { requester.requestFocus() }
                delay(120)
            }
            if (hasFocus[0]) memory.consumed()
        }
    }
    return this
        .focusRequester(requester)
        .onFocusChanged { hasFocus[0] = it.isFocused; if (it.isFocused) memory.focused(key) }
}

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
