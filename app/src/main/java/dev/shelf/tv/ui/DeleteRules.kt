package dev.shelf.tv.ui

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
 * so the server it would ask has to be the one the film is on.
 */
fun deleteTarget(film: PlexItem, tmdb: Int, info: SeerrMediaInfo?, radarrs: List<SeerrService>): DeleteTarget {
    val name = filmName(film)
    val id = info?.id ?: return DeleteTarget.None("Seerr does not know $name, so Shelf cannot delete it.")
    if (info.tmdbId != tmdb || info.mediaType != "movie") return DeleteTarget.None("Seerr answered about another title, so nothing was deleted.")
    val on = info.serviceId
    if (on == null || info.externalServiceId == null) return DeleteTarget.None("Radarr does not have $name, so Shelf cannot delete it.")
    val fit = radarrs.filter { !it.is4k }
    val asked = if (on != 0) fit.firstOrNull { it.id == on } else fit.firstOrNull { it.isDefault }
    return if (asked?.id == on) DeleteTarget.Row(id) else DeleteTarget.None(NO_RADARR)
}

/** The film as the question and every message name it. */
fun filmName(film: PlexItem): String = film.title + (film.year?.let { " ($it)" } ?: "")

// ---------------------------------------------------------------- what the screen says

fun deleteQuestion(film: PlexItem): String = "Delete ${filmName(film)}? Radarr deletes the film's file, and it cannot be brought back. " + when {
    wasWatched(film) -> "You have watched it, and your Plex account keeps that."
    (film.viewOffset ?: 0L) > 0L -> "You have not watched it to the end, and your place in it is lost."
    else -> "It is not marked as watched."
}

fun deletedLine(film: PlexItem): String = "${filmName(film)} was deleted"

fun connectToDeleteLine(host: String): String = "Shelf deletes films through Seerr at $host. Connecting signs in there with your Plex account."

const val NO_SEERR_TO_DELETE = "Shelf deletes films through Seerr, which is not connected."

/** Seerr asks no Radarr, or not the one that has the film. */
const val NO_RADARR = "Seerr does not say which Radarr deletes this film. In Seerr open Settings, Services, Radarr and turn on Default Server. Nothing was deleted."

fun noTmdbLine(film: PlexItem): String = "${filmName(film)} has no TMDB number of its own in your library, so Seerr cannot tell which film it is. Nothing was deleted."

fun notInLibraryLine(film: PlexItem): String = "${filmName(film)} is no longer in your library."

fun noFileLine(film: PlexItem, server: String): String = "$server cannot read the file of ${filmName(film)} right now. Is its drive connected? Nothing was deleted."

fun libraryFailureLine(server: String): String = "$server did not answer. Nothing was deleted."

fun placeOwedLine(film: PlexItem, server: String): String = "$server does not know yet where you stopped in ${filmName(film)}. Nothing was deleted. Try again in a moment."

fun notRecordedLine(film: PlexItem): String = "You have watched ${filmName(film)}, but Plex online did not confirm that your account keeps that. Nothing was deleted. Try again later."

fun changedLine(film: PlexItem): String = "${filmName(film)} changed in Seerr meanwhile. Nothing was deleted. Try again."

fun stillThereLine(film: PlexItem): String = "${filmName(film)} is still in your library: there is another copy, or its file was not deleted."

/** Seerr said no, so there is nothing to find out: the words for it; null for a failure that leaves it open. */
fun deleteRefusal(film: PlexItem, host: String, e: Throwable): String? = when ((e as? SeerrException)?.code) {
    401, 403 -> "Your Plex account may not delete films in Seerr at $host. It needs the right to manage requests there. Nothing was deleted."
    409 -> NO_RADARR
    else -> null
}

/** What became of a delete that Seerr did not confirm. [gone]: the film is deleted after all; null: nobody could say. */
fun unconfirmedLine(film: PlexItem, host: String, e: Throwable, gone: Boolean?): String {
    val name = filmName(film)
    if (gone == true) return deletedLine(film)
    val what = when {
        e !is SeerrException -> "Seerr at $host did not answer."
        e.code == 404 -> "Seerr at $host no longer has $name."
        else -> "Seerr at $host could not delete $name. Check that Radarr is on."
    }
    return what + if (gone == false) " The film is still there." else " Whether $name was deleted is not known. Look in Radarr."
}

// ---------------------------------------------------------------- a deleted film the library still lists

/**
 * A film Shelf had deleted: title [key] of server [server], the film [tmdb] (and [guid], Plex's own). [at]: wall clock.
 * No name is kept.
 */
@Serializable
data class DeletedFilm(val server: String, val key: String, val tmdb: Int, val guid: String? = null, val at: Long = 0)

/**
 * The deleted film [item] of [s] is, if it is one: that very title, or the same film on another of the user's servers (the
 * same files, as a rule). Never by its name.
 */
fun deletedAs(films: List<DeletedFilm>, s: PlexServer, item: PlexItem): DeletedFilm? {
    if (films.isEmpty() || !item.isMovie) return null
    return films.firstOrNull { it.server == s.id && it.key == item.ratingKey }
        ?: if (!s.owned) null else films.firstOrNull { (it.guid != null && it.guid == item.guid) || it.tmdb == filmTmdb(item) }
}

/** Radarr deletes the file a while after it said so: until then a file that is there means nothing. */
const val DELETE_GRACE_MS = 180_000L

const val DELETED_KEPT = 200

/** Seerr's view of a film Shelf deleted: its scan of a library that still lists the film calls it available again. No Radarr has it then. */
fun afterDelete(info: SeerrMediaInfo?, deleted: Boolean): SeerrMediaInfo? =
    if (deleted && info != null && info.status in 4..5 && info.externalServiceId == null) info.copy(status = 7) else info

/** The library answered that it has no such title. */
internal fun notThere(e: Throwable): Boolean = e is PlexHttpException && e.code == 404
