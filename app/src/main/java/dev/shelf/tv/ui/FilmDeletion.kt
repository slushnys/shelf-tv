package dev.shelf.tv.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexGuid
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.seerr.SeerrClient
import dev.shelf.tv.seerr.SeerrException
import dev.shelf.tv.seerr.SeerrMediaInfo
import dev.shelf.tv.seerr.SeerrSession
import dev.shelf.tv.seerr.hostOf
import dev.shelf.tv.server.FilmFiles
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.safeError
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** The films Shelf had deleted, kept over a restart: what a library still says of them is not shown (see HidingClient). */
class DeletedFilms(private val prefs: Prefs) {
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(DeletedFilm.serializer())

    var films by mutableStateOf(runCatching { prefs.deletedFilms?.let { json.decodeFromString(list, it) } }.getOrNull().orEmpty()); private set

    private fun keep(now: List<DeletedFilm>) {
        films = now
        prefs.deletedFilms = if (now.isEmpty()) null else json.encodeToString(list, now)
    }

    fun add(film: DeletedFilm) = keep((films.filterNot { it.server == film.server && it.key == film.key } + film).takeLast(DELETED_KEPT))
    fun drop(film: DeletedFilm) = keep(films - film)
    /** A sign-out: what was deleted there goes with it. Jellyfin's servers have names of their own ("jf:"). */
    fun forget(jellyfin: Boolean) = keep(films.filterNot { it.server.startsWith("jf:") == jellyfin })

    /** [item] of [s] is a copy with a file: only the title that was deleted is away from now on. */
    fun keepsCopy(s: PlexServer, item: PlexItem) = keep(films.map { if (isCopyOf(it, s, item)) it.copy(only = true) else it })
    /** The library does not list [film] any more. */
    fun noticed(film: DeletedFilm) = keep(films.map { if (it == film) it.copy(noticed = true) else it })

    fun of(s: PlexServer, item: PlexItem): DeletedFilm? = deletedAs(films, s, item)
    /** The records of film [tmdb], while the library holds no copy of it as far as Shelf knows. */
    fun recordsOf(tmdb: Int): List<DeletedFilm> = films.filter { it.tmdb == tmdb && !it.only }
    fun has(tmdb: Int): Boolean = recordsOf(tmdb).isNotEmpty()
}

/** The deletes whose end is not known yet, kept over a restart. Written before the change is seen: Shelf may be gone the next moment. */
class OpenDeletes(private val prefs: Prefs) {
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(OpenDelete.serializer())

    var all by mutableStateOf(runCatching { prefs.openDeletes?.let { json.decodeFromString(list, it) } }.getOrNull().orEmpty()); private set

    private fun keep(now: List<OpenDelete>) {
        if (now == all) return
        prefs.openDeletes = if (now.isEmpty()) null else json.encodeToString(list, now)
        all = now
    }

    fun add(open: OpenDelete) = keep(all.filterNot { it.server == open.server && it.key == open.key } + open)
    fun drop(open: OpenDelete) = keep(all - open)
    fun forget(jellyfin: Boolean) = keep(all.filterNot { it.server.startsWith("jf:") == jellyfin })
    /** Nobody knows yet whether film [tmdb] was deleted. */
    fun has(tmdb: Int): Boolean = all.any { it.tmdb == tmdb }
}

/** Whose numbers Seerr's row numbers are: the Seerr, and the account signed in there. */
data class SeerrPlace(val base: String, val userId: Int)

/** A film that was asked about, as the question names it. [mediaId] is row [mediaId] of [at] only. [wasDeleted]: that row said "deleted" already.
 * [radarr]: the film's number in Seerr's Radarr server [service]. */
class DeletePlan(
    val server: PlexServer, val film: PlexItem, val tmdb: Int, val mediaId: Int, internal val files: FilmFiles,
    internal val at: SeerrPlace, internal val wasDeleted: Boolean, internal val service: Int? = null, internal val radarr: Int? = null,
)

/** What came of asking about a film. */
sealed interface DeleteAsked {
    class Question(val plan: DeletePlan, val text: String) : DeleteAsked
    class No(val why: String) : DeleteAsked
}

/** What came of deleting it. [Done.guid]: the film as Plex online knows it (null: not known). */
sealed interface DeleteDone {
    class Done(val guid: String?, val watched: Boolean) : DeleteDone
    class No(val why: String) : DeleteDone
    /** Not known yet: it is looked for again, and `onSettled` tells. */
    class Open(val why: String) : DeleteDone
}

/** Seerr is another one than the film was asked about at. */
private class OtherSeerr : java.io.IOException("another Seerr or account")

/**
 * Deletes a film: Seerr has Radarr remove it, and nothing else is ever asked to. First the record, then the delete: a film the
 * library calls watched is deleted only once the Plex account says so too. [client] is the library's own, nothing hidden.
 */
class FilmDeletion(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val plex: PlexClient,
    private val seerr: SeerrClient,
    private val store: WatchlistStore,
    private val films: DeletedFilms,
    private val opens: OpenDeletes,
    private val client: (PlexServer) -> MediaClient,
    /** Where playback of a title was left is still to be told to the server. */
    private val owed: suspend (PlexServer, String) -> Boolean,
    /** A film taken for deleted is there: it is shown again. [told]: say so. */
    private val onBack: (PlexServer, PlexItem, told: Boolean) -> Unit,
    /** What became of a delete that was [DeleteDone.Open]: done, or not. */
    private val onSettled: (DeletePlan, DeleteDone) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val stepMs: Long = 2_000,
    private val graceMs: Long = DELETE_GRACE_MS,
    /** The first wait for a library that does not answer; each one after it is twice as long. */
    private val retryMs: Long = 5_000,
    private val gapMs: Long = CHECK_GAP_MS,
) {
    /** The films on their way out, by tmdb id: one delete at a time for each. */
    private val busy = HashSet<Int>()

    /** Why [item] cannot be asked about now: it is on its way out, or nobody knows yet whether it went. */
    fun busyLine(s: PlexServer, item: PlexItem): String? = when (deleting[keyOf(s, item)]) {
        false -> deletingLine(item)
        true -> opens.all.firstOrNull { it.server == s.id && it.key == item.ratingKey }.let { openLine(item, waited = it != null && left(it) == 0L) }
        null -> filmTmdb(item)?.let { tmdb -> openLineOf(tmdb, item) }
    }
    /** By [keyOf]; true: Seerr gave no clear answer. */
    private val deleting = mutableStateMapOf<String, Boolean>()

    /** [item] is on its way out: its page and its tiles say so. */
    fun isDeleting(s: PlexServer, item: PlexItem): Boolean = deleting[keyOf(s, item)] == false

    /** Another copy of [item], film [tmdb], may have been deleted. */
    private fun openLineOf(tmdb: Int, item: PlexItem): String? = opens.all.firstOrNull { it.tmdb == tmdb }?.let { openLine(item, waited = left(it) == 0L) }
    private fun left(open: OpenDelete) = graceLeft(open.at, clock(), graceMs)

    init {
        // Those Shelf was ended in the middle of, or restarted before it knew: [lookAt] goes on with them.
        for (open in opens.all) { busy += open.tmdb; deleting[open.server + " " + open.key] = true }
    }

    private fun name(s: PlexServer) = if (s.isJellyfin) "Jellyfin" else "Plex"

    /** Everything that has to be true of a film for its delete, read now: the film, its file, Seerr's row. */
    private suspend fun read(s: PlexServer, item: PlexItem): DeleteAsked {
        if (deleting[keyOf(s, item)] == true) return DeleteAsked.No(busyLine(s, item) ?: openLine(item))
        val c = client(s)
        val film: PlexItem
        val files: FilmFiles
        try {
            film = c.playable(s, item.ratingKey) ?: return DeleteAsked.No(notInLibraryLine(item))
            files = c.filmFiles(s, item.ratingKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "film delete: ${safeError(e)}")
            return DeleteAsked.No(if (notThere(e)) notInLibraryLine(item) else libraryFailureLine(name(s)))
        }
        filmTmdb(film)?.let { openLineOf(it, film) }?.let { return DeleteAsked.No(it) }
        if (!files.listed) return DeleteAsked.No(notInLibraryLine(film))
        if (!files.there) return DeleteAsked.No(noFileLine(film, name(s)))
        if (!film.isMovie || film.ratingKey != item.ratingKey) return DeleteAsked.No(otherFilmLine(item))
        if (owed(s, film.ratingKey)) return DeleteAsked.No(placeOwedLine(film, name(s)))
        val tmdb = filmTmdb(film) ?: return DeleteAsked.No(noTmdbLine(film))
        val at: SeerrPlace
        val info: SeerrMediaInfo?
        val target = try {
            val (place, title) = store.atSeerr { SeerrPlace(it.base, it.userId) to seerr.movie(it, tmdb) }
            at = place
            info = title.mediaInfo
            deleteTarget(film, tmdb, info, at(place) { seerr.services(it, "radarr") }, s.isJellyfin)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OtherSeerr) {
            return DeleteAsked.No(OTHER_SEERR)
        } catch (e: Exception) {
            Log.w(TAG, "film delete: ${safeError(e)}")
            return DeleteAsked.No(seerrFailure(store.host, e) + " Nothing was deleted.")
        }
        return when (target) {
            is DeleteTarget.None -> DeleteAsked.No(target.why)
            is DeleteTarget.Row -> DeleteAsked.Question(DeletePlan(s, film, tmdb, target.mediaId, files, at, info?.status == 7, info?.serviceId, info?.externalServiceId), deleteQuestion(film))
        }
    }

    /** [block] at Seerr [place] only: whichever sign-in is used, a new one after a 403 too, it is looked at before anything is sent. */
    private suspend fun <T> at(place: SeerrPlace, block: suspend (SeerrSession) -> T): T = store.atSeerr {
        if (SeerrPlace(it.base, it.userId) != place) throw OtherSeerr()
        block(it)
    }

    /** Delete was pressed on [item]: the question to ask, or why it cannot be. Nothing is changed anywhere. */
    suspend fun ask(s: PlexServer, item: PlexItem): DeleteAsked = read(s, item)

    /** The question of [plan] was answered with yes. Runs to its end once begun: call it in a scope no screen owns. */
    suspend fun delete(plan: DeletePlan): DeleteDone {
        if (!busy.add(plan.tmdb)) return DeleteDone.No(busyLine(plan.server, plan.film) ?: deletingLine(plan.film))
        val key = keyOf(plan.server, plan.film)
        deleting[key] = false
        var open = false
        return try {
            deleteOnce(plan).also { open = it is DeleteDone.Open }
        } finally {
            if (open) deleting[key] = true else free(plan)
        }
    }

    private fun free(plan: DeletePlan) {
        busy -= plan.tmdb
        deleting -= keyOf(plan.server, plan.film)
    }

    private suspend fun deleteOnce(asked: DeletePlan): DeleteDone {
        // Read again: the question may have stood for an hour.
        val plan = when (val now = read(asked.server, asked.film)) {
            is DeleteAsked.No -> return DeleteDone.No(now.why)
            is DeleteAsked.Question -> now.plan
        }
        val film = plan.film
        if (plan.at != asked.at) return DeleteDone.No(OTHER_SEERR)
        if (plan.tmdb != asked.tmdb) return DeleteDone.No(otherFilmLine(asked.film))
        if (plan.mediaId != asked.mediaId) return DeleteDone.No(changedLine(asked.film))
        // The question said what stays: it was answered for that.
        if (watchedWords(film) != watchedWords(asked.film)) return DeleteDone.No(marksChangedLine(film, name(plan.server)))
        val token = prefs.plexToken ?: return DeleteDone.No(NO_SEERR_TO_DELETE)
        val watched = wasWatched(film)
        val online = try {
            onlineGuid(film, plan.tmdb, token, search = watched).also { if (watched) recordWatched(token, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (watched) {
                Log.w(TAG, "film delete: not recorded as watched (${safeError(e)}): nothing deleted")
                return DeleteDone.No(notRecordedLine(film))
            }
            null
        }
        val open = OpenDelete(
            plan.server.id, film.ratingKey, plan.tmdb, film.title, film.year, plan.mediaId, plan.at.base, plan.at.userId, plan.wasDeleted,
            plan.service, plan.radarr, online, watched, accountMark(token).orEmpty(), plan.files.paths, plan.files.section, clock(),
        )
        // Not in a finally: whatever ends Shelf in between leaves it open.
        return carryOut(plan, open).also { if (it !is DeleteDone.Open) opens.drop(open) }
    }

    /** Asks Seerr for the delete of [plan], once, and finds out how it ended. [open] is on the disk before that. */
    private suspend fun carryOut(plan: DeletePlan, open: OpenDelete): DeleteDone {
        val film = plan.film
        val host = hostOf(plan.at.base)
        // False while Seerr cannot have been asked to delete anything.
        var sent = false
        try {
            at(plan.at) {
                opens.add(open)
                sent = true
                try {
                    seerr.deleteFilmFile(it, plan.mediaId)
                } catch (e: SeerrException) {
                    if (e.code == 401 || e.code == 403) sent = false // refused; a second try may never get as far
                    throw e
                }
            }
            Log.i(TAG, "film delete: confirmed, watched=${open.watched}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: OtherSeerr) {
            return DeleteDone.No(OTHER_SEERR)
        } catch (e: Exception) {
            Log.w(TAG, "film delete: ${safeError(e)}")
            deleteRefusal(film, host, e)?.let { return DeleteDone.No(it) }
            if (!sent) return DeleteDone.No(seerrFailure(host, e) + " Nothing was deleted.")
            val gone = isGone(plan, TRIES)
            // Radarr may have it and take minutes over it: a file that is there says nothing before that.
            val waits = gone != true && mayBeTaken(e)
            Log.i(TAG, "film delete: not confirmed, " + when { gone == true -> "gone all the same"; waits -> "not known yet"; gone == false -> "still there"; else -> "not known" })
            if (waits) {
                if (open !in opens.all) return DeleteDone.No(neverKnownLine(film)) // signed out meanwhile
                settleLater(plan, open)
                return DeleteDone.Open(unconfirmedLine(film, host, e, gone))
            }
            if (gone != true) return DeleteDone.No(unconfirmedLine(film, host, e, gone))
        }
        return gone(plan, open)
    }

    /** The film of [plan] has gone: kept from what the library still says, and the library is told. A sign-out meanwhile: nothing is kept. */
    private fun gone(plan: DeletePlan, open: OpenDelete): DeleteDone.Done {
        val done = DeleteDone.Done(open.guid, open.watched)
        if (open !in opens.all) return done
        films.add(DeletedFilm(plan.server.id, plan.film.ratingKey, plan.tmdb, open.guid, clock(), service = open.service, radarr = open.radarr))
        if (accountMark(prefs.plexToken) == open.account) store.libraryLost(plan.film, plan.tmdb, open.guid, open.watched)
        named[keyOf(plan.server, plan.film)] = plan.film
        look(plan.server, plan.film)
        scope.launch { tellLibrary(plan); delay(graceMs / 6); tellLibrary(plan) }
        return done
    }

    private suspend fun tellLibrary(plan: DeletePlan) = try {
        client(plan.server).lookAgain(plan.server, plan.files)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "film delete: the library was not told (${safeError(e)})")
    }

    /** The deletes that are being found out about, by [keyOf], and the library asked for each. */
    private val settles = HashMap<String, Pair<PlexServer, Job>>()

    private fun settleLater(plan: DeletePlan, open: OpenDelete) {
        settles[keyOf(plan.server, plan.film)] = plan.server to scope.launch { settle(plan, open) }
    }

    /**
     * Finds out what became of a delete nobody confirmed, once Radarr has had its time ([left], also of one from before a restart).
     * The film stays on screen until then.
     */
    private suspend fun settle(plan: DeletePlan, open: OpenDelete) {
        tellLibrary(plan)
        delay((left(open) - graceMs * 5 / 6).coerceAtLeast(0))
        tellLibrary(plan)
        var gone = isGone(plan, 1) == true
        if (!gone) {
            delay(left(open))
            gone = !untilAnswered { client(plan.server).filmFiles(plan.server, plan.film.ratingKey) }.there
        }
        Log.i(TAG, "film delete: looked again, " + if (gone) "gone" else "not deleted")
        val done = if (gone) gone(plan, open) else DeleteDone.No(notDeletedLine(plan.film))
        opens.drop(open)
        free(plan)
        onSettled(plan, done)
    }

    /** Goes on with the deletes on [s] that Shelf did not see the end of. Nothing is asked to be deleted again. */
    private fun resume(s: PlexServer) {
        for (open in opens.all) {
            val key = open.server + " " + open.key
            // Not one that is being asked for right now (false), nor one already waited for, unless the server has moved since.
            if (open.server != s.id || deleting[key] != true) continue
            settles[key]?.let { (at, job) -> if (job.isActive) { if (at.baseUrl == s.baseUrl) continue else job.cancel() } }
            Log.i(TAG, "film delete: open from before, looked at again in ${left(open) / 1000}s")
            val film = PlexItem(ratingKey = open.key, type = "movie", title = open.title, year = open.year, guid = open.guid, guids = listOf(PlexGuid("tmdb://${open.tmdb}")))
            settleLater(
                DeletePlan(
                    s, film, open.tmdb, open.mediaId, FilmFiles(listed = true, there = true, open.paths, open.section),
                    SeerrPlace(open.base, open.userId), open.wasDeleted, open.service, open.radarr,
                ),
                open,
            )
        }
    }

    /** A sign-out: what was open there is nobody's to ask about any more. One that Seerr is being asked for ends with its answer. */
    fun forget(jellyfin: Boolean) {
        for (open in opens.all) {
            val key = open.server + " " + open.key
            if (open.server.startsWith("jf:") != jellyfin || deleting[key] != true) continue
            settles.remove(key)?.second?.cancel()
            busy -= open.tmdb
            deleting -= key
        }
        opens.forget(jellyfin)
    }

    /** After an error: true when Seerr or the library's disk says the film has gone, false when its file is there, null when neither could say. */
    private suspend fun isGone(plan: DeletePlan, tries: Int): Boolean? {
        var there: Boolean? = null
        repeat(tries) { n ->
            if (n > 0) delay(stepMs)
            // Only a row that did not say "deleted" before says it because of this.
            if (!plan.wasDeleted && answer { at(plan.at) { seerr.movie(it, plan.tmdb) }.mediaInfo?.status == 7 } == true) return true
            there = answer { client(plan.server).filmFiles(plan.server, plan.film.ratingKey).there }
            if (there == false) return true
        }
        return if (there == true) false else null
    }

    private suspend fun <T> answer(ask: suspend () -> T): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    // ---------------- the record ----------------

    /** [film] as Plex online knows it: by the library's own Plex id, else the title there with the same tmdb id. [search]: worth asking for. */
    private suspend fun onlineGuid(film: PlexItem, tmdb: Int, token: String, search: Boolean): String? {
        film.guid?.takeIf { it.startsWith("plex://movie/") }?.let { return it }
        store.listedAs(film)?.takeIf { it.isMovie && filmTmdb(it) == tmdb }?.guid?.let { return it }
        if (!search) return null
        for (found in plex.catalogSearch(token, film.title).filter { it.isMovie }.take(SEARCHED)) {
            val full = if (filmTmdb(found) != null) found else plex.catalogItem(token, dev.shelf.tv.plex.catalogId(found.ratingKey)) ?: continue
            if (filmTmdb(full) == tmdb) return full.guid
        }
        return null
    }

    /** Returns only when the account itself says that it has watched [guid]; everything else throws. */
    private suspend fun recordWatched(token: String, guid: String?) {
        val id = guid?.substringAfterLast('/') ?: throw java.io.IOException("no such film online")
        if (plex.seenOnline(token, id, show = false)) return
        plex.markSeenOnline(token, id)
        repeat(CONFIRMS) { n ->
            if (n > 0) delay(stepMs / 2)
            if (plex.seenOnline(token, id, show = false)) return
        }
        throw java.io.IOException("the mark did not show")
    }

    // ---------------- a film that is there after all ----------------

    /** When a title's file was last looked for with an answer, by [keyOf]. */
    private val checkedAt = HashMap<String, Long>()
    /** The titles whose file is being looked for, or waited to be. */
    private val looks = HashMap<String, Job>()
    /** Films deleted since Shelf started, as they were called: one that is there after all is told of. */
    private val named = HashMap<String, PlexItem>()
    /** Counts the times a server came back: whoever waits for one asks again then. */
    private val servedAgain = MutableStateFlow(0)

    private fun keyOf(s: PlexServer, item: PlexItem) = s.id + " " + item.ratingKey

    private fun left(since: Long, ms: Long): Long = (clock() - since).let { if (it in 0 until ms) ms - it else 0 }

    /** The library of [s] lists [item], which was deleted: not noticed yet, or there again. Its file is looked for. */
    fun seen(s: PlexServer, item: PlexItem) {
        if (item.deletedAt != null) return
        scope.launch { look(s, item) }
    }

    /**
     * [s] answers (Shelf started, or the server is back): a delete still open is gone on with, and what was deleted there and is
     * still listed is looked for, whether a list on screen names it or not.
     */
    fun lookAt(s: PlexServer) {
        servedAgain.value++
        resume(s)
        for (film in films.films) if (film.server == s.id && !film.noticed) look(s, PlexItem(ratingKey = film.key, type = "movie"))
    }

    /**
     * Looks for the file of [item], a deleted film, until the server has said whether it is there: a film that exists must
     * never stay hidden. Not before Radarr has had its time, and once a minute at most; what comes too early waits.
     */
    private fun look(s: PlexServer, item: PlexItem) {
        val key = keyOf(s, item)
        if (looks[key]?.isActive == true) return
        looks[key] = scope.launch {
            while (true) {
                val film = films.of(s, item) ?: return@launch
                val wait = maxOf(left(film.at, graceMs), checkedAt[key]?.let { left(it, gapMs) } ?: 0)
                if (wait <= 0) break
                delay(wait)
            }
            val files = untilAnswered({ films.of(s, item) != null }) { client(s).filmFiles(s, item.ratingKey) } ?: return@launch
            checkedAt[key] = clock()
            val film = films.of(s, item) ?: return@launch
            val itself = film.server == s.id && film.key == item.ratingKey
            if (files.there) {
                Log.i(TAG, "film delete: a deleted film is there" + (if (itself) "" else " as another copy") + ", shown again")
                if (itself) films.drop(film) else films.keepsCopy(s, item)
                onBack(s, named[key] ?: item, key in named)
            } else if (!files.listed && itself) films.noticed(film)
            named.remove(key)
        }
    }

    private suspend fun <T : Any> untilAnswered(ask: suspend () -> T): T = checkNotNull(untilAnswered({ true }, ask))

    /** [ask], again and again with growing waits, until it answers; null once it is not [wanted] any more. */
    private suspend fun <T : Any> untilAnswered(wanted: () -> Boolean, ask: suspend () -> T): T? {
        var wait = retryMs
        while (wanted()) {
            val served = servedAgain.value
            answer { ask() }?.let { return it }
            val back = withTimeoutOrNull(wait) { servedAgain.first { it != served } } != null
            wait = if (back) retryMs else (wait * 2).coerceAtMost(RETRY_MOST_MS)
        }
        return null
    }

    private companion object {
        const val TAG = "Shelf"
        const val TRIES = 5
        const val CONFIRMS = 4
        const val SEARCHED = 4
        const val CHECK_GAP_MS = 60_000L
        const val RETRY_MOST_MS = 300_000L
    }
}
