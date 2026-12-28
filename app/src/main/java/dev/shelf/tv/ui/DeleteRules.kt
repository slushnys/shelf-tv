package dev.shelf.tv.ui

import dev.shelf.tv.jellyfin.jfId
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.plex.isCatalog
import dev.shelf.tv.seerr.SeerrException
import dev.shelf.tv.seerr.SeerrMediaInfo
import dev.shelf.tv.seerr.SeerrService
import kotlinx.serialization.Serializable

// What deleting a film decides, kept pure so it is unit tested; FilmDeletion does the asking and keeps the state.

// ---------------------------------------------------------------- which film

/** Delete is offered for [item]: a film of a library that is the user's own. [signedIn]: with Plex, whose account Seerr asks for. */
fun mayDelete(item: PlexItem, s: PlexServer?, savedId: String?, signedIn: Boolean): Boolean =
    s != null && signedIn && item.isMovie && !item.isCatalog && s.owned && !isStandIn(s, savedId)

/** The one tmdb id the library's own item carries; null for none, and for more than one: then nobody can say which film it is. */
fun filmTmdb(item: PlexItem): Int? =
    item.guids.filter { it.id.startsWith("tmdb://") }.map { it.id.substringAfter("://").toIntOrNull() }.distinct().singleOrNull()

/** The library says the film was watched to its end at least once, whatever was started again since. */
fun wasWatched(film: PlexItem): Boolean = (film.viewCount ?: 0) > 0

/** Seerr's row of the film to delete, or why there is none. */
sealed interface DeleteTarget {
    data class Row(val mediaId: Int) : DeleteTarget
    data class None(val why: String) : DeleteTarget
}

/**
 * The row of Seerr that is [film] ([tmdb]) and that Radarr has. [radarrs]: Seerr's Radarr servers. Seerr asks the row's own
 * server only when its number is not 0, else its default one, and answers "deleted" even when that one never had the film:
 * so the server it would ask has to be the one the film is on. A row that names its title in this kind of library
 * ([jellyfin] or Plex) has to name this one: else the copy Radarr has need not be the one on screen.
 */
fun deleteTarget(film: PlexItem, tmdb: Int, info: SeerrMediaInfo?, radarrs: List<SeerrService>, jellyfin: Boolean): DeleteTarget {
    val name = filmName(film)
    val id = info?.id ?: return DeleteTarget.None("Seerr does not know $name, so Shelf cannot delete it.")
    if (info.tmdbId != tmdb || info.mediaType != "movie") return DeleteTarget.None("Seerr answered about another title, so nothing was deleted.")
    val on = info.serviceId
    if (on == null || info.externalServiceId == null) return DeleteTarget.None("Radarr does not have $name, so Shelf cannot delete it.")
    val copy = (if (jellyfin) info.jellyfinMediaId else info.ratingKey)?.takeIf { it.isNotBlank() }
    if (copy != null && !(if (jellyfin) sameJellyfinId(copy, jfId(film.ratingKey)) else copy == film.ratingKey)) return DeleteTarget.None(otherCopyLine(film))
    val fit = radarrs.filter { !it.is4k }
    if (fit.none { it.id == on }) return DeleteTarget.None(lostRadarrLine(film))
    val asked = if (on != 0) fit.firstOrNull { it.id == on } else fit.firstOrNull { it.isDefault }
    return if (asked?.id == on) DeleteTarget.Row(id) else DeleteTarget.None(NO_RADARR)
}

/** Jellyfin writes an id with and without its dashes. */
private fun sameJellyfinId(a: String, b: String) = a.replace("-", "").equals(b.replace("-", ""), ignoreCase = true)

/** The film as the question and every message name it. */
fun filmName(film: PlexItem): String = film.title + (film.year?.let { " ($it)" } ?: "")

// ---------------------------------------------------------------- what the screen says

fun deleteQuestion(film: PlexItem): String = "Delete ${filmName(film)}? Radarr deletes the film's file, and it cannot be brought back. " + watchedWords(film)

/** What the question says of the film's marks, and what stays of them. */
fun watchedWords(film: PlexItem): String = when {
    wasWatched(film) -> "You have watched it, and your Plex account keeps that."
    (film.viewOffset ?: 0L) > 0L -> "You have not watched it to the end, and your place in it is lost."
    else -> "It is not marked as watched."
}

fun deletedLine(film: PlexItem): String = "${filmName(film)} was deleted"

fun deletingLine(film: PlexItem): String = "${filmName(film)} is being deleted"

fun connectToDeleteLine(host: String): String = "Shelf deletes films through Seerr at $host. Connecting signs in there with your Plex account."

const val NO_SEERR_TO_DELETE = "Shelf deletes films through Seerr, which is not connected."

/** Seerr asks no Radarr, or not the one that has the film. */
const val NO_RADARR = "Seerr does not say which Radarr deletes this film. In Seerr open Settings, Services, Radarr and turn on Default Server. Nothing was deleted."

/** The film is on a Radarr that Seerr does not have (any more), or has for 4K only: a default server would not be asked for it. */
fun lostRadarrLine(film: PlexItem): String = "Seerr has ${filmName(film)} on a Radarr server that is no longer in its settings, or is for 4K only. Look in Seerr: Settings, Services, Radarr. Nothing was deleted."

fun otherCopyLine(film: PlexItem): String = "Seerr has another copy of ${filmName(film)}, or an old entry that its next library scan puts right. Nothing was deleted. Try again after that scan."

const val OTHER_SEERR = "Shelf was connected to another Seerr or account meanwhile. Nothing was deleted. Try again."

fun noTmdbLine(film: PlexItem): String = "${filmName(film)} has no TMDB number of its own in your library, so Seerr cannot tell which film it is. Nothing was deleted."

fun notInLibraryLine(film: PlexItem): String = "${filmName(film)} is no longer in your library."

fun noFileLine(film: PlexItem, server: String): String = "$server cannot read the file of ${filmName(film)} right now. Is its drive connected? Nothing was deleted."

fun libraryFailureLine(server: String): String = "$server did not answer. Nothing was deleted."

fun placeOwedLine(film: PlexItem, server: String): String = "$server does not know yet where you stopped in ${filmName(film)}. Nothing was deleted. Try again in a moment."

fun notRecordedLine(film: PlexItem): String = "You have watched ${filmName(film)}, but Plex online did not confirm that your account keeps that. Nothing was deleted. Try again later."

fun changedLine(film: PlexItem): String = "${filmName(film)} changed in Seerr meanwhile. Nothing was deleted. Try again."

fun otherFilmLine(film: PlexItem): String = "${filmName(film)} changed in your library meanwhile. Nothing was deleted. Try again."

fun marksChangedLine(film: PlexItem, server: String): String = "What $server says of how far you watched ${filmName(film)} has changed since the question. Nothing was deleted. Try again."

/** The end of a delete that was not known at first ([openLine]). */
fun notDeletedLine(film: PlexItem): String = "${filmName(film)} was not deleted: its file is still in your library."

/** [waited]: the 3 minutes are over, and the library has not answered since. */
fun openLine(film: PlexItem, waited: Boolean = false): String =
    "Whether ${filmName(film)} was deleted is not known yet. " + if (waited) "Shelf asks again until it knows." else "Shelf looks again in 3 minutes."

/** The account was signed out while nobody knew: Shelf looks no more. */
fun neverKnownLine(film: PlexItem): String = "Whether ${filmName(film)} was deleted is not known. Look in Radarr."

fun stillThereLine(film: PlexItem): String = "${filmName(film)} is still in your library: there is another copy, or its file was not deleted."

/** Seerr said no, so there is nothing to find out: the words for it; null for a failure that leaves it open. */
fun deleteRefusal(film: PlexItem, host: String, e: Throwable): String? = when ((e as? SeerrException)?.code) {
    401, 403 -> "Your Plex account may not delete films in Seerr at $host. It needs the right to manage requests there. Nothing was deleted."
    409 -> NO_RADARR
    else -> null
}

/** Seerr may have passed the delete on before it failed with [e]: no answer, or trouble of its own (it gives up on a slow Radarr after 10 s). */
fun mayBeTaken(e: Throwable): Boolean = e !is SeerrException || e.code >= 500

/** What became of a delete that Seerr did not confirm. [gone]: the film is deleted after all; null: nobody could say. */
fun unconfirmedLine(film: PlexItem, host: String, e: Throwable, gone: Boolean?): String {
    val name = filmName(film)
    if (gone == true) return deletedLine(film)
    val what = when {
        e !is SeerrException -> "Seerr at $host did not answer."
        e.code == 404 -> "Seerr at $host no longer has $name."
        e.code >= 500 -> "Seerr at $host had trouble with Radarr."
        else -> "Seerr at $host could not delete $name."
    }
    if (mayBeTaken(e)) return "$what ${openLine(film)}"
    return what + if (gone == false) " The film is still there." else " Whether $name was deleted is not known. Look in Radarr."
}

// ---------------------------------------------------------------- a deleted film the library still lists

/**
 * A film Shelf had deleted: title [key] of server [server], the film [tmdb] (and [guid], Plex's own). [at]: wall clock.
 * No name is kept. [only]: another copy of the film is there, so nothing but that very title is meant. [noticed]: the library
 * does not list it any more. [radarr]: the number it had in Seerr's Radarr server [service].
 */
@Serializable
data class DeletedFilm(
    val server: String, val key: String, val tmdb: Int, val guid: String? = null, val at: Long = 0,
    val only: Boolean = false, val noticed: Boolean = false, val service: Int? = null, val radarr: Int? = null,
)

/**
 * A delete whose end is not known yet, kept from just before Seerr is asked for it until it is ([FilmDeletion]), so that a
 * restart does not forget it: the film as [DeletedFilm] knows it, its name for the message, what Seerr called it ([mediaId] at
 * [base] for user [userId]) and what else its end needs. [account]: the Plex account it was made with ([accountMark]). [at]: wall
 * clock, when Seerr was asked. It is only ever looked at again, never sent again.
 */
@Serializable
data class OpenDelete(
    val server: String, val key: String, val tmdb: Int, val title: String, val year: Int? = null, val mediaId: Int, val base: String,
    val userId: Int, val wasDeleted: Boolean = false, val service: Int? = null, val radarr: Int? = null, val guid: String? = null,
    val watched: Boolean = false, val account: String = "", val paths: List<String> = emptyList(), val section: String? = null, val at: Long = 0,
)

/** What is left of the time Radarr gets for a delete asked for at [at]. A clock that was set back since says nothing: all of it. */
fun graceLeft(at: Long, now: Long, graceMs: Long): Long = (graceMs - (now - at).coerceAtLeast(0)).coerceAtLeast(0)

private fun DeletedFilm.isItself(s: PlexServer, item: PlexItem) = server == s.id && key == item.ratingKey

/** [item] of [s] is the same film as [film] under another key, or on another of the user's servers. */
fun isCopyOf(film: DeletedFilm, s: PlexServer, item: PlexItem): Boolean =
    s.owned && !film.isItself(s, item) && ((film.guid != null && film.guid == item.guid) || film.tmdb == filmTmdb(item))

/**
 * The deleted film [item] of [s] is, if it is one: that very title, or the same film on another of the user's servers (the
 * same files, as a rule). Never by its name.
 */
fun deletedAs(films: List<DeletedFilm>, s: PlexServer, item: PlexItem): DeletedFilm? {
    if (films.isEmpty() || !item.isMovie) return null
    return films.firstOrNull { it.isItself(s, item) } ?: films.firstOrNull { !it.only && isCopyOf(it, s, item) }
}

/** Radarr deletes the file a while after it said so: until then a file that is there means nothing. */
const val DELETE_GRACE_MS = 180_000L

const val DELETED_KEPT = 200

/**
 * Seerr's row [info] is from before the film was deleted ([deleted]: Shelf's records of it): it names no film in Radarr (its scan
 * of a library that still lists the film calls it available again), or the very one that went (a delete Radarr carried out after
 * Seerr had given up leaves the row as it was). Radarr gives a film that is added again another number: that one is there.
 */
fun isOldRow(info: SeerrMediaInfo, deleted: List<DeletedFilm>): Boolean =
    deleted.isNotEmpty() && (info.externalServiceId == null || deleted.any { it.radarr == info.externalServiceId && it.service == info.serviceId })

/** Seerr holds such a row for a film that is there: it takes a request for it, closes it at once and fetches nothing. */
fun blocksRequest(info: SeerrMediaInfo, deleted: List<DeletedFilm>): Boolean = info.status in 4..5 && isOldRow(info, deleted)

/** Seerr's view of a film Shelf deleted, an old row ([isOldRow]) as "deleted". One under way (pending, processing) is a new request. */
fun afterDelete(info: SeerrMediaInfo?, deleted: List<DeletedFilm>): SeerrMediaInfo? =
    if (info != null && (info.status == 1 || info.status in 4..5) && isOldRow(info, deleted)) info.copy(status = 7, downloadStatus = emptyList(), serviceId = null, externalServiceId = null)
    else info

/** The library answered that it has no such title. */
internal fun notThere(e: Throwable): Boolean = e is PlexHttpException && e.code == 404
