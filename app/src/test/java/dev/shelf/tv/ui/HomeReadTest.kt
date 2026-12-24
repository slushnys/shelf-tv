package dev.shelf.tv.ui

import dev.shelf.tv.jellyfin.JellyfinClient
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home and a library read from a pretend server that fails in part, then answers. */
class HomeReadTest {
    private fun list(vararg keys: String, type: String = "movie") =
        Reply(body = """{"MediaContainer":{"Metadata":[${keys.joinToString(",") { """{"ratingKey":"$it","type":"$type","title":"$it"}""" }}]}}""")
    private val libraries = Reply(body = """{"MediaContainer":{"Directory":[{"key":"1","type":"movie","title":"Movies"},{"key":"2","type":"show","title":"TV"}]}}""")
    private fun keys(l: List<PlexItem>) = l.map { it.ratingKey }

    private fun plex(vararg routes: Pair<String, List<Reply>>, test: suspend (PlexClient, PlexServer, FakeHttp) -> Unit) =
        FakeHttp(Script(*routes)).use { f -> runBlocking { test(PlexClient("c"), PlexServer("s", "S", f.base, "t"), f) } }

    private fun failure(block: suspend () -> Unit): Exception? = runBlocking { try { block(); null } catch (e: Exception) { e } }

    @Test fun oneFailingSectionKeepsItsRowAndComesBackWithTheNextRead() = plex(
        "/hubs/continueWatching" to listOf(list("u")),
        "/library/sections/1/all" to listOf(list("m1"), Reply(500), list("m2")),
        "/library/sections/2/all" to listOf(list("t1", type = "show")),
        "/library/sections" to listOf(libraries),
    ) { c, s, _ ->
        val first = readHome(c, s)
        assertTrue(first.complete)
        val shown = homeAfter(HomeContent(), first)
        val second = readHome(c, s)
        assertFalse(second.complete)
        assertFalse(savesHome(second, s, "s"))
        assertEquals(shown, homeAfter(shown, second))
        val third = readHome(c, s)
        assertTrue(savesHome(third, s, "s"))
        assertEquals(listOf("m2"), keys(homeAfter(shown, third).recent.first().items))
    }

    @Test fun aServerThatIsStartingIsAFailureThenAnAnswer() = plex(
        "/hubs/continueWatching" to listOf(list("u")),
        "/library/sections/" to listOf(list("m1")),
        "/library/sections" to listOf(Reply(503), libraries),
    ) { c, s, _ ->
        assertEquals(503, (failure { readHome(c, s) } as PlexHttpException).code)
        assertTrue(readHome(c, s).complete)
    }

    @Test fun onDeckNeverStandsInForAHubThatFailed() = plex(
        "/hubs/continueWatching" to listOf(Reply(500), Reply(404), list()),
        "/library/onDeck" to listOf(list("deck")),
    ) { c, s, f ->
        assertEquals(500, (failure { c.continueWatching(s) } as PlexHttpException).code)
        assertTrue(f.asked.none { "onDeck" in it.path })
        assertEquals(listOf("deck"), keys(c.continueWatching(s).items)) // an older server without the hub
        assertEquals(listOf("deck"), keys(c.continueWatching(s).items)) // an empty hub
    }

    @Test fun aBusyServerDoesNotChangeTheOrderOfNewShows() = plex(
        "sort=episode.addedAt" to listOf(Reply(503), Reply(400)),
        "sort=addedAt" to listOf(list("byShow", type = "show")),
    ) { c, s, _ ->
        val shows = PlexSection("2", "show", "TV")
        assertEquals(503, (failure { c.recentlyAdded(s, shows) } as PlexHttpException).code)
        assertEquals(listOf("byShow"), keys(c.recentlyAdded(s, shows))) // a server that does not take the sort
    }

    @Test fun jellyfinWithoutItsNextUpIsAPartNotAShorterList() {
        fun jf(vararg items: String) = Reply(body = """{"Items":[${items.joinToString(",")}]}""")
        val film = """{"Id":"film","Type":"Movie","Name":"Film","UserData":{"PlaybackPositionTicks":600000000}}"""
        val next = """{"Id":"e2","Type":"Episode","Name":"Two","SeriesId":"show"}"""
        FakeHttp(Script("/UserItems/Resume" to listOf(jf(film)), "/Shows/NextUp" to listOf(jf(next), Reply(500)), "/UserViews" to listOf(jf()))).use { f ->
            runBlocking {
                val c = JellyfinClient("d", "1", "TV")
                val s = JellyfinClient.server(f.base, "srv", "S", "t", "u")
                val shown = homeAfter(HomeContent(), readHome(c, s))
                assertEquals(listOf("jf:film", "jf:e2"), keys(shown.upNext))
                val part = readHome(c, s)
                assertFalse(part.complete)
                assertEquals(listOf("jf:film", "jf:e2"), keys(homeAfter(shown, part).upNext))
            }
        }
    }

    private val movies = listOf(PlexSection("1", "movie", "Movies"))
    private fun page(from: Int, count: Int, total: Int) = Reply(
        body = """{"MediaContainer":{"totalSize":$total,"Metadata":[${(from until from + count).joinToString(",") { """{"ratingKey":"$it","type":"movie","title":"$it"}""" }}]}}""",
    )

    @Test fun aLibraryWhoseSecondPageFailsIsNoLibraryAndLoadsWholeLater() = plex(
        "Container-Start=0&" to listOf(page(0, 70, 100)),
        "Container-Start=70&" to listOf(Reply(500), page(70, 30, 100)),
    ) { c, s, _ ->
        var got = 0
        assertEquals(500, (failure { readLibrary(c, s, movies, "titleSort") { got = it.size } } as PlexHttpException).code)
        assertEquals(70, got)
        assertEquals(100, readLibrary(c, s, movies, "titleSort").size)
    }

    @Test fun aLibraryOfAServerThatWasLeftIsNotHandedOn() = plex("Container-Start=0&" to listOf(page(0, 2, 2))) { c, s, _ ->
        var got = 0
        assertTrue(failure { readLibrary(c, s, movies, "titleSort", current = { false }) { got++ } } is java.io.IOException)
        assertEquals(0, got)
    }
}
