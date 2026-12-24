package dev.shelf.tv.ui

import dev.shelf.tv.plex.PlexItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the focus goes and what a key counts for ([focusAfterChange] and its neighbours). */
class FocusRulesTest {
    private fun row(id: String, vararg keys: String) = FocusRow(id, keys.toList())
    private fun home(cw: List<String>, recent: List<String> = listOf("r1", "r2")) =
        listOf(FocusRow("cw", cw), row("apps", "app1", "app2"), FocusRow("recent1", recent))

    // ---------------------------------------------------------------- a tile that left

    @Test fun `a removed card hands the focus to the next one, the last to the one before`() {
        val before = home(listOf("a", "b", "c"))
        assertEquals("b", focusAfterChange(before, "a", home(listOf("b", "c"))))
        assertEquals("c", focusAfterChange(before, "b", home(listOf("a", "c"))))
        assertEquals("b", focusAfterChange(before, "c", home(listOf("a", "b"))))
    }

    @Test fun `the card of a title watched to its end hands the focus to the first card, where the next episode comes`() {
        val before = home(listOf("a", "e5", "b"))
        val after = home(listOf("e6", "a", "b"))
        assertEquals("e6", focusAfterChange(before, "e5", after, finished = "e5"))
        assertEquals("b", focusAfterChange(before, "e5", after)) // marked from the menu: the person stays where they are
        assertEquals("b", focusAfterChange(before, "e5", after, finished = "a")) // another title's end is not this card's
        assertNull(focusAfterChange(before, "a", after, finished = "e5")) // the person moved on: nothing is pulled
        assertEquals("app1", focusAfterChange(home(listOf("e5")), "e5", home(emptyList()), finished = "e5")) // a film, the only card
    }

    @Test fun `the only card of a row hands it to the row below`() {
        assertEquals("app1", focusAfterChange(home(listOf("a")), "a", home(emptyList())))
    }

    @Test fun `the last row that goes hands it to the row above, and nothing left means the default tile`() {
        val before = home(listOf("a"))
        assertEquals("app1", focusAfterChange(before, "r2", before.take(2)))
        assertEquals(FocusMemory.DEFAULT, focusAfterChange(before, "r2", emptyList()))
    }

    @Test fun `an episode marked watched hands it to the one that took its place, in the middle to its neighbour`() {
        // The next episode comes to the front of Up Next.
        assertEquals("e6", focusAfterChange(home(listOf("e5", "a", "b")), "e5", home(listOf("e6", "a", "b"))))
        assertEquals("b", focusAfterChange(home(listOf("a", "e5", "b")), "e5", home(listOf("e6", "a", "b"))))
        assertEquals("b", focusAfterChange(home(listOf("a", "b", "e5")), "e5", home(listOf("e6", "a", "b"))))
        assertEquals("e6", focusAfterChange(home(listOf("e5")), "e5", home(listOf("e6"))))
    }

    @Test fun `a tile that is still there keeps the focus wherever it went`() {
        val before = home(listOf("a", "b", "c"))
        assertNull(focusAfterChange(before, "b", before))
        assertNull(focusAfterChange(before, "b", home(listOf("new", "c", "b", "a"))))
        assertNull(focusAfterChange(before, "r1", home(emptyList(), listOf("r1")))) // only its marks changed
    }

    @Test fun `the person went somewhere else, nothing is pulled back`() {
        assertNull(focusAfterChange(home(listOf("a")), "tab0", home(emptyList())))
        assertNull(focusAfterChange(home(emptyList()), "a", home(listOf("b"))))
    }

    private fun page(season: String, episodes: List<String>, entry: String? = episodes.firstOrNull()) = listOf(
        row("buttons", "play", "watched"), FocusRow("seasons", listOf("s1", "s2"), season), FocusRow("episodes", episodes, entry),
    )

    @Test fun `another season's episodes take the focus on the one to watch next`() {
        val old = page("s1", listOf("e1", "e2"))
        assertEquals("e12", focusAfterChange(old, "e2", page("s2", listOf("e11", "e12"), entry = "e12")))
        assertNull(focusAfterChange(old, "s2", page("s2", listOf("e11", "e12")))) // back up on the pill already
    }

    @Test fun `a season that came back empty hands it to its pill`() {
        assertEquals("s2", focusAfterChange(page("s1", listOf("e1")), "e1", page("s2", emptyList())))
    }

    @Test fun `a season that is gone after a reload hands it to the next pill`() {
        val before = page("s1", listOf("e1"))
        assertEquals("s2", focusAfterChange(before, "s1", listOf(before[0], row("seasons", "s2"), before[2])))
        assertEquals("e1", focusAfterChange(before, "s1", listOf(before[0], FocusRow("seasons", emptyList()), before[2])))
    }

    @Test fun `a Watchlist tile hands it to its neighbour, the last one to Find a Movie`() {
        fun list(vararg keys: String) = listOf(FocusRow("watchlist", keys.toList(), FIND_TILE), row("recent", "r1"))
        val before = list("a", "b", "c")
        assertEquals("c", focusAfterChange(before, "b", list("a", "c")))
        assertEquals("b", focusAfterChange(before, "c", list("a", "b")))
        assertEquals("c", focusAfterChange(before, "a", list("c", "new")))
        assertEquals(FIND_TILE, focusAfterChange(before, "a", list()))
        assertEquals(FIND_TILE, focusAfterChange(before, "a", list("x", "y")))
        assertNull(focusAfterRemoval(emptyList(), "a", listOf("b")))
    }

    // ---------------------------------------------------------------- where a row rests

    @Test fun `a row at its start shows what arrives in front, a scrolled one keeps its place`() {
        assertTrue(rowGoesToStart("a", "new", atStart = true, place = "a"))
        assertFalse(rowGoesToStart("a", "new", atStart = false, place = "d"))
        assertFalse(rowGoesToStart("a", "a", atStart = true, place = "a"))
        assertFalse(rowGoesToStart("a", null, atStart = true, place = null))
    }

    @Test fun `the title just watched moved to the front, the row follows it`() {
        assertTrue(rowGoesToStart("a", "f", atStart = false, place = "f"))
    }

    // ---------------------------------------------------------------- the tab bar

    @Test fun `a pill only passed over opens nothing`() {
        assertEquals(0, tabOpened(open = 0, pill = 1, heldMs = 400, entered = false))
        assertEquals(2, tabOpened(open = 2, pill = 1, heldMs = TAB_REST_MS - 1, entered = false))
        assertEquals(0, tabOpened(open = 0, pill = null, heldMs = 5_000, entered = false))
    }

    @Test fun `a pill rested on, or entered, opens its tab`() {
        assertEquals(1, tabOpened(open = 0, pill = 1, heldMs = TAB_REST_MS, entered = false))
        assertEquals(1, tabOpened(open = 0, pill = 1, heldMs = 0, entered = true))
    }

    @Test fun `a pill is told from the other tiles`() {
        assertEquals(2, tabOfTile(tabTile(2)))
        assertNull(tabOfTile("settings"))
        assertNull(tabOfTile(null))
    }

    // ---------------------------------------------------------------- Back

    @Test fun `Back goes up once and then does what it did`() {
        assertTrue(backGoesUp(place = "g40", landing = "g0", below = true))
        assertFalse(backGoesUp(place = "g3", landing = "g0", below = false)) // the first row leaves at once
        assertFalse(backGoesUp(place = "g0", landing = "g0", below = true)) // there already
        assertFalse(backGoesUp(place = null, landing = "g0", below = true)) // on its way there
        assertFalse(backGoesUp(place = "tab1", landing = null, below = true)) // nothing to land on
    }

    // ---------------------------------------------------------------- an OK that counts for nothing

    @Test fun `the second half of a double OK presses nothing on the page it opened`() {
        for (after in listOf(100L, 300L, 450L)) assertTrue(strayOk(held = false, hidden = false, afterMenu = false, sinceOpenedMs = after))
        assertFalse(strayOk(held = false, hidden = false, afterMenu = false, sinceOpenedMs = DOUBLE_PRESS_MS))
    }

    @Test fun `a page come back to waits for nothing`() {
        assertFalse(strayOk(held = false, hidden = false, afterMenu = false, sinceOpenedMs = null))
    }

    @Test fun `a hold opens a menu as ever, but never on a covered tile`() {
        assertFalse(strayOk(held = true, hidden = false, afterMenu = true, sinceOpenedMs = 100))
        assertTrue(strayOk(held = true, hidden = true, afterMenu = false, sinceOpenedMs = null))
    }

    @Test fun `a pushed or replaced screen is opened, one under it come back to`() {
        val a = Arrival(1, "home")
        assertNull(a.openedAt)
        a.at(2, "page", 100); assertEquals(100L, a.openedAt)
        a.at(2, "page", 200); assertEquals(100L, a.openedAt)
        a.at(3, "player", 300)
        a.at(2, "page", 400); assertNull(a.openedAt)
        a.at(2, "other", 500); assertEquals(500L, a.openedAt)
    }

    // ---------------------------------------------------------------- marking a series

    @Test fun `marking a series says how much of it`() {
        val show = PlexItem(ratingKey = "1", type = "show", title = "Alpha", leafCount = 62)
        assertEquals("Mark all 62 episodes as watched?", markAllQuestion(show, watched = true))
        assertEquals("Mark every episode as unwatched?", markAllQuestion(show.copy(leafCount = null), watched = false))
        assertEquals("Mark all 10 episodes of Season 2 as watched?", markAllQuestion(PlexItem(ratingKey = "2", type = "season", title = "Season 2", leafCount = 10), watched = true))
        assertEquals("Mark the 1 episode as watched?", markAllQuestion(show.copy(leafCount = 1), watched = true))
    }
}
