package dev.shelf.tv.ui

// Where the focus goes and what a key counts for, kept pure so it is unit tested; FocusMemory holds the state they are made from.

// ---------------------------------------------------------------- a tile that left

/**
 * A row of tiles (or a grid, or a line of buttons) as it is on screen, by focus key. [entry]: where the focus lands when it
 * comes in and no tile of the row was on before; null: nothing in it takes the focus. [shows]: the show of each episode's tile.
 */
data class FocusRow(
    val id: String, val keys: List<String>, val entry: String? = keys.firstOrNull(), val shows: Map<String, String> = emptyMap(),
)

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
 * [watching]: the show the player played last. When the tile of one of its episodes leaves, the show's new tile takes over,
 * wherever it comes in: the player went on to the next episode, and OK has to go on with that. [finished]: the tile of a title
 * just watched to its end. When it leaves and no episode follows it, the first tile of its row takes over.
 */
fun focusAfterChange(
    before: List<FocusRow>, place: String, now: List<FocusRow>, finished: String? = null, watching: String? = null,
): String? {
    val at = before.indexOfFirst { place in it.keys }
    if (at < 0 || now.any { place in it.keys }) return null
    val byId = now.associateBy { it.id }
    if (watching != null && before[at].shows[place] == watching) {
        byId[before[at].id]?.let { row -> row.keys.firstOrNull { row.shows[it] == watching } }?.let { return it }
    }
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

// ---------------------------------------------------------------- a grid

/**
 * The tile a held Up ([step]: minus the columns) or Down goes to from the one at [at], when it has to wait for it: its row is
 * not [laidOut] yet. Null: the key goes on as ever (the row is there, or there is none: out of the grid's [count] tiles).
 */
fun gridWaitsFor(at: Int, step: Int, count: Int, laidOut: (Int) -> Boolean): Int? =
    (at + step).takeIf { at >= 0 && it in 0 until count && !laidOut(it) }

// ---------------------------------------------------------------- focus that no key reaches

/**
 * The focus is still on a tile of Home ([homeFocused]) while [screen] lies over it: a screen that has just opened and not taken
 * it yet. The keys must not move or open what is covered, so until it has, they do nothing but Back.
 */
fun focusCovered(screen: Screen, homeFocused: Boolean): Boolean = homeFocused && screen != Screen.Home

/**
 * The root's safety net has to give the focus to something on [screen], the one on top: nothing has it ([anyFocus] false), or
 * it is covered ([focusCovered]) and stays there. Not while the window is in the background, and not in what holds the focus
 * itself: the player, an open menu ([menu]), the trailer over Home. A screen that opens normally takes it long before the net
 * does anything.
 */
fun focusLost(screen: Screen, windowFocused: Boolean, menu: Boolean, anyFocus: Boolean, homeFocused: Boolean): Boolean =
    windowFocused && !menu && screen !is Screen.Player &&
        (!anyFocus || (screen != Screen.Trailer && focusCovered(screen, homeFocused)))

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

/** Two Backs this close are one press that bounced; further apart they can be meant, to leave two screens. */
const val BACK_BOUNCE_MS = 300L

/**
 * A Back that counts for nothing: the second half of a quick double one, [sinceLeftMs] after what closed a screen, a menu or a
 * question (null: nothing was closed). One that would close a further screen ([closes]) is only a bounce within
 * [BACK_BOUNCE_MS]: two Backs to leave two screens are a habit. One that would move the place the person has just come back
 * to (to the top of the list, to the Home tab) waits as long as a double OK does: it was meant for what is gone.
 */
fun strayBack(sinceLeftMs: Long?, closes: Boolean): Boolean =
    sinceLeftMs != null && sinceLeftMs < (if (closes) BACK_BOUNCE_MS else DOUBLE_PRESS_MS)

// ---------------------------------------------------------------- where Home lands

/**
 * The tile Home lands on: the first Up Next card, else the button of the line in its place ([asks]: Connect, Retry), else the
 * first app, else the way to choose one.
 */
fun homeLanding(upNext: String?, asks: Boolean, app: String?): String = upNext ?: if (asks) STATUS_BUTTON else app ?: ADD_APP

const val STATUS_BUTTON = "plex-action"
const val ADD_APP = "app-add"

/**
 * Home lands somewhere else than before ([was] to [now]: Up Next arrived, the server asks for something), and the person has
 * touched nothing since the focus came to [was] by itself: it goes along. From one Up Next card to another it never does.
 */
fun followsLanding(was: String, now: String, untouched: Boolean): Boolean =
    untouched && was != now && (was == STATUS_BUTTON || was == ADD_APP || was.startsWith("app"))

/**
 * How far Home scrolls for a tile at [offset]: its row to the top, [headroom] left for the row's title. With nothing in Up Next
 * its line stands over Apps, and what it says has to be read: for a tile of [apps] (that row's span) Home goes to its very
 * top instead, [toTop] away. Null [apps]: there is no such line.
 */
fun homeScroll(offset: Float, headroom: Float, apps: ClosedFloatingPointRange<Float>?, toTop: Float): Float =
    if (apps != null && offset in apps) toTop else offset - headroom

// ---------------------------------------------------------------- an OK that counts for nothing

/**
 * An OK that must press nothing: on a tile of a screen that is covered ([hidden]), or the second half of a double one, after a
 * menu's entry ([afterMenu]) or after the press that changed the screen ([sinceChangeMs], see [Arrival.sinceChange]; null: no
 * press did, or the screen was come back to, which waits for nothing). One that turns out to be a hold ([held]) opens a menu as ever.
 */
fun strayOk(held: Boolean, hidden: Boolean, afterMenu: Boolean, sinceChangeMs: Long?): Boolean =
    hidden || (!held && (afterMenu || (sinceChangeMs != null && sinceChangeMs < DOUBLE_PRESS_MS)))

/** How the screen on top got there: opened anew, or come back to (then it is as it was left). */
class Arrival<S>(private var depth: Int, private var top: S) {
    /** When it was opened; null = come back to. */
    var openedAt: Long? = null
        private set
    private var leftAt: Long? = null
    private var leftByOk = false
    private var okAt: Long? = null

    /** The back stack as it is now: its depth and its top. */
    fun at(depth: Int, top: S, now: Long) {
        if (depth == this.depth && top == this.top) return
        if (depth >= this.depth) { openedAt = now; leftAt = null } else { openedAt = null; left(now) }
        this.depth = depth
        this.top = top
    }

    /** Something closed at [now] (a screen, a menu, a tile's move mode). The screen itself may tell it a frame later: the first time counts. */
    fun left(now: Long) {
        if (sinceLeft(now).let { it != null && it < SAME_CHANGE_MS }) return
        leftAt = now
        leftByOk = okAt?.let { now - it < SAME_CHANGE_MS } == true
    }

    /** An OK was let through. */
    fun ok(now: Long) { okAt = now }

    fun sinceLeft(now: Long): Long? = leftAt?.let { now - it }

    /** Since the screen on top changed under an OK: it was opened, or an OK (Skip for Now, a server picked) closed the one over it. */
    fun sinceChange(now: Long): Long? = openedAt?.let { now - it } ?: if (leftByOk) sinceLeft(now) else null

    private companion object { const val SAME_CHANGE_MS = 300L }
}
