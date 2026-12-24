package dev.shelf.tv.apps

// The pinned apps' order as changes to the saved list. A name in it whose tile is not there right now (an app being updated,
// an HDMI input the TV does not list at the moment) keeps its place: only an uninstall drops it.

/** [saved] with [pkg] moved [delta] places among the tiles on screen ([shown]); null when it cannot move there. */
fun movedPin(saved: List<String>, shown: Set<String>, pkg: String, delta: Int): List<String>? {
    val visible = saved.filterTo(ArrayList()) { it in shown }
    val i = visible.indexOf(pkg)
    val j = i + delta
    if (i < 0 || j !in visible.indices) return null
    visible.add(j, visible.removeAt(i))
    val next = visible.iterator()
    return saved.map { if (it in shown) next.next() else it }
}

/** [saved] without [pkg] if it is pinned, else with it at the end. */
fun toggledPin(saved: List<String>, pkg: String): List<String> = if (pkg in saved) saved - pkg else saved + pkg

/** [saved] without the apps that were [uninstalled]. */
fun keptPins(saved: List<String>, uninstalled: Set<String>): List<String> = saved.filter { it !in uninstalled }
