package dev.shelf.tv.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.shelf.tv.data.Prefs
import dev.shelf.tv.plex.PlexClient
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.seerr.SeerrClient
import dev.shelf.tv.server.FilmFiles
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.safeError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    fun of(s: PlexServer, item: PlexItem): DeletedFilm? = deletedAs(films, s, item)
    fun has(tmdb: Int): Boolean = films.any { it.tmdb == tmdb }
}

/** A film that was asked about, as the question names it. */
class DeletePlan(val server: PlexServer, val film: PlexItem, val tmdb: Int, val mediaId: Int, internal val files: FilmFiles)

/** What came of asking about a film. */
sealed interface DeleteAsked {
    class Question(val plan: DeletePlan, val text: String) : DeleteAsked
    class No(val why: String) : DeleteAsked
}

/** What came of deleting it. [Done.guid]: the film as Plex online knows it (null: not known). */
sealed interface DeleteDone {
    class Done(val guid: String?, val watched: Boolean) : DeleteDone
    class No(val why: String) : DeleteDone
}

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
    private val client: (PlexServer) -> MediaClient,
    /** Where playback of a title was left is still to be told to the server. */
    private val owed: (String) -> Boolean,
    /** A film taken for deleted is there: it is shown again. [told]: say so. */
    private val onBack: (PlexServer, PlexItem, told: Boolean) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val stepMs: Long = 2_000,
    private val graceMs: Long = DELETE_GRACE_MS,
) {
    /** The films on their way out, by tmdb id: one delete at a time for each. */
    private val busy = HashSet<Int>()

    fun isDeleting(item: PlexItem): Boolean = deleting.contains(item.ratingKey)
    private val deleting = HashSet<String>()

    private fun name(s: PlexServer) = if (s.isJellyfin) "Jellyfin" else "Plex"

    /** Everything that has to be true of a film for its delete, read now: the film, its file, Seerr's row. */
    private suspend fun read(s: PlexServer, item: PlexItem): DeleteAsked {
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
        if (!files.listed) return DeleteAsked.No(notInLibraryLine(film))
        if (!files.there) return DeleteAsked.No(noFileLine(film, name(s)))
        if (!film.isMovie || film.ratingKey != item.ratingKey) return DeleteAsked.No(changedLine(film))
        if (owed(film.ratingKey)) return DeleteAsked.No(placeOwedLine(film, name(s)))
        val tmdb = filmTmdb(film) ?: return DeleteAsked.No(noTmdbLine(film))
        val target = try {
            val info = store.atSeerr { seerr.movie(it, tmdb) }.mediaInfo
            deleteTarget(film, tmdb, info, store.atSeerr { seerr.services(it, "radarr") })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "film delete: ${safeError(e)}")
            return DeleteAsked.No(seerrFailure(store.host, e) + " Nothing was deleted.")
        }
        return when (target) {
            is DeleteTarget.None -> DeleteAsked.No(target.why)
            is DeleteTarget.Row -> DeleteAsked.Question(DeletePlan(s, film, tmdb, target.mediaId, files), deleteQuestion(film))
        }
    }

    /** Delete was pressed on [item]: the question to ask, or why it cannot be. Nothing is changed anywhere. */
    suspend fun ask(s: PlexServer, item: PlexItem): DeleteAsked = read(s, item)

    /** The question of [plan] was answered with yes. Runs to its end once begun: call it in a scope no screen owns. */
    suspend fun delete(plan: DeletePlan): DeleteDone {
        if (!busy.add(plan.tmdb)) return DeleteDone.No("${filmName(plan.film)} is being deleted already.")
        deleting += plan.film.ratingKey
        return try {
            deleteOnce(plan)
        } finally {
            busy -= plan.tmdb
            deleting -= plan.film.ratingKey
        }
    }

    private suspend fun deleteOnce(asked: DeletePlan): DeleteDone {
        // Read again: the question may have stood for an hour.
        val plan = when (val now = read(asked.server, asked.film)) {
            is DeleteAsked.No -> return DeleteDone.No(now.why)
            is DeleteAsked.Question -> now.plan
        }
        val film = plan.film
        if (plan.tmdb != asked.tmdb || plan.mediaId != asked.mediaId) return DeleteDone.No(changedLine(asked.film))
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
        val host = store.host
        try {
            store.atSeerr { seerr.deleteFilmFile(it, plan.mediaId) }
            Log.i(TAG, "film delete: confirmed, watched=$watched")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "film delete: ${safeError(e)}")
            deleteRefusal(film, host, e)?.let { return DeleteDone.No(it) }
            val gone = isGone(plan)
            Log.i(TAG, "film delete: not confirmed, " + when (gone) { true -> "gone all the same"; false -> "still there"; null -> "not known" })
            if (gone != true) return DeleteDone.No(unconfirmedLine(film, host, e, gone))
        }
        val record = DeletedFilm(plan.server.id, film.ratingKey, plan.tmdb, online, clock())
        films.add(record)
        if (prefs.plexToken == token) store.libraryLost(film, plan.tmdb, online, watched)
        scope.launch { followUp(plan, record) }
        return DeleteDone.Done(online, watched)
    }

    /** The library is told to look, at once and again when Radarr has had its time; then what is there counts again. */
    private suspend fun followUp(plan: DeletePlan, record: DeletedFilm) {
        suspend fun look() = try {
            client(plan.server).lookAgain(plan.server, plan.files)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "film delete: the library was not told (${safeError(e)})")
        }
        val key = keyOf(plan.server, plan.film)
        waiting.add(key)
        try {
            look()
            delay(graceMs / 6)
            look()
            delay(graceMs - graceMs / 6)
            if (record in films.films) check(plan.server, plan.film, record, told = true)
        } finally {
            waiting.remove(key)
        }
    }

    /** After an error: true when Seerr or the library's disk says the film has gone, false when its file is there, null when neither could say. */
    private suspend fun isGone(plan: DeletePlan): Boolean? {
        var there: Boolean? = null
        repeat(TRIES) { n ->
            if (n > 0) delay(stepMs)
            // The row was not "deleted" before (a deleted one has no Radarr), so now it is by this.
            if (answer { store.atSeerr { seerr.movie(it, plan.tmdb) }.mediaInfo?.status == 7 } == true) return true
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

    private val checkedAt = HashMap<String, Long>()
    /** Films whose file is looked for when Radarr has had its time. */
    private val waiting = HashSet<String>()

    private fun keyOf(s: PlexServer, item: PlexItem) = s.id + " " + item.ratingKey

    private fun graceLeft(film: DeletedFilm): Long = (clock() - film.at).let { if (it in 0 until graceMs) graceMs - it else 0 }

    /**
     * The library of [s] lists [item], which was deleted: not noticed yet, or there again. Its file is looked for, once a minute at most and
     * not before Radarr has had its time. That is waited for here: after a restart nothing else would, and a library that does not change is not read again.
     */
    fun seen(s: PlexServer, item: PlexItem) {
        if (item.deletedAt != null) return
        scope.launch {
            val key = keyOf(s, item)
            var film = films.of(s, item) ?: return@launch
            if (graceLeft(film) > 0) {
                if (!waiting.add(key)) return@launch
                try {
                    while (graceLeft(film) > 0) {
                        delay(graceLeft(film))
                        film = films.of(s, item) ?: return@launch
                    }
                } finally {
                    waiting.remove(key)
                }
            }
            val now = clock()
            if (checkedAt[key]?.let { now - it in 0 until CHECK_GAP_MS } == true) return@launch
            checkedAt[key] = now
            check(s, item, film, told = false)
        }
    }

    private suspend fun check(s: PlexServer, item: PlexItem, film: DeletedFilm, told: Boolean) {
        val there = answer { client(s).filmFiles(s, item.ratingKey).there }
        if (there != true || film !in films.films) return
        Log.i(TAG, "film delete: a deleted film is there, shown again")
        films.drop(film)
        onBack(s, item, told)
    }

    private companion object {
        const val TAG = "Shelf"
        const val TRIES = 5
        const val CONFIRMS = 4
        const val SEARCHED = 4
        const val CHECK_GAP_MS = 60_000L
    }
}
