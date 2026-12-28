package dev.shelf.tv.ui

import dev.shelf.tv.BuildConfig
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.data.WatchlistCache
import dev.shelf.tv.jellyfin.JellyfinClient
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexCloud
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.seerr.SeerrClient
import dev.shelf.tv.seerr.SeerrSession
import dev.shelf.tv.server.HidingClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Deleting a film against a pretend library, plex.tv and Seerr: what is asked of whom, in which order, and what is said. */
class FilmDeletionTest {
    @get:Rule val folder = TemporaryFolder()

    // The library: one film, "7", tmdb 949.
    @Volatile private var viewCount = 0
    @Volatile private var viewOffset = 0
    @Volatile private var guid = "plex://movie/h"
    @Volatile private var ids = """[{"id":"tmdb://949"}]"""
    @Volatile private var listed = true
    @Volatile private var fileThere = true
    @Volatile private var trashed = false
    @Volatile private var libraryFails = false
    // The account.
    @Volatile private var seen = false
    @Volatile private var onlineFails = false
    @Volatile private var marksStick = true
    // Seerr.
    @Volatile private var row = """{"id":31,"tmdbId":949,"mediaType":"movie","status":5,"serviceId":0,"externalServiceId":12}"""
    @Volatile private var radarrs = """[{"id":0,"isDefault":true,"is4k":false}]"""
    /** Seerr's answer to the delete (0: the connection breaks), and whether it happens all the same. */
    @Volatile private var deleteAnswer = 204
    @Volatile private var deletes = true
    @Volatile private var deleteTakesMs = 0L
    /** Called when Seerr is asked to delete, and when plex.tv is asked for the mark. */
    @Volatile private var onDelete: () -> Unit = {}
    @Volatile private var onMark: () -> Unit = {}

    private lateinit var fake: FakeHttp
    private val prefs = Prefs(StorePrefs())
    private val back = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Boolean>>()
    private val settled = java.util.concurrent.CopyOnWriteArrayList<DeleteDone>()

    private fun answer(r: Asked): Reply {
        val path = r.path
        val film = """{"ratingKey":"7","type":"movie","title":"Heat","year":1995,"guid":"$guid","viewCount":$viewCount,"viewOffset":$viewOffset,""" +
            """"librarySectionID":2,${if (trashed) "\"deletedAt\":5," else ""}"Guid":$ids,"Media":[{"Part":[{"id":1,"key":"/library/parts/1/f.mkv","file":"/films/Heat (1995)/Heat.mkv"${if ("checkFiles=1" in path) ",\"exists\":$fileThere" else ""}}]}]}"""
        fun online(id: String, tmdb: Int) = """{"ratingKey":"$id","guid":"plex://movie/$id","type":"movie","title":"Heat","Guid":[{"id":"tmdb://$tmdb"}]}"""
        return when {
            path.startsWith("/library/metadata/h/userState") -> when {
                onlineFails -> Reply(503)
                else -> Reply(body = """{"MediaContainer":{"UserState":{${if (seen) "\"viewCount\":1,\"viewState\":\"complete\"" else ""}}}}""")
            }
            path.startsWith("/actions/scrobble") -> { onMark(); if (marksStick) seen = true; Reply() }
            path.startsWith("/library/metadata/7") -> when {
                libraryFails -> Reply(503)
                !listed -> Reply(404)
                else -> Reply(body = """{"MediaContainer":{"Metadata":[$film]}}""")
            }
            path.startsWith("/library/metadata/") -> path.substringAfter("metadata/").substringBefore('?').let { id -> Reply(body = """{"MediaContainer":{"Metadata":[${online(id, if (id == "h") 949 else 950)}]}}""") }
            path.startsWith("/library/search") -> Reply(body = """{"MediaContainer":{"SearchResults":[{"SearchResult":[{"score":1,"Metadata":${online("x", 950)}},{"score":0.9,"Metadata":${online("h", 949)}}]}]}}""")
            path.startsWith("/library/sections/2/all") -> Reply(body = """{"MediaContainer":{"totalSize":1,"Metadata":[$film]}}""")
            path.startsWith("/library/sections/2/refresh") -> Reply()
            path == "/api/v1/movie/949" -> Reply(body = """{"mediaInfo":$row}""")
            path == "/api/v1/service/radarr" -> Reply(body = radarrs)
            path.startsWith("/api/v1/media/") && r.method == "DELETE" -> {
                onDelete()
                Thread.sleep(deleteTakesMs)
                if (deletes) { fileThere = false; row = """{"id":31,"tmdbId":949,"mediaType":"movie","status":7}""" }
                if (deleteAnswer == 0) error("the connection breaks") else Reply(deleteAnswer)
            }
            path == "/api/v1/auth/plex" -> Reply(body = """{"id":1,"displayName":"me"}""", headers = listOf("Set-Cookie" to "connect.sid=fresh; Path=/"))
            else -> Reply(404)
        }
    }

    /** Shelf ended and started again: what is on the disk is all that is left. */
    private suspend fun restarted(graceMs: Long = 600, block: suspend World.() -> Unit) {
        val scope = CoroutineScope(kotlinx.coroutines.currentCoroutineContext() + Job())
        try { World(scope, graceMs, 50).block() } finally { scope.cancel() }
    }

    @Before fun start() {
        assumeTrue(BuildConfig.DEBUG)
        fake = FakeHttp(::answer)
        PlexCloud.debugUse(fake.base)
        prefs.plexToken = "ACCOUNT-TOKEN"
        prefs.seerrSession = SeerrSession(fake.base, "connect.sid=old", 1, "me")
    }

    @After fun stop() {
        PlexCloud.debugUse(null)
        if (::fake.isInitialized) fake.close()
    }

    private inner class World(scope: CoroutineScope, graceMs: Long, gapMs: Long) {
        val server = PlexServer("srv", "Home", fake.base, "server-token", owned = true)
        val plex = PlexClient("test")
        val films = DeletedFilms(prefs)
        val opens = OpenDeletes(prefs)
        val hiding = HidingClient(plex) { s, i -> (films.of(s, i) != null).also { if (it) deletion.seen(s, i) } }
        val store = WatchlistStore(
            scope, prefs, plex, SeerrClient(), WatchlistCache(folder.root), server = { server }, client = { hiding },
            onScreen = { false }, say = {}, now = { System.nanoTime() / 1_000_000 }, deleted = films::recordsOf, deleteOpen = opens::has,
        )
        val deletion: FilmDeletion = FilmDeletion(
            scope, prefs, plex, SeerrClient(), store, films, opens, client = { plex }, owed = { _, _ -> false },
            onBack = { _, i, told -> back += i.ratingKey to told }, onSettled = { _, d -> settled += d },
            stepMs = 10, graceMs = graceMs, retryMs = 20, gapMs = gapMs,
        )
        val film = PlexItem(ratingKey = "7", type = "movie", title = "Heat")
        suspend fun plan() = (deletion.ask(server, film) as DeleteAsked.Question).plan
        suspend fun no() = (deletion.ask(server, film) as DeleteAsked.No).why
        suspend fun grid() = hiding.allPage(server, dev.shelf.tv.plex.PlexSection("2", "movie"), "titleSort", 0, 70)
    }

    private fun test(graceMs: Long = 60_000, gapMs: Long = 50, block: suspend World.() -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        try { World(scope, graceMs, gapMs).block() } finally { scope.cancel() }
    }

    private fun deletesAsked() = fake.asked.filter { it.method == "DELETE" }
    private fun marks() = fake.asked.filter { it.path.startsWith("/actions/scrobble") }
    private fun failedWith(d: DeleteDone) = (d as DeleteDone.No).why

    private suspend fun until(what: String, ms: Long = 5_000, done: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!done()) { assertTrue(what, System.nanoTime() < end); delay(5) }
    }

    @Test fun itIsUnderWayFromTheYesToTheEnd() = test {
        val plan = plan()
        assertFalse("asked about, not answered", deletion.isDeleting(server, film))
        var then = false
        onDelete = { then = deletion.isDeleting(server, film) }
        assertTrue(deletion.delete(plan) is DeleteDone.Done)
        assertTrue("while Seerr is asked", then)
        assertFalse(deletion.isDeleting(server, film))
        assertEquals(1, deletesAsked().size)
    }

    @Test fun aRefusedOrOpenDeleteIsNotUnderWay() = test {
        deletes = false; deleteAnswer = 403
        assertTrue(deletion.delete(plan()) is DeleteDone.No)
        assertFalse(deletion.isDeleting(server, film))
        deleteAnswer = 500
        assertTrue(deletion.delete(plan()) is DeleteDone.Open)
        assertFalse("nobody knows", deletion.isDeleting(server, film))
    }

    @Test fun askingChangesNothing() = test {
        viewCount = 1
        val asked = deletion.ask(server, film) as DeleteAsked.Question
        assertTrue(asked.text, asked.text.startsWith("Delete Heat (1995)?"))
        assertTrue(fake.asked.all { it.method == "GET" } && marks().isEmpty())
        assertTrue(films.films.isEmpty())
    }

    @Test fun anUnwatchedFilmIsDeletedAndNeverMarked() = test {
        viewOffset = 60_000 // half-watched is not watched
        val done = deletion.delete(plan()) as DeleteDone.Done
        assertFalse(done.watched)
        assertEquals(listOf("/api/v1/media/31/file?is4k=false"), deletesAsked().map { it.path })
        assertTrue(marks().isEmpty())
        assertTrue(fake.asked.none { "userState" in it.path })
        assertFalse(store.watchedOnline(PlexItem(ratingKey = "pd:h", type = "movie")))
    }

    @Test fun aWatchedFilmIsRecordedFirst() = test {
        viewCount = 1
        val done = deletion.delete(plan()) as DeleteDone.Done
        assertTrue(done.watched)
        val order = fake.asked.map { it.path }.filter { "scrobble" in it || "userState" in it || "/file" in it }
        assertEquals(4, order.size)
        assertTrue(order.toString(), "userState" in order[0] && "scrobble" in order[1] && "userState" in order[2] && "/file" in order[3])
        assertEquals("the account's token, not the server's", "ACCOUNT-TOKEN", marks().single().headers["x-plex-token"])
        assertTrue(store.watchedOnline(PlexItem(ratingKey = "pd:h", type = "movie")))
        assertEquals(DownloadState.CanAsk, store.run { seed(PlexItem(ratingKey = "pd:h", type = "movie", title = "Heat", guids = listOf(dev.shelf.tv.plex.PlexGuid("tmdb://949")))); downloadState("pd:h") })
    }

    @Test fun oneTheAccountKnowsIsNotMarkedAgain() = test {
        viewCount = 1; viewOffset = 5; seen = true
        assertTrue((deletion.delete(plan()) as DeleteDone.Done).watched)
        assertTrue(marks().isEmpty())
    }

    @Test fun nothingIsDeletedWithoutTheRecord() = test {
        viewCount = 1
        val plan = plan()
        onlineFails = true
        assertTrue(failedWith(deletion.delete(plan)).contains("Nothing was deleted"))
        onlineFails = false; marksStick = false // taken, and not kept
        assertTrue(failedWith(deletion.delete(plan)).contains("Nothing was deleted"))
        assertTrue(deletesAsked().isEmpty())
        assertTrue(films.films.isEmpty())
    }

    @Test fun aJellyfinLibrarysFilmIsFoundOnlineByItsTmdbNumber() = test {
        viewCount = 1; guid = "local://7" // no Plex id, as Jellyfin's; the first hit is another film of the same name
        assertEquals("plex://movie/h", (deletion.delete(plan()) as DeleteDone.Done).guid)
        assertTrue(marks().single().path.contains("key=h&"))
    }

    @Test fun whatCannotBeDeletedIsSaidBeforeTheQuestion() = test {
        row = "null"; assertTrue(no().contains("Seerr does not know"))
        row = """{"id":31,"tmdbId":949,"mediaType":"movie","status":5}"""; assertTrue(no().contains("Radarr does not have"))
        row = """{"id":31,"tmdbId":950,"mediaType":"movie","serviceId":0,"externalServiceId":1}"""; assertTrue(no().contains("another title"))
        row = """{"id":31,"tmdbId":949,"mediaType":"movie","serviceId":0,"externalServiceId":1}"""
        radarrs = """[{"id":0,"isDefault":false}]"""; assertEquals(NO_RADARR, no())
        ids = "[]"; assertTrue(no().contains("no TMDB number"))
        fileThere = false; assertTrue(no().contains("cannot read the file"))
        libraryFails = true; assertTrue(no().contains("Plex did not answer"))
        libraryFails = false; listed = false; assertTrue(no().contains("no longer in your library"))
        assertTrue(deletesAsked().isEmpty())
    }

    @Test fun whatChangedSinceTheQuestionIsNotDeleted() = test {
        val plan = plan()
        row = row.replace("\"id\":31", "\"id\":32")
        assertTrue(failedWith(deletion.delete(plan)).contains("changed"))
        assertTrue(deletesAsked().isEmpty())
    }

    @Test fun aRefusalIsSaidAndNothingIsHidden() = test {
        deletes = false; deleteAnswer = 409
        assertEquals(NO_RADARR, failedWith(deletion.delete(plan())))
        deleteAnswer = 403
        assertTrue(failedWith(deletion.delete(plan())).contains("right to manage requests"))
        assertTrue(films.films.isEmpty())
        assertEquals(1, grid().items.size)
    }

    @Test fun afterAnErrorItFindsOutWhatIsTrue() = test {
        deletes = false
        deleteAnswer = 404
        assertTrue(failedWith(deletion.delete(plan())).endsWith("The film is still there."))
        assertTrue(films.films.isEmpty())
        deletes = true; deleteAnswer = 0
        assertTrue("no answer, and deleted all the same", deletion.delete(plan()) is DeleteDone.Done)
        assertEquals(1, films.films.size)
    }

    @Test fun whatNobodyKnowsIsSaidSo() = test {
        deletes = false; deleteAnswer = 404
        val plan = plan()
        val done = kotlinx.coroutines.coroutineScope {
            val d = async(kotlinx.coroutines.Dispatchers.Default) { deletion.delete(plan) }
            while (deletesAsked().isEmpty()) delay(1)
            libraryFails = true
            d.await()
        }
        assertTrue(failedWith(done), failedWith(done).endsWith("is not known. Look in Radarr."))
        assertTrue(films.films.isEmpty())
    }

    // ---------------- 1: another Seerr meanwhile ----------------

    /** A second Seerr whose row 31 is something else. */
    private fun otherSeerr(asked: (Asked) -> Unit = {}) = FakeHttp { r ->
        asked(r)
        when {
            r.path == "/api/v1/movie/949" -> Reply(body = """{"mediaInfo":$row}""")
            r.path == "/api/v1/service/radarr" -> Reply(body = radarrs)
            r.path == "/api/v1/auth/plex" -> Reply(body = """{"id":1,"displayName":"me"}""", headers = listOf("Set-Cookie" to "connect.sid=b; Path=/"))
            r.path.startsWith("/api/v1/media/") -> Reply(204)
            else -> Reply(404)
        }
    }

    @Test fun aRowNumberIsNeverSentToAnotherSeerr() = test {
        viewCount = 1
        otherSeerr().use { b ->
            val plan = plan()
            onMark = { runBlocking { store.connect(b.base) } } // while plex.tv is asked for the mark
            assertEquals(OTHER_SEERR, failedWith(deletion.delete(plan)))
            assertTrue(b.asked.any { it.path == "/api/v1/auth/plex" })
            assertTrue((b.asked + fake.asked).none { it.method == "DELETE" })
            onMark = {}
            assertEquals("connected before the answer to the question", OTHER_SEERR, failedWith(deletion.delete(plan)))
            assertTrue((b.asked + fake.asked).none { it.method == "DELETE" })
            assertTrue(films.films.isEmpty())
        }
    }

    @Test fun aSignInMadeAnewIsLookedAtToo() = test {
        otherSeerr().use { b ->
            deleteAnswer = 403; deletes = false // the session ran out; another Seerr is connected before the answer comes
            onDelete = { runBlocking { store.connect(b.base) } }
            val said = failedWith(deletion.delete(plan()))
            assertTrue(said, said.contains("Nothing was deleted"))
            assertEquals(1, deletesAsked().size)
            assertTrue(b.asked.none { it.method == "DELETE" })
        }
        // The same Seerr, and another account there.
        onDelete = {}; prefs.seerrSession = null
        fake.asked.clear()
        store.connect(fake.base)
        val plan = plan()
        assertEquals(1, plan.at.userId)
        val elsewhere = DeletePlan(plan.server, plan.film, plan.tmdb, plan.mediaId, plan.files, plan.at.copy(userId = 2), false)
        assertEquals(OTHER_SEERR, failedWith(deletion.delete(elsewhere)))
        assertTrue(deletesAsked().isEmpty())
    }

    // ---------------- 2, 3: no clear answer ----------------

    @Test fun aRowThatWasDeletedBeforeProvesNothing() = test(graceMs = 300) {
        row = row.replace("\"status\":5", "\"status\":7") // asked for again after an older delete: Radarr has it, the row still says so
        deletes = false; deleteAnswer = 500
        assertTrue(deletion.delete(plan()) is DeleteDone.Open)
        assertTrue(films.films.isEmpty())
        until("looked again") { settled.isNotEmpty() }
        assertEquals(notDeletedLine(plan().film), failedWith(settled.single()))
        assertEquals(1, grid().items.size)
    }

    @Test fun aSlowRadarrIsWaitedFor() = test(graceMs = 600) {
        viewCount = 1
        deletes = false; deleteAnswer = 500 // Seerr gave up on Radarr, which goes on
        val plan = plan()
        val done = deletion.delete(plan) as DeleteDone.Open
        assertEquals("Seerr at 127.0.0.1 had trouble with Radarr. Whether Heat (1995) was deleted is not known yet. Shelf looks again in 3 minutes.", done.why)
        assertEquals("still on screen", 1, grid().items.size)
        assertEquals(openLine(plan.film), deletion.busyLine(server, plan.film))
        assertEquals(openLine(film), no())
        assertTrue("not a second time", deletion.delete(plan) is DeleteDone.No)
        assertEquals(1, deletesAsked().size)
        assertTrue(fake.asked.any { "/refresh?path=" in it.path })
        delay(200)
        assertTrue(settled.isEmpty())
        fileThere = false
        until("settled") { settled.isNotEmpty() }
        assertTrue((settled.single() as DeleteDone.Done).watched)
        assertEquals(0, grid().items.size)
        assertTrue(store.watchedOnline(PlexItem(ratingKey = "pd:h", type = "movie")))
        assertNull(deletion.busyLine(server, film))
    }

    @Test fun anAnswerThatNeverCameIsToldOnceTheLibraryAnswers() = test(graceMs = 100) {
        deletes = false; deleteAnswer = 0
        assertTrue((deletion.delete(plan()) as DeleteDone.Open).why.startsWith("Seerr at 127.0.0.1 did not answer. Whether Heat (1995) was deleted is not known yet."))
        libraryFails = true
        delay(300)
        assertTrue("nothing is claimed while nobody answers", settled.isEmpty())
        libraryFails = false
        until("told") { settled.isNotEmpty() }
        assertEquals("Heat (1995) was not deleted: its file is still in your library.", failedWith(settled.single()))
        assertTrue(films.films.isEmpty())
        deletes = true; deleteAnswer = 204
        assertTrue("and can be asked for again", deletion.delete(plan()) is DeleteDone.Done)
    }

    @Test fun aSlowDeleteThatIsConfirmedIsOne() = test {
        deleteTakesMs = 400
        assertTrue(deletion.delete(plan()) is DeleteDone.Done)
    }

    // ---------------- a restart before it is known ----------------

    private val online = PlexItem(ratingKey = "pd:h", type = "movie", title = "Heat", guids = listOf(dev.shelf.tv.plex.PlexGuid("tmdb://949")))

    @Test fun theDeleteIsOnTheDiskBeforeSeerrIsAskedAndLeavesItWhenItIsKnown() = test {
        var then: String? = null
        onDelete = { then = prefs.openDeletes }
        deletion.delete(plan())
        assertTrue(then.toString(), then!!.contains("Heat") && !then!!.contains("TOKEN"))
        assertNull(prefs.openDeletes)
        for ((code, happens) in listOf(403 to false, 404 to false, 409 to false)) {
            fileThere = true; row = row.replace("\"status\":7", "\"status\":5,\"serviceId\":0,\"externalServiceId\":12"); films.forget(jellyfin = false)
            deletes = happens; deleteAnswer = code
            assertTrue(deletion.delete(plan()) is DeleteDone.No)
            assertNull("$code", prefs.openDeletes)
        }
    }

    @Test fun anOpenDeleteIsGoneOnWithAfterARestart() = runBlocking {
        viewCount = 1
        deletes = false; deleteAnswer = 500
        test(graceMs = 600) { assertTrue(deletion.delete(plan()) is DeleteDone.Open) }
        assertTrue(settled.isEmpty())
        restarted {
            // Before the server is even there.
            assertEquals(openLine(PlexItem(ratingKey = "7", type = "movie", title = "Heat", year = 1995)), deletion.busyLine(server, film.copy(year = 1995)))
            store.seed(online)
            assertEquals("neither downloaded nor to be had", DownloadState.DeleteOpen, store.downloadState("pd:h"))
            assertNull(downloadLabel(store.downloadState("pd:h"), show = false))
            deletion.lookAt(server); deletion.lookAt(server)
            assertTrue(no(), no().contains("is not known yet"))
            fileThere = false
            assertTrue(no(), no().contains("is not known yet"))
            until("told") { settled.isNotEmpty() }
            assertTrue((settled.single() as DeleteDone.Done).watched)
            assertEquals(listOf(12), films.films.map { it.radarr })
            assertEquals(0, grid().items.size)
            assertTrue(store.watchedOnline(online))
            assertTrue(fake.asked.any { "/refresh?path=" in it.path })
            assertEquals(DownloadState.CanAsk, store.downloadState("pd:h"))
            assertNull(prefs.openDeletes)
        }
        restarted { deletion.lookAt(server); delay(100) }
        assertEquals("told once", 1, settled.size)
        assertEquals("and never asked for again", 1, deletesAsked().size)
    }

    @Test fun shelfEndedInTheMiddleOfADelete() = runBlocking {
        deletes = false; deleteTakesMs = 300; deleteAnswer = 500
        val scope = CoroutineScope(coroutineContext + Job())
        with(World(scope, 600, 50)) {
            val plan = plan()
            scope.launch { deletion.delete(plan) }
            until("asked") { deletesAsked().isNotEmpty() }
        }
        scope.cancel()
        restarted {
            assertTrue(no().contains("is not known yet"))
            deletion.lookAt(server)
            until("told") { settled.isNotEmpty() }
            assertEquals("Heat (1995) was not deleted: its file is still in your library.", failedWith(settled.single()))
            assertNull(prefs.openDeletes)
            assertTrue("a new question, and a new yes", deletion.ask(server, film) is DeleteAsked.Question)
        }
        assertEquals(1, deletesAsked().size)
    }

    @Test fun anOpenDeleteWaitsForItsServerAndForAnAnswer() = runBlocking {
        deletes = false; deleteAnswer = 500
        test(graceMs = 100) { deletion.delete(plan()) }
        libraryFails = true; row = "null"
        restarted(graceMs = 100) {
            deletion.lookAt(PlexServer("two", "Other", fake.base, "t", owned = true))
            delay(150)
            assertTrue(deletion.busyLine(server, film)!!.endsWith("Shelf asks again until it knows."))
            deletion.lookAt(server)
            delay(300)
            assertTrue("nothing is claimed", settled.isEmpty() && prefs.openDeletes != null)
            libraryFails = false; fileThere = false
            until("told") { settled.isNotEmpty() }
            assertTrue(settled.single() is DeleteDone.Done)
        }
    }

    @Test fun aSignOutForgetsAnOpenDelete() = runBlocking {
        deletes = false; deleteAnswer = 500
        test(graceMs = 300) {
            deletion.delete(plan())
            deletion.forget(jellyfin = true)
            assertTrue(prefs.openDeletes != null)
            deletion.forget(jellyfin = false)
            assertNull(prefs.openDeletes)
            assertNull(deletion.busyLine(server, film))
            fileThere = false
            delay(500)
            assertTrue(settled.isEmpty() && films.films.isEmpty())
        }
        // Signed out while Seerr is asked: what comes of it is nobody's.
        fileThere = true
        test(graceMs = 300) {
            onDelete = { runBlocking { deletion.forget(jellyfin = false) } }
            assertTrue(failedWith(deletion.delete(plan())).endsWith("is not known. Look in Radarr."))
            delay(400)
            assertTrue(settled.isEmpty() && prefs.openDeletes == null)
        }
    }

    @Test fun anotherAccountGetsNoMarkOfAnOpenDelete() = runBlocking {
        viewCount = 1; deletes = false; deleteAnswer = 500
        test(graceMs = 200) { deletion.delete(plan()) }
        prefs.plexToken = "SOMEBODY-ELSE"; fileThere = false
        restarted(graceMs = 200) {
            deletion.lookAt(server)
            until("told") { settled.isNotEmpty() }
            assertFalse(store.watchedOnline(online))
        }
    }

    @Test fun openDeletesOfAnotherVersionAreNone() {
        for (broken in listOf("", "{", "[{\"server\":\"srv\"}]", "null")) { prefs.openDeletes = broken; assertTrue(OpenDeletes(prefs).all.isEmpty()) }
        assertEquals(700, graceLeft(at = 1_000, now = 1_300, graceMs = 1_000))
        assertEquals(0, graceLeft(at = 1_000, now = 900_000, graceMs = 1_000))
        assertEquals("a clock set back says nothing", 1_000, graceLeft(at = 900_000, now = 1_300, graceMs = 1_000))
    }

    // ---------------- 4, 5: a film that exists never stays hidden ----------------

    @Test fun aLibraryThatDoesNotAnswerIsAskedUntilItDoes() = test(graceMs = 50) {
        deletion.delete(plan())
        fileThere = true; libraryFails = true
        delay(300)
        assertTrue(back.isEmpty())
        libraryFails = false // no list is read meanwhile
        until("shown again") { back.isNotEmpty() }
        assertTrue(films.films.isEmpty())
    }

    @Test fun everyRecordIsLookedForAtTheStart() = test(graceMs = 50) {
        films.add(DeletedFilm(server.id, "7", 949, guid, System.currentTimeMillis()))
        films.add(DeletedFilm("other", "8", 950, null, 0))
        deletion.lookAt(server) // nothing lists the film
        until("shown again") { back.isNotEmpty() }
        assertEquals(listOf("other"), films.films.map { it.server })
        // One the library does not list any more is not asked for at every start.
        films.add(DeletedFilm(server.id, "7", 949, guid, 0)); listed = false
        delay(60)
        deletion.lookAt(server)
        until("noticed") { films.films.any { it.noticed } }
        delay(60)
        val asked = fake.asked.size
        deletion.lookAt(server); delay(100)
        assertEquals(asked, fake.asked.size)
    }

    @Test fun aServerThatIsBackIsAskedAtOnce() = test(graceMs = 0) {
        films.add(DeletedFilm(server.id, "7", 949, guid, 0))
        libraryFails = true
        deletion.lookAt(server)
        delay(700) // the wait has grown to over half a second
        libraryFails = false
        deletion.lookAt(server)
        until("at once", 200) { back.isNotEmpty() }
    }

    @Test fun whatIsSeenTooEarlyIsPostponed() = test(graceMs = 0, gapMs = 400) {
        films.add(DeletedFilm(server.id, "7", 949, guid, 0))
        fileThere = false
        grid(); until("looked for") { fake.asked.any { "checkFiles=1" in it.path } }
        delay(50)
        fileThere = true
        grid() // within the minute, and never again
        delay(100)
        assertTrue(back.isEmpty())
        until("later") { back.isNotEmpty() }
    }

    @Test fun anotherCopyDoesNotBringTheDeletedOneBack() = test(graceMs = 0) {
        // "6" was deleted and is listed still; "7", the same film in another section, is there.
        films.add(DeletedFilm(server.id, "6", 949, guid, 0))
        val dead = PlexItem(ratingKey = "6", type = "movie", guid = guid)
        assertEquals("taken for the same at first", 0, grid().items.size)
        until("the copy") { back.isNotEmpty() }
        assertEquals(listOf("7" to false), back.toList())
        assertEquals(1, grid().items.size)
        assertTrue("the deleted one stays away", films.of(server, dead) != null)
        assertTrue("also after a restart", DeletedFilms(prefs).let { it.of(server, dead) != null && it.of(server, PlexItem(ratingKey = "7", type = "movie", guid = guid)) == null })
        assertFalse("the library has the film", films.has(949))
    }

    // ---------------- 6, 7: what is on screen is what goes ----------------

    @Test fun theCopySeerrMeansHasToBeThisOne() = test {
        val plain = row
        row = plain.dropLast(1) + ""","ratingKey":"7","jellyfinMediaId":null}"""
        assertTrue(deletion.ask(server, film) is DeleteAsked.Question)
        val plan = plan()
        row = plain.dropLast(1) + ""","ratingKey":"4711"}"""
        assertEquals(otherCopyLine(plan.film), no())
        assertEquals(otherCopyLine(plan.film), failedWith(deletion.delete(plan)))
        assertTrue(deletesAsked().isEmpty())
    }

    @Test fun aMarkThatChangedSinceTheQuestionStopsTheDelete() = test {
        for ((before, after) in listOf((1 to 0) to (0 to 0), (0 to 0) to (1 to 0), (0 to 5) to (0 to 0), (0 to 0) to (0 to 5))) {
            viewCount = before.first; viewOffset = before.second
            val plan = plan()
            viewCount = after.first; viewOffset = after.second
            assertEquals(marksChangedLine(plan.film, "Plex"), failedWith(deletion.delete(plan)))
        }
        assertTrue(deletesAsked().isEmpty() && marks().isEmpty())
    }

    @Test fun onlyAnAdministratorsJellyfinIsTheirOwn() = runBlocking {
        var policy = ""","Policy":{"IsAdministrator":true}"""
        FakeHttp { r -> if (r.path == "/Users/u") Reply(body = """{"Id":"u","Name":"me"$policy}""") else Reply(404) }.use { f ->
            val c = JellyfinClient("d", "1", "TV")
            val s = JellyfinClient.server(f.base, "1", "Jf", "t", "u")
            assertFalse("not known yet", s.owned)
            assertTrue(c.validate(s).isAdmin)
            policy = ""","Policy":{"IsAdministrator":false}"""; assertFalse(c.validate(s).isAdmin)
            policy = ""; assertFalse(c.validate(s).isAdmin)
        }
    }

    @Test fun aDeletedFilmStaysAwayOverARestart() = test {
        deletion.delete(plan())
        fileThere = true // Radarr takes its time, and the library lists it still
        assertEquals(0, grid().items.size)
        assertEquals("the pages go on from what was sent", 1, grid().rows)
        assertNull(hiding.metadata(server, "7"))
        val again = DeletedFilms(prefs)
        assertTrue(again.of(server, PlexItem(ratingKey = "7", type = "movie")) != null)
        assertTrue(again.has(949))
        assertTrue(back.isEmpty())
        again.forget(jellyfin = true); assertTrue(again.has(949))
        again.forget(jellyfin = false); assertFalse(DeletedFilms(prefs).has(949))
    }

    @Test fun aFilmThatIsStillThereMinutesLaterShowsAgain() = test(graceMs = 300) {
        deletion.delete(plan())
        fileThere = true
        delay(1000)
        assertEquals(listOf("7" to true), back.toList())
        assertEquals(1, grid().items.size)
        assertTrue("the library was told to look, twice", fake.asked.count { it.path == "/library/sections/2/refresh?path=" + dev.shelf.tv.plex.uriEncode("/films/Heat (1995)") } == 2)
    }

    /** Shelf restarted after the delete, and the library is read once only: it has not changed. */
    @Test fun aFilmThatIsStillThereShowsAgainAfterARestartToo() = test(graceMs = 300) {
        films.add(DeletedFilm(server.id, "7", 949, guid, System.currentTimeMillis()))
        assertEquals(0, grid().items.size)
        assertTrue(back.isEmpty())
        delay(1000)
        assertEquals(listOf("7" to false), back.toList())
        assertEquals("asked once", 1, fake.asked.count { "checkFiles=1" in it.path })
    }

    @Test fun oneInTheTrashStaysAwayUntilItsFileIsBack() = test(graceMs = 100) {
        deletion.delete(plan())
        trashed = true
        delay(500)
        assertEquals(0, grid().items.size)
        assertTrue(back.isEmpty())
        trashed = false; fileThere = true // downloaded again
        assertEquals(0, grid().items.size) // looked for now
        delay(500)
        assertEquals(listOf("7" to false), back.toList())
        assertEquals(1, grid().items.size)
    }

    @Test fun jellyfinIsAskedForTheFileItself() = runBlocking {
        var code = 200
        FakeHttp { r ->
            when {
                r.path.startsWith("/Items/a?") -> Reply(body = """{"Id":"a","Type":"Movie","MediaSources":[{"Id":"s","Path":"/films/Heat/Heat.mkv"}]}""")
                r.method == "HEAD" -> Reply(code)
                r.path == "/Library/Media/Updated" -> Reply(204)
                else -> Reply(404)
            }
        }.use { f ->
            val c = JellyfinClient("d", "1", "TV")
            val s = JellyfinClient.server(f.base, "1", "Jf", "t", "u")
            val files = c.filmFiles(s, "jf:a")
            assertTrue(files.listed && files.there)
            code = 404
            assertFalse(c.filmFiles(s, "jf:a").there)
            code = 500
            assertTrue("in trouble is not gone", runCatching { c.filmFiles(s, "jf:a") }.isFailure)
            assertFalse(c.filmFiles(s, "jf:b").listed)
            c.lookAgain(s, files)
            assertEquals("""{"Updates":[{"Path":"/films/Heat/Heat.mkv","UpdateType":"Deleted"}]}""", f.asked.last().body)
        }
    }
}
