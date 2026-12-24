package dev.shelf.tv.ui

// Where the focus goes and what a key counts for, kept pure so it is unit tested; FocusMemory holds the state they are made from.

// ---------------------------------------------------------------- a tile that left

/**
 * A row of tiles (or a grid, or a line of buttons) as it is on screen, by focus key. [entry]: where the focus lands when it
 * comes in and no tile of the row was on before; null: nothing in it takes the focus.
 */
data class FocusRow(val id: String, val keys: List<String>, val entry: String? = keys.firstOrNull())

/**
 * The neighbour that takes over from [gone] in its own row: a new tile in its very place (the next episode of the same show),
 * else the next one still there, else the one before. Null: none of the row is left (it was emptied, or replaced as a whole).
 */
fun focusAfterRemoval(before: List<String>, gone: String, now: List<String>): String? {
    val left = now.toHashSet()
    val known = before.toHashSet()
    if (before.none { it in left }) return null
    val at = before.indexOf(gone)
    if (at < 0) return null
    now.getOrNull(at)?.let { if (it !in known) return it }
    for (i in at + 1 until before.size) if (before[i] in left) return before[i]
    for (i in at - 1 downTo 0) if (before[i] in left) return before[i]
    return null
}

/**
 * The one answer to "the list under the focus changed": null = nothing to do ([place] is still there, or was never in these
 * rows: the person is somewhere else). Else the tile that takes over: a neighbour in the row, the row's entry when all of it is
 * new, the entry of the row below it, then of the one above, then the screen's default tile.
 * [finished]: the tile of a title just watched to its end. When it leaves, the first tile of its row takes over: the show's
 * next episode comes to the front of Up Next, and that is where the person goes on from.
 */
fun focusAfterChange(before: List<FocusRow>, place: String, now: List<FocusRow>, finished: String? = null): String? {
    val at = before.indexOfFirst { place in it.keys }
    if (at < 0 || now.any { place in it.keys }) return null
    val byId = now.associateBy { it.id }
    if (place == finished) byId[before[at].id]?.keys?.firstOrNull()?.let { return it }
    byId[before[at].id]?.let { row -> (focusAfterRemoval(before[at].keys, place, row.keys) ?: row.entry)?.let { return it } }
    for (i in (at + 1 until before.size) + (at - 1 downTo 0)) byId[before[i].id]?.entry?.let { return it }
    return FocusMemory.DEFAULT
}

/**
 * A row whose first tile changed from [was] to [first] goes to its start: when it rests there (what arrives in front is seen),
 * and when the tile the person is on became the first (the title just watched). One scrolled into keeps its place.
 */
fun rowGoesToStart(was: String?, first: String?, atStart: Boolean, place: String?): Boolean =
    was != first && first != null && (atStart || place == first)

// ---------------------------------------------------------------- the tab bar

/** A pill holding the focus this long opens its tab; one the focus only passes over on the way to Settings opens nothing. */
const val TAB_REST_MS = 900L

/**
 * The tab that is open: [open] until the pill of another one held the focus for [TAB_REST_MS], or was [entered] (OK, or Down
 * into its content). Leaving the bar before that leaves the tab the pass began from.
 */
fun tabOpened(open: Int, pill: Int?, heldMs: Long, entered: Boolean): Int =
    if (pill != null && (entered || heldMs >= TAB_REST_MS)) pill else open

fun tabTile(tab: Int): String = "tab$tab"

/** The tab whose pill [key] is; null: another tile. */
fun tabOfTile(key: String?): Int? = key?.takeIf { it.startsWith("tab") }?.drop(3)?.toIntOrNull()

// ---------------------------------------------------------------- Back

/** Back goes to the top of the list first: when the person is [below] its top row and not on the tile it would land on ([landing]). */
fun backGoesUp(place: String?, landing: String?, below: Boolean): Boolean = below && place != null && landing != null && place != landing

// ---------------------------------------------------------------- an OK that counts for nothing

/**
 * An OK that must press nothing: on a tile of a screen that is covered ([hidden]), or the second half of a double one, after a
 * menu's entry ([afterMenu]) or after the press that opened this page ([sinceOpenedMs]; null: it was come back to, which waits
 * for nothing). One that turns out to be a hold ([held]) opens a menu as ever.
 */
fun strayOk(held: Boolean, hidden: Boolean, afterMenu: Boolean, sinceOpenedMs: Long?): Boolean =
    hidden || (!held && (afterMenu || (sinceOpenedMs != null && sinceOpenedMs < DOUBLE_PRESS_MS)))

/** How the screen on top got there: opened anew, or come back to with Back (then it is as it was left). */
class Arrival<S>(private var depth: Int, private var top: S) {
    /** When it was opened; null = come back to. */
    var openedAt: Long? = null
        private set

    /** The back stack as it is now: its depth and its top. */
    fun at(depth: Int, top: S, now: Long) {
        if (depth == this.depth && top == this.top) return
        openedAt = if (depth >= this.depth) now else null
        this.depth = depth
        this.top = top
    }
}
