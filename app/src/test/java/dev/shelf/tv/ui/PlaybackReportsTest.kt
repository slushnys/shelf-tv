package dev.shelf.tv.ui

import dev.shelf.tv.jellyfin.JellyfinClient
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMarker
import dev.shelf.tv.plex.PlexMedia
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.data.ListFile
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the server was told of playback, and what it is still owed. */
class PlaybackReportsTest {
    @get:Rule val folder = TemporaryFolder()
    private val film = PlexItem(ratingKey = "1", type = "movie", duration = 120_000)
    private val episode = PlexItem(ratingKey = "jf:e1", type = "episode", duration = 100_000, markers = listOf(PlexMarker("credits", 80_000, 100_000, isFinal = true)))
    private fun r(seq: Long, state: String = "stopped", at: Long = seq * 1000) = PlaybackReport(seq, film, state, at, 120_000)

    private fun CoroutineScope.reports(file: ListFile<PlaybackReport>? = null, token: String? = "ACCOUNT", jfUser: String? = "u", clock: () -> Long = System::currentTimeMillis) =
        PlaybackReports(this, file, { token }, { jfUser }, clock)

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
            val reports = reports()
            assertFalse(reports.send(c, s, reports.next(s, film, "playing", 50_000, 120_000)))
            assertTrue(reports.due(s).isEmpty())
            assertFalse(reports.send(c, s, reports.next(s, film, "stopped", 58_000, 120_000)))
            val due = reports.due(s).single()
            assertEquals(58_000L, due.atMs)
            assertTrue(reports.send(c, s, due))
            assertTrue(reports.due(s).isEmpty())
            assertTrue(f.asked.last().path.contains("state=stopped&time=58000"))
        }
    }

    @Test fun aRefusedReportIsNotOwed() = runBlocking {
        FakeHttp { Reply(404) }.use { f ->
            val reports = reports()
            val s = PlexServer("s", "S", f.base, "t")
            assertTrue(reports.send(PlexClient("c"), s, reports.next(s, film, "stopped", 1, 2)))
            assertTrue(reports.due(s).isEmpty())
        }
    }

    @Test fun aSignOutForgetsWhatIsOwedAlsoWhatFailsAfterIt() = runBlocking {
        val reports = reports()
        val s = PlexServer("s", "S", "http://127.0.0.1:1", "t")
        assertFalse(reports.send(PlexClient("c"), s, reports.next(s, film, "stopped", 1, 2)))
        assertEquals(1, reports.due(s).size)
        reports.forget(jellyfin = false)
        assertTrue(reports.due(s).isEmpty())
        FakeHttp { reports.forget(jellyfin = false); Reply(503) }.use { f ->
            reports.send(PlexClient("c"), s.copy(baseUrl = f.base), reports.next(s, film, "stopped", 1, 2))
            assertTrue(reports.due(s).isEmpty())
        }
    }

    @Test fun jellyfinIsOwedTheWatchedMarkToo() = runBlocking {
        var down = true
        FakeHttp { a -> if (down && "UserPlayedItems" in a.path) Reply(503) else Reply(204) }.use { f ->
            val c = JellyfinClient("d", "1", "TV"); val s = JellyfinClient.server(f.base, "srv", "J", "t", "u")
            val reports = reports()
            assertFalse(reports.send(c, s, reports.next(s, episode, "stopped", 85_000, 100_000))) // in its final credits
            down = false
            assertTrue(reports.send(c, s, reports.due(s).single()))
            assertEquals("POST", f.asked.last { "UserPlayedItems" in it.path }.method)
            // Not finished: no mark.
            val before = f.asked.count { "UserPlayedItems" in it.path }
            assertTrue(reports.send(c, s, reports.next(s, episode, "stopped", 40_000, 100_000)))
            assertEquals(before, f.asked.count { "UserPlayedItems" in it.path })
        }
    }

    // ---------- over a restart ----------

    /** A pretend Plex with one film, "1": down, or taking reports; [seenAt]: when it says the film was last watched (seconds). */
    private inner class Plex : AutoCloseable {
        @Volatile var down = true
        @Volatile var code = 200
        @Volatile var seenAt: Long? = null
        @Volatile var takesMs = 0L
        val f = FakeHttp { a ->
            when {
                down -> Reply(503)
                a.path.startsWith("/:/timeline") -> { Thread.sleep(takesMs); Reply(code) }
                else -> Reply(body = """{"MediaContainer":{"Metadata":[{"ratingKey":"1","type":"movie","title":"F","duration":120000,"viewOffset":7000${seenAt?.let { ",\"lastViewedAt\":$it" } ?: ""}}]}}""")
            }
        }
        val c = PlexClient("c")
        val s = PlexServer("s", "S", f.base, "t")
        fun told() = f.asked.filter { it.path.startsWith("/:/timeline") }.map { Regex("state=\\w+&time=\\d+").find(it.path)!!.value }
        override fun close() = f.close()
    }

    private fun file() = ListFile(folder.root, "reports.json", PlaybackReport.serializer())
    private fun onDisk() = file().load()
    private suspend fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!done()) { assertTrue(what, System.nanoTime() < end); delay(5) }
    }

    /** One run of Shelf: [block], and then it is ended without a word. */
    private suspend fun CoroutineScope.run(token: String? = "ACCOUNT", jfUser: String? = "u", clock: () -> Long = System::currentTimeMillis, block: suspend (PlaybackReports) -> Unit) {
        val scope = CoroutineScope(coroutineContext + Job())
        try { scope.reports(file(), token, jfUser, clock).let { it.ready(); block(it) } } finally { scope.cancel() }
    }

    @Test fun aStopIsStillOwedAfterARestartAndSentOnce() = runBlocking {
        Plex().use { p ->
            run { r -> r.send(p.c, p.s, r.next(p.s, film, "stopped", 58_000, 120_000)); until("written") { onDisk().size == 1 } }
            p.down = false
            run { r ->
                assertEquals(58_000L, r.owedFor(p.s, "1")?.atMs)
                assertEquals("on every screen before the server knows", 58_000L, OwedClient(p.c, r).metadata(p.s, "1")?.viewOffset)
                assertEquals(58_000L, OwedClient(p.c, r).recentlyAdded(p.s, PlexSection("2", "movie"), 5).single().viewOffset)
                val before = p.told().size
                assertEquals(Late.SENT, r.sendLate(p.c, p.s, r.due(p.s).single()))
                assertEquals(listOf("state=stopped&time=58000"), p.told().drop(before))
                assertTrue(r.due(p.s).isEmpty())
                until("gone from the disk") { onDisk().isEmpty() }
            }
            run { r -> assertTrue("never twice", r.due(p.s).isEmpty()) }
        }
    }

    @Test fun aFilmThatPlayedWhenShelfWasEndedWasLeftThere() = runBlocking {
        Plex().use { p ->
            run { r ->
                r.send(p.c, p.s, r.next(p.s, film, "stopped", 20_000, 120_000)); r.send(p.c, p.s, r.next(p.s, film, "playing", 40_000, 120_000))
                until("written") { onDisk().singleOrNull()?.atMs == 40_000L }
            }
            run { r -> assertEquals("stopped" to 40_000L, r.due(p.s).single().let { it.state to it.atMs }) }
        }
    }

    @Test fun aReportOnItsWayIsNotLostEither() = runBlocking {
        Plex().use { p ->
            p.down = false; p.takesMs = 600
            run { r ->
                val sending = async(kotlinx.coroutines.Dispatchers.Default) { runCatching { r.send(p.c, p.s, r.next(p.s, film, "stopped", 58_000, 120_000)) } }
                until("written before the answer") { onDisk().size == 1 }
                assertTrue("not sent a second time meanwhile", r.due(p.s).isEmpty())
                sending.cancel()
            }
            run { r -> assertEquals(58_000L, r.due(p.s).single().atMs) }
        }
    }

    @Test fun aServerThatAnswersCostsNoWriteWhileAFilmPlays() = runBlocking {
        Plex().use { p ->
            p.down = false
            run { r ->
                repeat(3) { r.send(p.c, p.s, r.next(p.s, film, "playing", 1_000L * it, 120_000)) }
                delay(1_300)
                assertTrue(folder.root.list()!!.isEmpty())
            }
        }
    }

    @Test fun whatWasWatchedElsewhereSinceIsNotOverwritten() = runBlocking {
        val made = 1_800_000_000_000L
        fun late(seen: Long?, at: Long = made): Pair<Late, Int> = runBlocking {
            Plex().use { p ->
                file().save(emptyList())
                run(clock = { at }) { r -> r.send(p.c, p.s, r.next(p.s, film, "stopped", 58_000, 120_000)); until("written") { onDisk().size == 1 } }
                p.down = false; p.seenAt = seen
                var end: Late? = null
                val before = p.told().size
                run { r ->
                    end = r.sendLate(p.c, p.s, r.due(p.s).single())
                    assertTrue(r.due(p.s).isEmpty())
                }
                end!! to p.told().size - before
            }
        }
        assertEquals("three days later, on a phone", Late.OUTDATED to 0, late(made / 1000 + 3 * 86_400))
        assertEquals("before", Late.SENT to 1, late(made / 1000 - 600))
        assertEquals("the clocks are a minute apart", Late.SENT to 1, late(made / 1000 + 60))
        assertEquals("not known", Late.SENT to 1, late(null))
        assertEquals("the TV did not know the date", Late.SENT to 1, late(made / 1000, at = 5_000))
        assertEquals("nor is the old place shown over the newer one", 7_000L, withOwed(film.copy(viewOffset = 7_000, lastViewedAt = made / 1000 + 600), r(1).copy(at = made)).viewOffset)
    }

    @Test fun anotherAccountServerOrUserGetsNothing() = runBlocking {
        Plex().use { p ->
            val jf = JellyfinClient.server(p.f.base, "srv", "J", "t", "u")
            run { r ->
                r.send(p.c, p.s, r.next(p.s, film, "stopped", 58_000, 120_000))
                r.send(JellyfinClient("d", "1", "TV"), jf, r.next(jf, episode, "stopped", 40_000, 100_000))
                until("written") { onDisk().size == 2 }
                assertTrue(r.due(p.s.copy(id = "other")).isEmpty() && r.due(jf.copy(userId = "v")).isEmpty())
                assertEquals("each its own", listOf("1", "jf:e1"), (r.due(p.s) + r.due(jf)).map { it.item.ratingKey })
            }
            assertFalse("no token on the disk", "ACCOUNT" in java.io.File(folder.root, "reports.json").readText())
            run(token = "ANOTHER", jfUser = "v") { r -> assertTrue(r.due(p.s).isEmpty() && r.due(jf).isEmpty() && r.due(jf.copy(userId = "v")).isEmpty()) }
            run { r ->
                r.forget(jellyfin = false)
                assertTrue(r.due(p.s).isEmpty())
                assertEquals("Jellyfin's stays", 1, r.due(jf).size)
                until("off the disk") { onDisk().map { it.item.ratingKey } == listOf("jf:e1") }
                r.forget(jellyfin = true)
                until("all of it") { onDisk().isEmpty() }
            }
        }
    }

    @Test fun aSignOutBeforeTheFileIsReadForgetsItToo() = runBlocking {
        Plex().use { p ->
            run { r -> r.send(p.c, p.s, r.next(p.s, film, "stopped", 58_000, 120_000)); until("written") { onDisk().size == 1 } }
            val scope = CoroutineScope(coroutineContext + Job())
            val r = scope.reports(file())
            r.forget(jellyfin = false); r.ready()
            assertTrue(r.due(p.s).isEmpty())
            until("off the disk") { onDisk().isEmpty() }
            scope.cancel()
        }
    }

    @Test fun theNewRunsReportsComeAfterTheOldOnes() = runBlocking {
        Plex().use { p ->
            run { r -> repeat(5) { r.next(p.s, film, "playing", 1, 2) }; r.send(p.c, p.s, r.next(p.s, film, "stopped", 58_000, 120_000)); until("written") { onDisk().size == 1 } }
            run { r ->
                val old = r.due(p.s).single()
                r.send(p.c, p.s, r.next(p.s, film, "stopped", 90_000, 120_000))
                assertEquals(90_000L, r.due(p.s).single().atMs)
                p.down = false
                assertEquals("the old one is not sent after it", Late.NOT_THIS, r.sendLate(p.c, p.s, old))
                assertTrue(r.send(p.c, p.s, r.next(p.s, film, "stopped", 95_000, 120_000)))
                assertTrue(r.due(p.s).isEmpty())
            }
        }
    }

    @Test fun aTitleThatIsGoneIsDroppedAndOneInTroubleKeepsNoOther() = runBlocking {
        Plex().use { p ->
            run { r ->
                r.send(p.c, p.s, r.next(p.s, film, "stopped", 58_000, 120_000))
                p.down = false; p.code = 500
                assertEquals(Late.REFUSED_NOW, r.sendLate(p.c, p.s, r.due(p.s).single()))
                p.code = 404
                assertEquals(Late.SENT, r.sendLate(p.c, p.s, r.due(p.s).single()))
                assertTrue(r.due(p.s).isEmpty())
                r.send(p.c, p.s.copy(baseUrl = "http://127.0.0.1:1"), r.next(p.s, film, "stopped", 58_000, 120_000))
                assertEquals(Late.AWAY, r.sendLate(p.c, p.s.copy(baseUrl = "http://127.0.0.1:1"), r.due(p.s).single()))
                r.drop(p.s, film) // marked by hand
                assertTrue(r.due(p.s).isEmpty())
            }
        }
    }

    @Test fun onlyTheMarkThatIsMissingIsSentToJellyfin() = runBlocking {
        var down = true
        FakeHttp { a -> if (down && "UserPlayedItems" in a.path) Reply(503) else if (a.method == "GET") Reply(404) else Reply(204) }.use { f ->
            val c = JellyfinClient("d", "1", "TV"); val s = JellyfinClient.server(f.base, "srv", "J", "t", "u")
            run { r -> r.send(c, s, r.next(s, episode, "stopped", 85_000, 100_000)); until("written") { onDisk().singleOrNull()?.placed == true } }
            down = false
            val before = f.asked.size
            run { r ->
                assertEquals(Late.SENT, r.sendLate(c, s, r.due(s).single()))
                assertEquals(listOf("UserPlayedItems"), f.asked.drop(before).filter { it.method == "POST" }.map { it.path.trim('/').substringBefore('/') })
            }
        }
    }

    @Test fun theListIsBoundedAndABrokenFileIsNone() = runBlocking {
        Plex().use { p ->
            run { r ->
                for (i in 1..60) r.send(p.c, p.s, r.next(p.s, film.copy(ratingKey = "$i"), "stopped", 5_000, 120_000))
                assertEquals((11..60).map { "$it" }, r.due(p.s).map { it.item.ratingKey })
                until("written") { onDisk().size == 50 && onDisk().last().item.ratingKey == "60" }
            }
        }
        val f = java.io.File(folder.root, "reports.json")
        for (broken in listOf("", "{", "[1,{\"seq\":2}]", "{\"a\":1}", "null")) { f.writeText(broken); assertTrue(broken, onDisk().isEmpty()) }
        run { r -> assertTrue(r.due(PlexServer("s", "S", "", "t")).isEmpty()) }
        // One entry of another version costs no other.
        file().save(listOf(r(1).copy(place = ReportPlace("s", "x"))))
        f.writeText(f.readText().replaceFirst("[", "[{\"seq\":\"x\"},"))
        assertEquals(1, onDisk().size)
    }

    @Test fun theDiskKeepsTheFileToNameButNotItsStreams() {
        val full = r(1).copy(item = film.copy(title = "F", media = listOf(PlexMedia(1, parts = listOf(PlexPart(id = 2, key = "/p", duration = 9)), container = "mkv"), PlexMedia(3))))
        val kept = forDisk(full).item
        assertEquals("F", kept.title)
        assertEquals("/p", kept.media.single().parts.single().key)
        assertNull(kept.media.single().container)
    }

    @Test fun upNextStandsAsTheServerWillSendIt() {
        fun ep(n: Int, show: String = "s1") = PlexItem(ratingKey = "$show-$n", type = "episode", grandparentRatingKey = show, duration = 100_000)
        fun left(item: PlexItem, at: Long) = PlaybackReport(1, item, "stopped", at, item.duration!!)
        val other = PlexItem(ratingKey = "9", type = "movie")
        val row = listOf(other, film, ep(2))
        assertEquals(listOf("1" to 58_000L, "9" to null, "s1-2" to null), upNextOwed(row, listOf(left(film, 58_000)), false).map { it.ratingKey to it.viewOffset })
        assertEquals("a film watched to its end leaves", listOf(other, ep(2)), upNextOwed(row, listOf(left(film, 119_000)), false))
        assertEquals("an episode's place in its show's", listOf("s1-3", "9", "1"), upNextOwed(row, listOf(left(ep(3), 50_000)), false).map { it.ratingKey })
        val done = upNextOwed(row, listOf(left(ep(2), 99_000)), false)
        assertEquals(listOf("9", "1", "s1-2"), done.map { it.ratingKey })
        assertTrue("which one is next only the server knows", done.last().watched)
        assertEquals(row, upNextOwed(row, listOf(left(film, 58_000).copy(state = "playing")), false))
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
