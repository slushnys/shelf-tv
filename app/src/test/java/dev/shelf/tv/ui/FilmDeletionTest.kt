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

    private lateinit var fake: FakeHttp
    private val prefs = Prefs(StorePrefs())
    private val back = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Boolean>>()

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
            path.startsWith("/actions/scrobble") -> { if (marksStick) seen = true; Reply() }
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
                if (deletes) { fileThere = false; row = """{"id":31,"tmdbId":949,"mediaType":"movie","status":7}""" }
                if (deleteAnswer == 0) error("the connection breaks") else Reply(deleteAnswer)
            }
            path == "/api/v1/auth/plex" -> Reply(body = """{"id":1,"displayName":"me"}""", headers = listOf("Set-Cookie" to "connect.sid=fresh; Path=/"))
            else -> Reply(404)
        }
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

    private inner class World(scope: CoroutineScope, graceMs: Long) {
        val server = PlexServer("srv", "Home", fake.base, "server-token", owned = true)
        val plex = PlexClient("test")
        val films = DeletedFilms(prefs)
        val hiding = HidingClient(plex) { s, i -> (films.of(s, i) != null).also { if (it) deletion.seen(s, i) } }
        val store = WatchlistStore(
            scope, prefs, plex, SeerrClient(), WatchlistCache(folder.root), server = { server }, client = { hiding },
            onScreen = { false }, say = {}, now = { System.nanoTime() / 1_000_000 }, deleted = films::has,
        )
        val deletion: FilmDeletion = FilmDeletion(
            scope, prefs, plex, SeerrClient(), store, films, client = { plex }, owed = { false },
            onBack = { _, i, told -> back += i.ratingKey to told }, stepMs = 10, graceMs = graceMs,
        )
        val film = PlexItem(ratingKey = "7", type = "movie", title = "Heat")
        suspend fun plan() = (deletion.ask(server, film) as DeleteAsked.Question).plan
        suspend fun no() = (deletion.ask(server, film) as DeleteAsked.No).why
        suspend fun grid() = hiding.allPage(server, dev.shelf.tv.plex.PlexSection("2", "movie"), "titleSort", 0, 70)
    }

    private fun test(graceMs: Long = 60_000, block: suspend World.() -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        try { World(scope, graceMs).block() } finally { scope.cancel() }
    }

    private fun deletesAsked() = fake.asked.filter { it.method == "DELETE" }
    private fun marks() = fake.asked.filter { it.path.startsWith("/actions/scrobble") }
    private fun failedWith(d: DeleteDone) = (d as DeleteDone.No).why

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
        for (code in listOf(404, 500, 0)) { deleteAnswer = code; assertTrue(failedWith(deletion.delete(plan())).endsWith("The film is still there.")) }
        assertTrue(films.films.isEmpty())
        deletes = true; deleteAnswer = 0
        assertTrue("no answer, and deleted all the same", deletion.delete(plan()) is DeleteDone.Done)
        assertEquals(1, films.films.size)
    }

    @Test fun whatNobodyKnowsIsSaidSo() = test {
        deletes = false; deleteAnswer = 500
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
