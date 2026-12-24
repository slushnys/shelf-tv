package dev.shelf.tv.ui

import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.server.ServerKind
import dev.shelf.tv.server.UpNext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class HomeRulesTest {
    private val movies = PlexSection("1", "movie", "Movies")
    private val shows = PlexSection("2", "show", "TV Shows")
    private fun item(key: String, show: String? = null, at: Long? = null) =
        PlexItem(ratingKey = key, type = if (show != null) "episode" else "movie", title = key, grandparentRatingKey = show, viewOffset = at)
    private fun keys(l: List<PlexItem>) = l.map { it.ratingKey }

    private val shown = HomeContent(
        upNext = listOf(item("a"), item("e1", show = "s")),
        recent = listOf(LibraryShelf(movies, listOf(item("m1"))), LibraryShelf(shows, listOf(item("t1")))),
        sections = listOf(movies, shows),
    )

    // ---------- what an answer changes ----------

    @Test fun aSectionThatFailedKeepsItsRow() {
        val answer = HomeAnswer(listOf(movies, shows), UpNext(listOf(item("b"))), mapOf("1" to null, "2" to listOf(item("t2"))))
        val home = homeAfter(shown, answer)
        assertFalse(answer.complete)
        assertEquals(listOf("b"), keys(home.upNext))
        assertEquals(listOf(listOf("m1"), listOf("t2")), home.recent.map { keys(it.items) })
    }

    @Test fun aLibraryThatIsGoneLeavesAndAnEmptyOneToo() {
        val gone = homeAfter(shown, HomeAnswer(listOf(movies), UpNext(emptyList()), mapOf("1" to listOf(item("m1")))))
        assertEquals(listOf("1"), gone.recent.map { it.section.key })
        assertTrue(gone.upNext.isEmpty())
        val empty = HomeAnswer(listOf(movies, shows), UpNext(emptyList()), mapOf("1" to emptyList(), "2" to listOf(item("t1"))))
        assertTrue(empty.complete)
        assertEquals(listOf("2"), homeAfter(shown, empty).recent.map { it.section.key })
    }

    @Test fun aSectionThatFailedWithNothingShownYetHasNoRow() {
        val answer = HomeAnswer(listOf(movies), null, mapOf("1" to null))
        assertEquals(HomeContent(sections = listOf(movies)), homeAfter(HomeContent(), answer))
        assertFalse(answer.complete)
    }

    @Test fun upNextThatFailedStays() {
        val answer = HomeAnswer(listOf(movies), null, mapOf("1" to listOf(item("m1"))))
        assertEquals(shown.upNext, homeAfter(shown, answer).upNext)
        assertFalse(answer.complete)
    }

    @Test fun withoutNextUpTheNextEpisodesShownStayAfterTheTitlesInProgress() {
        val before = shown.copy(upNext = listOf(item("old", at = 5), item("n1", show = "s1"), item("n2", show = "s2")))
        // s1 has an episode in progress now: its next one is not beside it. "old" is no longer in progress: gone.
        val read = UpNext(listOf(item("p1", show = "s1", at = 9), item("film", at = 3)), complete = false)
        val home = homeAfter(before, HomeAnswer(emptyList(), read, emptyMap()))
        assertEquals(listOf("p1", "film", "n2"), keys(home.upNext))
    }

    // ---------- whose Home ----------

    private val own = PlexServer("own", "Own", "http://o", "t")
    private val other = PlexServer("other", "Other", "http://x", "t")
    private val jellyfin = PlexServer("jf:1", "Jf", "http://j", "t", ServerKind.JELLYFIN, "u")
    private val whole = HomeAnswer(emptyList(), UpNext(emptyList()), emptyMap())
    private val part = HomeAnswer(emptyList(), null, emptyMap())

    @Test fun onlyAWholeHomeOfTheUsersOwnServerIsSaved() {
        assertTrue(savesHome(whole, own, "own"))
        assertTrue(savesHome(whole, own, null))
        assertFalse(savesHome(part, own, "own"))
        assertFalse(savesHome(whole, other, "own"))
        assertTrue(savesHome(whole, jellyfin, "own")) // the Plex choice says nothing about a Jellyfin server
    }

    @Test fun theHeroStaysOnAGridTitle() {
        val known = listOf(item("a"))
        assertFalse(spotlightGone(homeTabOpen = false, known, "gridTitle"))
        assertTrue(spotlightGone(homeTabOpen = true, known, "gridTitle"))
        assertFalse(spotlightGone(homeTabOpen = true, known, "a"))
    }

    // ---------- asking again ----------

    @Test fun waitsGrowToAMinute() {
        assertEquals(listOf(4L, 8L, 16L, 32L, 60L, 60L), (0..5).map { retryWait(it) / 1000 })
        assertEquals(60_000L, retryWait(10_000))
    }

    @Test fun whenTheServerIsLookedUpAnew() {
        val away = java.net.ConnectException("refused")
        assertFalse(looksUpAfter(away, 59_000))
        assertTrue(looksUpAfter(away, 61_000))
        assertFalse(looksUpAfter(PlexHttpException(503, "u"), Long.MAX_VALUE / 4)) // starting: it is where it was
        assertTrue(looksUpAfter(PlexHttpException(404, "u"), 61_000)) // another machine at that address
        assertTrue(looksUpAfter(PlexHttpException(401, "u"), 11_000))
        assertFalse(looksUpAfter(PlexHttpException(401, "u"), 1_000)) // a server that goes on refusing makes no loop
    }

    @Test fun theNetworkSignalIsLostOnlyToARunningConnect() {
        assertEquals(NetworkStep.SKIP, networkStep(connecting = true, ready = true, failing = true))
        assertEquals(NetworkStep.REFRESH_AND_LOOK_UP, networkStep(connecting = false, ready = true, failing = true))
        assertEquals(NetworkStep.REFRESH, networkStep(connecting = false, ready = true, failing = false))
        assertEquals(NetworkStep.LOOK_UP, networkStep(connecting = false, ready = false, failing = true))
    }

    @Test fun whichEventsChangeTheLibrary() {
        fun entry(rest: String) = """{"NotificationContainer":{"type":"timeline","TimelineEntry":[{"itemID":"5",$rest}]}}"""
        assertTrue(libraryChanged("timeline", entry(""""state":5""")))
        assertTrue(libraryChanged("timeline", entry(""""state":9,"metadataState":"deleted"""")))
        assertTrue(libraryChanged("timeline", entry(""""state": 9""")))
        assertTrue(libraryChanged("timeline", entry(""""metadataState":"deleted"""")))
        assertFalse(libraryChanged("timeline", entry(""""state":3,"metadataState":"loading"""")))
        assertFalse(libraryChanged("playing", entry(""""state":5""")))
    }

    // ---------- "none" ----------

    @Test fun noneIsAskedAgainAfterADayAValueIsNot() {
        val day = 24 * 3_600_000L
        assertFalse(stillKnown(null, 0))
        assertTrue(stillKnown(Looked<String>(null, 100), 100 + day - 1))
        assertFalse(stillKnown(Looked<String>(null, 100), 100 + day))
        assertTrue(stillKnown(Looked("url", 100), 100 + 30 * day))
    }

    // ---------- what is said ----------

    private fun at(day: Int, hour: Int, minute: Int) = Calendar.getInstance().run { clear(); set(2026, Calendar.DECEMBER, day, hour, minute); timeInMillis }
    private val says = Moments(
        time = { ms -> Calendar.getInstance().run { timeInMillis = ms; "%02d:%02d".format(get(Calendar.HOUR_OF_DAY), get(Calendar.MINUTE)) } },
        day = { ms -> Calendar.getInstance().run { timeInMillis = ms; "Dec ${get(Calendar.DAY_OF_MONTH)}" } },
    )

    @Test fun healthKeepsWhenItWasLastGoodAndWhenTheTroubleBegan() {
        val good = HomeHealth().after(null, 10, 12)
        assertEquals(HomeHealth(goodAt = 12), good)
        val silent = good.after(HomeTrouble.SILENT, 100, 108)
        assertEquals(HomeHealth(goodAt = 12, trouble = HomeTrouble.SILENT, since = 100), silent)
        assertEquals(silent, silent.after(HomeTrouble.SILENT, 200, 208)) // still the same silence
        assertEquals(HomeHealth(goodAt = 300), silent.copy(said = true).after(null, 299, 300))
    }

    @Test fun whatFailedLoadsAgainOnceTheServerAnswers() {
        assertTrue(loadsAgain(HomeTrouble.SILENT, null, missed = false))
        assertTrue(loadsAgain(HomeTrouble.SILENT, HomeTrouble.PARTIAL, missed = false))
        assertTrue(loadsAgain(null, null, missed = true)) // a grid's page failed, Home never did
        assertFalse(loadsAgain(HomeTrouble.PARTIAL, HomeTrouble.PARTIAL, missed = false)) // nothing new
        assertFalse(loadsAgain(HomeTrouble.PARTIAL, HomeTrouble.SILENT, missed = true))
        assertFalse(loadsAgain(null, null, missed = false))
    }

    @Test fun troubleIsToldAfterFiveSecondsAndNotRightAtAWake() {
        assertEquals(5_000L, troubleWait(began = 1_000, wokeAt = 0, now = 1_000))
        assertEquals(0L, troubleWait(began = 1_000, wokeAt = 0, now = 9_000)) // the refresh itself took 8 s to fail
        assertEquals(4_800L, troubleWait(began = 1_000, wokeAt = 900_000, now = 900_200)) // away since before the standby
    }

    @Test fun theLineNamesTheServerAndTheTime() {
        val now = at(25, 22, 0)
        val h = HomeHealth(goodAt = at(25, 21, 40), trouble = HomeTrouble.SILENT, since = at(25, 21, 43), said = true)
        assertEquals("Plex is not answering. Showing what was here at 21:40.", troubleLine(h, "Plex", true, now, says))
        assertEquals("Plex is not answering. Showing what was here on Dec 24, 21:40.", troubleLine(h.copy(goodAt = at(24, 21, 40)), "Plex", true, now, says))
        assertEquals("Jellyfin is not answering. Shelf keeps trying.", troubleLine(h, "Jellyfin", false, now, says))
        assertEquals("Plex is not answering. Shelf keeps trying.", troubleLine(h.copy(goodAt = null), "Plex", true, now, says))
        assertEquals("Plex is not answering. Shelf keeps trying.", troubleLine(h.copy(goodAt = now + 1), "Plex", true, now, says)) // the clock was wrong
        assertNull(troubleLine(h.copy(said = false), "Plex", true, now, says))
        assertNull(troubleLine(HomeHealth(goodAt = now), "Plex", true, now, says))
        assertEquals(
            "Jellyfin did not send all of Home. Shelf keeps asking for the rest.",
            troubleLine(h.copy(trouble = HomeTrouble.PARTIAL), "Jellyfin", true, now, says),
        )
    }

    @Test fun nothingInProgressOnlyAfterAWholeRead() {
        assertEquals("Reading your Plex library", emptyUpNextLine(HomeHealth(), "Plex", null))
        assertEquals("Reading your Plex library", emptyUpNextLine(HomeHealth(trouble = HomeTrouble.SILENT), "Plex", null))
        assertTrue(emptyUpNextLine(HomeHealth(goodAt = 1), "Plex", null).startsWith("Nothing in progress"))
        assertEquals("away", emptyUpNextLine(HomeHealth(goodAt = 1), "Plex", "away"))
    }

    @Test fun theAccountRowSaysTheSame() {
        val now = at(25, 22, 0)
        val h = HomeHealth(goodAt = 1, trouble = HomeTrouble.SILENT, since = at(25, 21, 43), said = true)
        assertEquals("Plex is not answering since 21:43. Press OK to try again", accountLine(h, "Plex", "Connected", now, says))
        assertEquals("Connected", accountLine(h.copy(said = false), "Plex", "Connected", now, says))
        assertEquals("Connected", accountLine(HomeHealth(goodAt = 1), "Plex", "Connected", now, says))
    }

    @Test fun aPartOfALibraryIsNeverShownAsAllOfIt() {
        assertEquals(GridNote(), gridNote(complete = true, partial = false, previous = true, error = "HTTP 500"))
        assertEquals(GridNote(), gridNote(complete = false, partial = true, previous = false, error = null)) // the rest is on its way
        assertTrue(gridNote(complete = false, partial = true, previous = true, error = "HTTP 500").under!!.startsWith("The rest did not load"))
        assertTrue(gridNote(complete = false, partial = false, previous = true, error = "HTTP 500").beside!!.startsWith("This order did not load"))
        assertEquals("Couldn't load library: HTTP 500", gridNote(complete = false, partial = false, previous = false, error = "HTTP 500").under)
        assertEquals("Loading…", gridNote(complete = false, partial = false, previous = false, error = null).under)
    }
}
