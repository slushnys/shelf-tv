package dev.shelf.tv.ui

import android.content.SharedPreferences
import dev.shelf.tv.BuildConfig
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.data.WatchlistCache
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexCloud
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.seerr.SeerrClient
import dev.shelf.tv.seerr.SeerrSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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

/** SharedPreferences in memory: enough of it for Prefs. */
internal class StorePrefs : SharedPreferences {
    val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
    override fun getAll(): MutableMap<String, *> = map
    override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val puts = HashMap<String, Any?>(); val removes = HashSet<String>()
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { puts[key] = values }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value }
        override fun putLong(key: String, value: Long) = apply { puts[key] = value }
        override fun putFloat(key: String, value: Float) = apply { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun clear() = apply { removes += map.keys }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { removes.forEach { k -> map.remove(k) }; puts.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v } }
    }
}

private const val TOKEN = "ACCOUNT-TOKEN"

/** The store against a pretend plex.tv, media server and Seerr: the promises on the whole of it, not only its rules. */
class WatchlistStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Volatile private var onList = listOf("a", "b")
    @Volatile private var listFails = 0
    @Volatile private var writeFails = false
    @Volatile private var libraryFails = false
    @Volatile private var inLibrary = setOf<String>()
    @Volatile private var requestReply = Reply(201, """{"id":1,"status":2}""")
    @Volatile private var autoMovies = false
    @Volatile private var movieReply = Reply(body = "{}")
    @Volatile private var services = Reply(body = "[]")
    @Volatile private var spaceReply: () -> Reply = { Reply(404) }
    /** What Shelf deleted (film "a" is tmdb 97), and Seerr's answer to setting its row to "unknown". */
    @Volatile private var gone = listOf<DeletedFilm>()
    @Volatile private var unknownReply = Reply(body = """{"id":3,"tmdbId":97,"mediaType":"movie","status":1}""")
    /** What the account has watched, and how plex.tv takes the question: with the list, for one title only, or not at all. */
    @Volatile private var seen = setOf<String>()
    @Volatile private var statesInLists = false
    @Volatile private var statesRefused = false
    /** What a list asked for the marks is answered with instead of the list. */
    @Volatile private var statesBreak: Reply? = null
    /** The `UserState` a list sends along, as it is. */
    @Volatile private var stateInList: String? = null
    @Volatile private var statesFail = false

    private lateinit var fake: FakeHttp
    private val prefs = Prefs(StorePrefs())
    private val said = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun title(id: String) =
        """{"ratingKey":"$id","guid":"plex://movie/$id","type":"movie","title":"Film $id","year":2024,${stateInList?.let { "\"UserState\":$it," } ?: if (statesInLists) "\"UserState\":{\"viewCount\":${if (id in seen) 1 else 0}}," else ""}"Guid":[{"id":"tmdb://${id.first().code}"}]}"""

    private fun answer(r: Asked): Reply {
        val path = r.path
        return when {
            statesRefused && "includeUserState" in path -> Reply(400)
            statesBreak != null && "includeUserState" in path -> statesBreak!!
            path.endsWith("/userState") -> if (statesFail) Reply(503) else {
                val id = path.substringAfter("metadata/").substringBefore('/')
                Reply(body = """{"MediaContainer":{"UserState":{${if (id in seen) "\"viewCount\":1" else ""}}}}""")
            }
            path.startsWith("/library/sections/watchlist/all") ->
                if (listFails != 0) Reply(listFails)
                else Reply(body = """{"MediaContainer":{"totalSize":${onList.size},"Metadata":[${onList.joinToString(",") { title(it) }}]}}""")
            path.startsWith("/actions/") -> if (writeFails) Reply(500) else {
                val id = path.substringAfter("ratingKey=")
                onList = if ("addToWatchlist" in path) listOf(id) + (onList - id) else onList - id
                Reply()
            }
            path.startsWith("/library/metadata/") -> Reply(body = """{"MediaContainer":{"Metadata":[${title(path.substringAfter("metadata/").substringBefore('?'))}]}}""")
            path.startsWith("/library/all") -> if (libraryFails) Reply(500) else Reply(
                body = """{"MediaContainer":{"Metadata":[${inLibrary.joinToString(",") { """{"ratingKey":"9$it","guid":"plex://movie/$it","type":"movie","title":"Film $it"}""" }}]}}""",
            )
            path == "/api/v1/status" -> Reply(body = """{"version":"3.5.2"}""")
            path == "/api/v1/settings/public" -> Reply(body = """{"mediaServerType":1}""")
            path == "/api/v1/auth/plex" -> Reply(body = """{"id":1,"displayName":"me"}""", headers = listOf("Set-Cookie" to "connect.sid=fresh; Path=/"))
            path == "/api/v1/request" -> requestReply
            path == "/api/v1/media/3/unknown" -> unknownReply
            path.startsWith("/api/v1/media") -> Reply(body = """{"results":[]}""")
            path.startsWith("/api/v1/movie/") -> movieReply
            path.startsWith("/api/v1/user/") -> Reply(body = """{"watchlistSyncMovies":$autoMovies,"watchlistSyncTv":false}""")
            path == "/api/v1/service/radarr/0" -> spaceReply()
            path.startsWith("/api/v1/service/") -> services
            else -> Reply(404)
        }
    }

    @Before fun start() {
        assumeTrue(BuildConfig.DEBUG) // the pretend plex.tv needs the debug hook
        fake = FakeHttp(::answer)
        PlexCloud.debugUse(fake.base)
        prefs.plexToken = TOKEN
    }

    @After fun stop() {
        PlexCloud.debugUse(null)
        if (::fake.isInitialized) fake.close()
    }

    private class World(val store: WatchlistStore, val scope: CoroutineScope)

    private fun kotlinx.coroutines.CoroutineScope.world(countdownMs: Long = 100, server: Boolean = true): World {
        val scope = CoroutineScope(coroutineContext + Job())
        val plex = PlexClient("test")
        val store = WatchlistStore(
            scope, prefs, plex, SeerrClient(), WatchlistCache(folder.root),
            server = { if (server) PlexServer("srv", "Home", fake.base, "server-token") else null },
            client = { plex },
            onScreen = { false },
            say = { said += it },
            now = { System.nanoTime() / 1_000_000 },
            countdownMs = countdownMs, spaceAgainMs = 50,
            deleted = { tmdb -> gone.filter { it.tmdb == tmdb } },
        )
        return World(store, scope)
    }

    private suspend fun until(what: String, condition: () -> Boolean) {
        repeat(600) {
            if (condition()) return
            delay(10)
        }
        throw AssertionError("never: $what")
    }

    private fun requests() = fake.asked.filter { it.path == "/api/v1/request" }
    private fun keys(store: WatchlistStore) = store.items.map { it.ratingKey }

    private fun test(countdownMs: Long = 100, seerr: Boolean = true, block: suspend CoroutineScope.(World) -> Unit) = runBlocking {
        if (seerr) prefs.seerrSession = SeerrSession(fake.base, "connect.sid=old", 1, "me")
        val w = world(countdownMs)
        try {
            block(w)
        } finally {
            w.scope.cancel()
        }
    }

    private suspend fun loaded(store: WatchlistStore) {
        store.refresh(force = true)
        until("list and library answer") {
            keys(store) == onList.map { "pd:$it" } && onList.all { store.downloadState("pd:$it") != DownloadState.Checking || store.session != null }
        }
        until("library asked") { fake.asked.any { it.path.startsWith("/library/all") } }
        delay(100)
        // What a title's page does before Download can be pressed.
        onList.forEach { store.readStatus("pd:$it") }
    }

    @Test fun aFailedReadNeverEmptiesTheList() = test { w ->
        loaded(w.store)
        listFails = 500
        w.store.refresh(force = true)
        until("failed") { w.store.unreachable }
        assertEquals(listOf("pd:a", "pd:b"), keys(w.store))
        listFails = 401
        w.store.refresh(force = true)
        until("refused") { w.store.signInAgain }
        assertEquals(listOf("pd:a", "pd:b"), keys(w.store))
        assertEquals(TOKEN, prefs.plexToken)
    }

    @Test fun theNextReadIsCountedFromTheLastOne() = test { w ->
        w.store.refresh(force = true)
        until("read") { w.store.loaded }
        val soon = w.store.pollDelay()
        assertTrue("a minute after the last read, was $soon", soon in 50_000..60_000)
        delay(300)
        assertTrue("the wait goes on while other screens are open", w.store.pollDelay() <= soon - 250)
    }

    @Test fun aRefusedChangeIsTakenBackAndSaid() = test { w ->
        loaded(w.store)
        writeFails = true
        w.store.setListed(w.store.title("pd:a")!!, false)
        assertEquals(listOf("pd:b"), keys(w.store)) // shown at once
        until("taken back") { keys(w.store) == listOf("pd:a", "pd:b") }
        assertTrue(said.single(), said.single().startsWith("Plex did not remove Film a"))
    }

    @Test fun removingAndAddingAreWrittenToPlex() = test { w ->
        loaded(w.store)
        val a = w.store.title("pd:a")!!
        w.store.setListed(a, false)
        until("written") { onList == listOf("b") }
        assertEquals(listOf("pd:b"), keys(w.store))
        w.store.setListed(a, true)
        until("written back") { onList == listOf("a", "b") }
        assertEquals(listOf("pd:a", "pd:b"), keys(w.store))
        assertTrue(said.isEmpty())
        assertTrue("adding never downloads", requests().isEmpty())
    }

    @Test fun downloadSendsOneRequestEvenAfterTheUserLeft() = test { w ->
        loaded(w.store)
        w.store.press("pd:a")
        assertEquals(DownloadState.Counting(1), w.store.downloadState("pd:a"))
        w.store.press("pd:a") // the same press twice
        until("sent") { w.store.downloadState("pd:a") == DownloadState.Requested }
        w.store.press("pd:a")
        delay(300)
        assertEquals(1, requests().size)
        assertTrue(requests().single().body.contains(""""mediaType":"movie""""))
        assertEquals("said where no page shows the countdown", "Film a downloads in 1 second. Hold OK on it to undo.", said.first())
        assertFalse("too late to undo", w.store.undo("pd:a"))
    }

    @Test fun withoutADefaultServerTheRequestNamesTheOnlyOne() = test { w ->
        services = Reply(body = """[{"id":0,"is4k":false,"isDefault":false},{"id":1,"is4k":true,"isDefault":true}]""")
        loaded(w.store)
        w.store.press("pd:a")
        until("sent") { w.store.downloadState("pd:a") == DownloadState.Requested }
        assertTrue(requests().single().body, requests().single().body.contains(""""serverId":0"""))
    }

    @Test fun aRequestSeerrWouldSendNowhereIsNotMade() = test { w ->
        services = Reply(body = """[{"id":0},{"id":1}]""")
        loaded(w.store)
        w.store.press("pd:a")
        until("said") { w.store.downloadState("pd:a") is DownloadState.Failed }
        assertEquals(DownloadState.Failed(undecidedLine(show = false)), w.store.downloadState("pd:a"))
        services = Reply(500) // not known where it would go: not asked either
        delay(800)
        w.store.press("pd:a")
        until("said again") { (w.store.downloadState("pd:a") as? DownloadState.Failed)?.message?.contains("has a problem") == true }
        assertTrue(requests().isEmpty())
    }

    private fun statesAsked() = fake.asked.count { it.path.endsWith("/userState") }

    @Test fun watchedComesWithTheListAndNeedsNoFurtherQuestion() = test { w ->
        statesInLists = true; seen = setOf("a")
        w.store.refresh(force = true)
        until("known") { w.store.items.any(w.store::watchedOnline) }
        delay(300)
        assertEquals(listOf("pd:a"), w.store.items.filter(w.store::watchedOnline).map { it.ratingKey })
        assertEquals(0, statesAsked())
    }

    @Test fun watchedIsAskedForOnceWhereTheListDoesNotSay() = test { w ->
        statesRefused = true; seen = setOf("a"); inLibrary = setOf("b")
        w.store.refresh(force = true)
        until("known") { w.store.items.any(w.store::watchedOnline) }
        repeat(3) { w.store.refresh(force = true); w.store.match(); delay(150) }
        assertEquals("the one not in the library, once", 1, statesAsked())
        assertFalse("a held title has the library's own mark", w.store.watchedOnline(w.store.title("pd:b")!!))
        delay(500) // saved
        val later = world()
        try {
            later.store.restore(WatchlistCache(folder.root).load())
            until("the row") { later.store.items.isNotEmpty() }
            assertTrue("known on the first frame of the next start", later.store.watchedOnline(later.store.title("pd:a")!!))
        } finally {
            later.scope.cancel()
        }
        w.store.reset()
        assertFalse(w.store.watchedOnline(dev.shelf.tv.plex.PlexItem(ratingKey = "pd:a", type = "movie")))
    }

    @Test fun aQuestionThatBreaksTheListIsDropped() {
        for (broken in listOf(Reply(500), Reply(503), Reply(400), Reply(body = "<html>"), Reply(body = "[]"))) test { w ->
            fake.asked.clear(); statesBreak = broken
            loaded(w.store)
            assertEquals(2, w.store.items.size)
            assertEquals("tried once with it", 1, fake.asked.count { "watchlist/all" in it.path && "includeUserState" in it.path })
            w.store.refresh(force = true); delay(200)
            assertEquals("and not again", 1, fake.asked.count { "watchlist/all" in it.path && "includeUserState" in it.path })
        }
    }

    @Test fun aPartOfTheStateIsNoState() = test { w ->
        seen = setOf("a", "b")
        stateInList = """{"watchlistedAt":1700000000}"""
        loaded(w.store)
        until("asked for one by one") { w.store.watchedOnline(w.store.title("pd:a")!!) }
        w.store.refresh(force = true); delay(300)
        assertTrue("the list did not take it back", w.store.watchedOnline(w.store.title("pd:a")!!))
        stateInList = """{"viewCount":{"odd":1}}"""
        w.store.refresh(force = true); delay(300)
        assertEquals("a mark that cannot be read costs no title", 2, w.store.items.size)
    }

    @Test fun unknownClaimsNothing() = test { w ->
        statesFail = true; seen = setOf("a", "b")
        loaded(w.store)
        repeat(3) { w.store.match(); delay(100) }
        assertTrue(w.store.items.none(w.store::watchedOnline))
        assertTrue("not on after a failure", statesAsked() <= 4)
    }

    @Test fun anOldRequestForADeletedFilmIsSaidAndNotCalledRequested() = test { w ->
        movieReply = Reply(body = """{"mediaInfo":{"id":3,"tmdbId":97,"mediaType":"movie","status":7,"requests":[{"status":2}]}}""")
        requestReply = Reply(409, """{"message":"Request for this media already exists."}""")
        loaded(w.store)
        assertEquals(DownloadState.CanAsk, w.store.downloadState("pd:a"))
        w.store.press("pd:a")
        until("said") { w.store.downloadState("pd:a") == DownloadState.Failed(OLD_REQUEST) }
    }

    private fun row(status: Int, radarr: Int?, asked: String = "") =
        Reply(body = """{"mediaInfo":{"id":3,"tmdbId":97,"mediaType":"movie","status":$status,"serviceId":0,"externalServiceId":$radarr,"requests":[$asked]}}""")
    private fun changes() = fake.asked.filter { it.method != "GET" && it.path.startsWith("/api/v1/") && "auth" !in it.path }.map { it.path.removePrefix("/api/v1/") to it.body }

    @Test fun aDeletedFilmsOldRowIsPutRightByThePressOnDownloadOnly() = test { w ->
        gone = listOf(DeletedFilm("srv", "7", 97, service = 0, radarr = 12))
        movieReply = row(5, 12)
        loaded(w.store)
        assertEquals(DownloadState.CanAsk, w.store.downloadState("pd:a"))
        assertTrue("not by itself", changes().isEmpty())
        w.store.press("pd:a")
        until("sent") { w.store.downloadState("pd:a") == DownloadState.Requested }
        assertEquals(listOf("media/3/unknown", "request"), changes().map { it.first })
        assertEquals("""{"is4k":false}""", changes().first().second)
        w.store.press("pd:a"); delay(300)
        assertEquals(2, changes().size)
    }

    @Test fun withoutThatStepNothingIsRequested() = test { w ->
        gone = listOf(DeletedFilm("srv", "7", 97, service = 0, radarr = 12))
        movieReply = row(5, 12)
        loaded(w.store)
        for ((reply, words) in listOf(
            Reply(403) to "the right to manage requests", Reply(500) to "could not change that",
            Reply(body = """{"id":3,"status":5}""") to "could not change that", Reply(body = "<html>") to "Nothing was requested",
        )) {
            unknownReply = reply
            w.store.press("pd:a")
            until("said: $words") { (w.store.downloadState("pd:a") as? DownloadState.Failed)?.message?.let { words in it && it.endsWith("Nothing was requested.") } == true }
            delay(700)
        }
        assertTrue(requests().isEmpty())
    }

    @Test fun aNewDownloadsRowIsBelievedAndNeverTouched() = test { w ->
        gone = listOf(DeletedFilm("srv", "7", 97, service = 0, radarr = 12))
        movieReply = row(5, 12)
        loaded(w.store)
        // Between the page and the press somebody asked for it: Radarr has it anew, or is about to.
        for ((now, state) in listOf(row(5, 13) to DownloadState.Downloaded, row(3, 12, """{"status":2}""") to DownloadState.Requested)) {
            movieReply = row(5, 12); w.store.readStatus("pd:a")
            assertEquals(DownloadState.CanAsk, w.store.downloadState("pd:a"))
            movieReply = now
            w.store.press("pd:a")
            until("$state") { w.store.downloadState("pd:a") == state }
            delay(700)
        }
        assertTrue(changes().isEmpty())
    }

    @Test fun aRequestSeerrClosedAtOnceIsNotCalledRequested() = test { w ->
        requestReply = Reply(201, """{"id":1,"status":5}""")
        loaded(w.store)
        w.store.press("pd:a")
        until("said") { w.store.downloadState("pd:a") == DownloadState.Failed(CLOSED_REQUEST) }
        movieReply = row(5, 13) // downloaded since the page was read: Seerr's own view says so
        delay(700)
        w.store.press("pd:a")
        until("seen") { w.store.downloadState("pd:a") == DownloadState.Downloaded }
    }

    @Test fun undoSendsNothing() = test(countdownMs = 1500) { w ->
        loaded(w.store)
        w.store.press("pd:a")
        delay(100)
        w.store.press("pd:a") // within 700 ms: ignored
        assertTrue(w.store.isCounting("pd:a"))
        delay(700)
        w.store.press("pd:a")
        assertFalse(w.store.isCounting("pd:a"))
        delay(100)
        w.store.press("pd:a") // the second half of a double OK on Undo starts nothing
        assertFalse(w.store.isCounting("pd:a"))
        delay(1200)
        assertTrue(requests().isEmpty())
        w.store.press("pd:a")
        assertTrue("later it is a new Download", w.store.isCounting("pd:a"))
    }

    @Test fun whatTheLibraryGotMeanwhileIsNotRequested() = test(countdownMs = 600) { w ->
        loaded(w.store)
        inLibrary = setOf("a")
        w.store.press("pd:a")
        until("held") { w.store.downloadState("pd:a") == DownloadState.InLibrary }
        until("counted") { !w.store.isCounting("pd:a") }
        delay(200)
        assertTrue(requests().isEmpty())
        assertEquals("Film a is in your library already", said.last())
    }

    @Test fun aPageAsksTheLibraryAgain() = test { w ->
        loaded(w.store)
        assertEquals(DownloadState.CanAsk, w.store.downloadState("pd:a"))
        inLibrary = setOf("a")
        w.store.lookUp("pd:a")
        until("held") { w.store.downloadState("pd:a") == DownloadState.InLibrary }
    }

    @Test fun addingAsksWhetherSeerrDownloadsByItself() = test { w ->
        loaded(w.store)
        w.store.loadInfo()
        assertNull(w.store.autoRequestFor(show = false))
        autoMovies = true // switched on in Seerr since
        val a = w.store.title("pd:a")!!
        w.store.setListed(a, false)
        delay(200)
        assertTrue("taking off needs no warning", said.isEmpty())
        w.store.setListed(a, true)
        until("said") { said.any { it.startsWith("Seerr downloads every movie") } }
    }

    @Test fun theFreeSpaceIsAskedForTwiceAndAFailureKeepsIt() = test { w ->
        services = Reply(body = """[{"id":0,"is4k":false,"isDefault":true,"activeProfileId":1,"activeDirectory":"/m"}]""")
        // As Seerr does: the number it had, and the new one the next time.
        val numbers = ArrayDeque(listOf(159L, 233L))
        spaceReply = { Reply(body = """{"profiles":[{"id":1,"name":"HD"}],"rootFolders":[{"path":"/m","freeSpace":${numbers.removeFirst()}}]}""") }
        w.store.freshSpace(show = false)
        assertEquals(233L, w.store.quality(show = false)?.freeBytes)
        fun asked() = fake.asked.count { it.path == "/api/v1/service/radarr/0" }
        assertEquals(2, asked())
        w.store.freshSpace(show = false)
        assertEquals("fresh: not asked", 2, asked())
        spaceReply = { Reply(500) }
        w.store.libraryLost(PlexItem(ratingKey = "7", type = "movie"), 97, null, watched = false)
        val waits = launch { w.store.freshSpace(show = false) }
        delay(150)
        assertEquals("not before the minute is over", 2, asked())
        waits.cancel()
        val other = world()
        other.store.freshSpace(show = false)
        assertEquals("asked twice, and not on and on", 4, asked())
        assertNull(other.store.quality(show = false))
        other.scope.cancel()
        assertEquals("kept", 233L, w.store.quality(show = false)?.freeBytes)
    }

    @Test fun aRefusedRequestIsSaidInWords() = test { w ->
        loaded(w.store)
        requestReply = Reply(403, """{"message":"Movie quota exceeded."}""")
        w.store.press("pd:a")
        until("failed") { w.store.downloadState("pd:a") is DownloadState.Failed }
        assertTrue((w.store.downloadState("pd:a") as DownloadState.Failed).message.endsWith("Movie quota exceeded."))
        assertTrue(said.last().startsWith("Film a: "))
        // A 403 is also an expired sign-in: signed in once more and tried once more, then reported.
        assertEquals(2, requests().size)
        assertEquals("connect.sid=fresh", requests().last().headers["cookie"])
    }

    @Test fun aTitleInTheLibraryIsNeverOfferedAndNoAnswerIsNotNo() = test { w ->
        libraryFails = true
        w.store.refresh(force = true)
        until("asked") { w.store.matchFailed }
        assertEquals(DownloadState.Checking, w.store.downloadState("pd:a"))
        libraryFails = false
        inLibrary = setOf("a")
        w.store.match()
        until("held") { w.store.downloadState("pd:a") == DownloadState.InLibrary }
        assertEquals("9a", w.store.heldItem("pd:a")?.ratingKey)
        assertNull(w.store.heldItem("pd:b"))
    }

    @Test fun theHoldOkDownloadReadsWhatAPageWouldFirst() = test { w ->
        w.store.refresh(force = true)
        until("list") { keys(w.store) == listOf("pd:a", "pd:b") }
        assertTrue(w.store.mayDownload("pd:a"))
        w.store.prepare("pd:a")
        assertEquals(DownloadState.CanAsk, w.store.downloadState("pd:a"))
        inLibrary = setOf("b")
        w.store.match()
        until("held") { w.store.downloadState("pd:b") == DownloadState.InLibrary }
        assertFalse(w.store.mayDownload("pd:b"))
        w.store.press("pd:b")
        assertFalse(w.store.isCounting("pd:b"))
    }

    @Test fun theTrailerSeerrNamesIsWaitedForUntilItAnswers() = test { w ->
        movieReply = Reply(body = """{"relatedVideos":[{"site":"YouTube","type":"Trailer","url":"https://www.youtube.com/watch?v=vKQi3bBA1y8"}]}""")
        w.store.refresh(force = true)
        until("listed") { w.store.items.size == 2 }
        assertNull("not heard yet", w.store.youtubeTrailer("pd:a"))
        w.store.askTrailer("pd:a")
        assertEquals("vKQi3bBA1y8", w.store.youtubeTrailer("pd:a"))
        // Seerr that does not say, or names none: the search, not a wait without an end.
        movieReply = Reply(500)
        w.store.askTrailer("pd:b")
        assertEquals("", w.store.youtubeTrailer("pd:b"))
        movieReply = Reply(body = "{}")
        w.store.askTrailer("pd:b")
        assertEquals("", w.store.youtubeTrailer("pd:b"))
        w.store.disconnect()
        assertEquals("nobody to wait for", "", w.store.youtubeTrailer("pd:a"))
    }

    @Test fun noTokenGoesToSeerrWithoutAPress() = test(seerr = false) { w ->
        loaded(w.store)
        w.store.lookUp("pd:a")
        delay(300)
        assertTrue(fake.asked.none { it.path == "/api/v1/auth/plex" })
        assertEquals(SeerrLink.NONE, w.store.link) // a loopback host is not probed
    }

    @Test fun signingOutDropsTheListTheFileTheSeerrSignInAndWhatWasPending() = test(countdownMs = 800) { w ->
        loaded(w.store)
        until("saved") { java.io.File(folder.root, "watchlist.json").exists() }
        w.store.press("pd:a")
        prefs.signOut()
        w.store.reset()
        delay(1200)
        assertTrue(requests().isEmpty())
        assertTrue(w.store.items.isEmpty())
        assertFalse(w.store.visible)
        assertFalse(w.store.loaded)
        assertNull(w.store.session)
        assertNull(prefs.seerrSession)
        assertFalse(java.io.File(folder.root, "watchlist.json").exists())
    }
}
