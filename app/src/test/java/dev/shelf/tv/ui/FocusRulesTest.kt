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

    @Test fun `after an episode ran into the next one the show's new card has the focus, wherever it comes in`() {
        fun cw(vararg cards: Pair<String, String?>) =
            listOf(FocusRow("cw", cards.map { it.first }, shows = cards.mapNotNull { (k, s) -> s?.let { k to it } }.toMap()), row("apps", "app1"))
        val before = cw("a" to "A", "b1" to "B", "c1" to "C", "film" to null)
        val after = cw("b2" to "B", "a" to "A", "c1" to "C", "film" to null)
        assertEquals("b2", focusAfterChange(before, "b1", after, watching = "B"))
        assertEquals("b2", focusAfterChange(before, "b1", after, finished = "b1", watching = "B"))
        assertEquals("b2", focusAfterChange(before, "b1", cw("a" to "A", "c1" to "C", "b2" to "B"), finished = "b1", watching = "B")) // not only in front
        assertEquals("c1", focusAfterChange(before, "b1", after)) // marked from the menu: the person stays where they are
        assertEquals("film", focusAfterChange(before, "c1", cw("b2" to "B", "a" to "A", "film" to null), watching = "B")) // another show's card
        assertNull(focusAfterChange(before, "a", after, watching = "B")) // the person is on another card
        // The show's last episode: nothing follows it, the row's rules for a card that left hold.
        val over = cw("a" to "A", "c1" to "C", "film" to null)
        assertEquals("a", focusAfterChange(before, "b1", over, finished = "b1", watching = "B"))
        assertEquals("c1", focusAfterChange(before, "b1", over, watching = "B"))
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

    // ---------------------------------------------------------------- a grid

    @Test fun `a held key in a grid waits for a row that is not laid out yet, and for nothing else`() {
        val second = 7..13 // of three rows of seven (the last one short) only the second is there
        fun waits(at: Int, step: Int) = gridWaitsFor(at, step, count = 20) { it in second }
        assertEquals(0, waits(7, -7))
        assertEquals(14, waits(7, 7))
        assertNull(waits(14, -7)) // its row is there
        assertNull(waits(13, 7)) // no tile under it: the search by position finds the last row's
        assertNull(waits(3, -7)) // out of the grid, to the sorts
        assertNull(waits(-1, 7)) // the focus is not on a poster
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

    @Test fun `the second half of a double Back does nothing`() {
        // On the place come back to (nothing more to close): the second Back would go to the top or to the Home tab.
        for (after in listOf(0L, 100L, 300L, 450L)) assertTrue(strayBack(after, closes = false))
        assertFalse(strayBack(800, closes = false))
        assertFalse(strayBack(null, closes = false)) // nothing was closed: Back in a grid, twice, goes up and then to Home
        // With a further screen to close: only a bounce is dropped, two Backs to leave two screens count.
        for (after in listOf(0L, 100L, 250L)) assertTrue(strayBack(after, closes = true))
        for (after in listOf(300L, 450L, 800L)) assertFalse(strayBack(after, closes = true))
        assertFalse(strayBack(null, closes = true))
    }

    @Test fun `every closing starts the wait, an opening ends it`() {
        val a = Arrival(1, "home")
        assertNull(a.sinceLeft(50))
        a.at(2, "page", 1_000); assertNull(a.sinceLeft(1_100))
        a.at(1, "home", 2_000); assertEquals(100L, a.sinceLeft(2_100))
        a.left(2_016) // the frame after tells the same closing again
        assertEquals(800L, a.sinceLeft(2_800))
        a.left(5_000); assertEquals(300L, a.sinceLeft(5_300)) // a menu
        a.at(2, "page", 5_500); assertNull(a.sinceLeft(5_600)) // Back at once from a page just opened is meant for it
    }

    // ---------------------------------------------------------------- where Home lands

    @Test fun `Home lands on Up Next, else on the button that is asked for, else on the apps`() {
        assertEquals("cw1", homeLanding("cw1", asks = true, app = "appA"))
        assertEquals(STATUS_BUTTON, homeLanding(null, asks = true, app = "appA"))
        assertEquals("appA", homeLanding(null, asks = false, app = "appA"))
        assertEquals(ADD_APP, homeLanding(null, asks = false, app = null))
    }

    @Test fun `a focus nobody moved goes along when Home lands elsewhere`() {
        assertTrue(followsLanding("appA", "cw1", untouched = true))
        assertTrue(followsLanding("appA", STATUS_BUTTON, untouched = true))
        assertFalse(followsLanding("appA", "cw1", untouched = false)) // the person chose it
        assertFalse(followsLanding("cw1", "cw2", untouched = true)) // a title that arrives in front takes nothing
        assertFalse(followsLanding("appA", "appA", untouched = true))
    }

    @Test fun `the line over the apps stays in view, the rows below settle at the top`() {
        val apps = 70f..260f
        assertEquals(0f, homeScroll(offset = 116f, headroom = 52f, apps = apps, toTop = 0f))
        assertEquals(-70f, homeScroll(offset = 46f, headroom = 52f, apps = 0f..190f, toTop = -70f))
        assertEquals(248f, homeScroll(offset = 300f, headroom = 52f, apps = apps, toTop = 0f))
        assertEquals(64f, homeScroll(offset = 116f, headroom = 52f, apps = null, toTop = 0f)) // Up Next is there
    }

    @Test fun `only what needs an answer has a button`() {
        assertTrue(statusAsks(PlexState.SignedOut))
        assertTrue(statusAsks(PlexState.Error("no")))
        assertFalse(statusAsks(PlexState.Connecting))
        assertFalse(statusAsks(PlexState.Unknown))
    }

    // ---------------------------------------------------------------- an OK that counts for nothing

    @Test fun `the second half of a double OK presses nothing on the page it opened`() {
        for (after in listOf(100L, 300L, 450L)) assertTrue(strayOk(held = false, hidden = false, afterMenu = false, sinceChangeMs = after))
        assertFalse(strayOk(held = false, hidden = false, afterMenu = false, sinceChangeMs = DOUBLE_PRESS_MS))
    }

    @Test fun `a page come back to waits for nothing`() {
        assertFalse(strayOk(held = false, hidden = false, afterMenu = false, sinceChangeMs = null))
    }

    @Test fun `a hold opens a menu as ever, but never on a covered tile`() {
        assertFalse(strayOk(held = true, hidden = false, afterMenu = true, sinceChangeMs = 100))
        assertTrue(strayOk(held = true, hidden = true, afterMenu = false, sinceChangeMs = null))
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

    @Test fun `an OK that closed a screen does not press what was under it, a Back does not make OK wait`() {
        val a = Arrival(2, "sign-in")
        a.ok(1_000); a.at(1, "home", 1_020) // Skip for Now
        assertEquals(200L, a.sinceChange(1_220))
        a.at(2, "player", 5_000); a.ok(5_100)
        a.at(1, "home", 9_000) // Back, and OK at once plays on
        assertNull(a.sinceChange(9_050))
    }

    // ---------------------------------------------------------------- focus that no key reaches

    private fun lost(
        screen: Screen, windowFocused: Boolean = true, menu: Boolean = false, anyFocus: Boolean = true, homeFocused: Boolean = false,
    ) = focusLost(screen, windowFocused, menu, anyFocus, homeFocused)

    @Test fun `a screen that leaves the focus on Home's tile loses it`() {
        for (screen in listOf(Screen.Search, Screen.Settings, Screen.ManageApps, Screen.ServerPick, Screen.Seerr, Screen.Detail("1"), Screen.Login, Screen.JellyfinLogin)) {
            assertTrue("$screen", lost(screen, homeFocused = true))
            assertFalse("$screen", lost(screen)) // it has taken it
        }
        assertFalse(lost(Screen.Home, homeFocused = true)) // Home's own tile is where it belongs
    }

    @Test fun `nothing with the focus is lost on every screen but the player`() {
        for (screen in listOf(Screen.Home, Screen.Search, Screen.Trailer)) assertTrue("$screen", lost(screen, anyFocus = false))
        assertFalse(lost(Screen.Player("1"), anyFocus = false))
    }

    @Test fun `what holds the focus itself is left alone`() {
        assertFalse(lost(Screen.Player("1"), homeFocused = true))
        assertFalse(lost(Screen.Trailer, homeFocused = true))
        assertFalse(lost(Screen.Search, menu = true, homeFocused = true))
        assertFalse(lost(Screen.Home, menu = true, anyFocus = false))
        // Another window is in front (a screensaver, the microphone's question).
        assertFalse(lost(Screen.Search, windowFocused = false, homeFocused = true))
        assertFalse(lost(Screen.Home, windowFocused = false, anyFocus = false))
    }

    @Test fun `keys do nothing on the tile a screen covers`() {
        assertTrue(focusCovered(Screen.Search, homeFocused = true))
        assertFalse(focusCovered(Screen.Search, homeFocused = false))
        assertFalse(focusCovered(Screen.Home, homeFocused = true))
    }

    // ---------------------------------------------------------------- what is said and asked

    @Test fun `only an answer says there are no episodes`() {
        assertEquals("Plex did not answer. Shelf keeps trying.", emptySeasonLine(missed = true, "Plex"))
        assertEquals("This season has no episodes.", emptySeasonLine(missed = false, "Plex"))
        assertEquals("Jellyfin did not answer. The episodes of Alpha are not here yet.", noEpisodeLine("Alpha", missed = true, "Jellyfin"))
        assertEquals("Alpha has no episode to play.", noEpisodeLine("Alpha", missed = false, "Jellyfin"))
    }

    @Test fun `a sign-out says what goes with it`() {
        assertTrue("Downloads" in signOutQuestion(jellyfin = false, downloads = true))
        assertFalse("Downloads" in signOutQuestion(jellyfin = false, downloads = false))
        assertTrue("password" in signOutQuestion(jellyfin = true, downloads = true))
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
