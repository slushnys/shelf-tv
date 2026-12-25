package dev.shelf.tv.ui

import dev.shelf.tv.jellyfin.JellyfinClient
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMarker
import dev.shelf.tv.plex.PlexServer
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the server was told of playback, and what it is still owed. */
class PlaybackReportsTest {
    private val film = PlexItem(ratingKey = "1", type = "movie", duration = 120_000)
    private val episode = PlexItem(ratingKey = "jf:e1", type = "episode", duration = 100_000, markers = listOf(PlexMarker("credits", 80_000, 100_000, isFinal = true)))
    private fun r(seq: Long, state: String = "stopped", at: Long = seq * 1000) = PlaybackReport(seq, film, state, at, 120_000)

    // ---------- the rule ----------

    @Test fun theNewestUnansweredReportIsOwed() {
        assertEquals(r(1), owedAfter(null, 0, r(1), settled = false))
        assertEquals(r(2), owedAfter(r(1), 0, r(2), settled = false))
        assertEquals(r(2), owedAfter(r(2), 0, r(1), settled = false)) // the older one's failure came later
        assertNull(owedAfter(r(1), 0, r(2), settled = true))
        assertNull(owedAfter(r(1), 0, r(1), settled = true)) // sent late
        assertEquals(r(3), owedAfter(r(3), 0, r(2), settled = true)) // a late answer does not forget the newer one
        assertNull(owedAfter(null, 2, r(1), settled = false)) // nor brings an older position back
    }

    @Test fun aPlayingFilmsReportIsNotSentLateButReplacesAnOlderOne() {
        assertFalse(sendsLate(r(1, "playing")))
        assertTrue(sendsLate(r(1, "paused")) && sendsLate(r(1, "stopped")))
        assertEquals("playing", owedAfter(r(1, "paused"), 0, r(2, "playing"), settled = false)?.state)
    }

    @Test fun aSeekWhilePausedIsAMove() {
        assertTrue(movedSinceReport(74_000, 20_000))
        assertFalse(movedSinceReport(74_000, 74_400))
    }

    @Test fun anOwedPositionCountsForTheNextPlay() {
        val old = film.copy(viewOffset = 10_000)
        assertEquals(58_000L, withOwed(old, r(1, at = 58_000)).viewOffset)
        assertNull(withOwed(old, r(1, at = 119_000)).viewOffset) // finished: from the beginning
        assertEquals(old, withOwed(old, null))
        assertEquals(old, withOwed(old, r(1, "playing", 58_000)))
    }

    // ---------- against a server ----------

    @Test fun aStopTheServerMissedIsSentWhenItAnswersAgain() = runBlocking {
        val asked = AtomicInteger()
        FakeHttp { if (asked.incrementAndGet() <= 2) Reply(503) else Reply() }.use { f ->
            val c = PlexClient("c"); val s = PlexServer("s", "S", f.base, "t")
            val reports = PlaybackReports()
            assertFalse(reports.send(c, s, reports.next(film, "playing", 50_000, 120_000)))
            assertTrue(reports.due().isEmpty())
            assertFalse(reports.send(c, s, reports.next(film, "stopped", 58_000, 120_000)))
            val due = reports.due().single()
            assertEquals(58_000L, due.atMs)
            assertTrue(reports.send(c, s, due))
            assertTrue(reports.due().isEmpty())
            assertTrue(f.asked.last().path.contains("state=stopped&time=58000"))
        }
    }

    @Test fun aRefusedReportIsNotOwed() = runBlocking {
        FakeHttp { Reply(404) }.use { f ->
            val reports = PlaybackReports()
            assertTrue(reports.send(PlexClient("c"), PlexServer("s", "S", f.base, "t"), reports.next(film, "stopped", 1, 2)))
            assertTrue(reports.due().isEmpty())
        }
    }

    @Test fun aSignOutForgetsWhatIsOwedAlsoWhatFailsAfterIt() = runBlocking {
        val reports = PlaybackReports()
        val s = PlexServer("s", "S", "http://127.0.0.1:1", "t")
        assertFalse(reports.send(PlexClient("c"), s, reports.next(film, "stopped", 1, 2)))
        assertEquals(1, reports.due().size)
        reports.clear()
        assertTrue(reports.due().isEmpty())
        FakeHttp { reports.clear(); Reply(503) }.use { f ->
            reports.send(PlexClient("c"), s.copy(baseUrl = f.base), reports.next(film, "stopped", 1, 2))
            assertTrue(reports.due().isEmpty())
        }
    }

    @Test fun jellyfinIsOwedTheWatchedMarkToo() = runBlocking {
        var down = true
        FakeHttp { a -> if (down && "UserPlayedItems" in a.path) Reply(503) else Reply(204) }.use { f ->
            val c = JellyfinClient("d", "1", "TV"); val s = JellyfinClient.server(f.base, "srv", "J", "t", "u")
            val reports = PlaybackReports()
            assertFalse(reports.send(c, s, reports.next(episode, "stopped", 85_000, 100_000))) // in its final credits
            down = false
            assertTrue(reports.send(c, s, reports.due().single()))
            assertEquals("POST", f.asked.last { "UserPlayedItems" in it.path }.method)
            // Not finished: no mark.
            val before = f.asked.count { "UserPlayedItems" in it.path }
            assertTrue(reports.send(c, s, reports.next(episode, "stopped", 40_000, 100_000)))
            assertEquals(before, f.asked.count { "UserPlayedItems" in it.path })
        }
    }

    // ---------- the direct stream's decision ----------

    private fun decision(reply: Reply): Result<dev.shelf.tv.server.DirectStreamPlan> = runBlocking {
        FakeHttp { reply }.use { f -> runCatching { PlexClient("c").directStream(PlexServer("s", "S", f.base, "t"), film, 0, "sess", 12, null, "") } }
    }

    @Test fun aDecisionNeverAnsweredIsNoRefusal() {
        for (code in listOf(500, 503, 429)) assertEquals(code, (decision(Reply(code)).exceptionOrNull() as PlexHttpException).code)
        val down = runBlocking { runCatching { PlexClient("c").directStream(PlexServer("s", "S", "http://127.0.0.1:1", "t"), film, 0, "sess", 12, null, "") } }
        assertTrue(down.exceptionOrNull() is IOException)
        for (r in listOf(decision(Reply(503)), down)) assertEquals(RequestFailure.NO_ANSWER, requestFailure(r.exceptionOrNull()!!))
    }

    @Test fun anAnswerIsARefusalOrAPlan() {
        assertTrue(decision(Reply(400, "no")).getOrThrow().refusal!!.contains("http=400"))
        assertTrue(decision(Reply(200, "not json")).getOrThrow().refusal!!.startsWith("decision failed"))
        val video = """{"MediaContainer":{"generalDecisionCode":1001,"transcodeDecisionCode":1001,"Metadata":[{"Media":[{"Part":[{"Stream":[{"id":11,"streamType":1,"decision":"%s"}]}]}]}]}}"""
        assertNull(decision(Reply(200, video.format("copy"))).getOrThrow().refusal)
        assertEquals("video=transcode", decision(Reply(200, video.format("transcode"))).getOrThrow().refusal)
    }
}
