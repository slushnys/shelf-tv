package dev.shelf.tv.ui

import dev.shelf.tv.plex.PlexGuid
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.seerr.SeerrException
import dev.shelf.tv.seerr.SeerrMediaInfo
import dev.shelf.tv.seerr.SeerrRequestInfo
import dev.shelf.tv.seerr.SeerrService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DeleteRulesTest {
    private val own = PlexServer("own", "Own", "http://o", "t", owned = true)
    private val film = PlexItem(ratingKey = "7", type = "movie", title = "Heat", year = 1995, guid = "plex://movie/h", guids = listOf(PlexGuid("imdb://tt1"), PlexGuid("tmdb://949")))
    private val row = SeerrMediaInfo(id = 31, tmdbId = 949, mediaType = "movie", status = 5, serviceId = 0, externalServiceId = 12)
    private fun radarr(id: Int, default: Boolean = false, k4: Boolean = false) = SeerrService(id, is4k = k4, isDefault = default)

    @Test fun onlyFilmsOfTheUsersOwnLibraryAreOffered() {
        assertTrue(mayDelete(film, own, "own", signedIn = true))
        for (type in listOf("show", "season", "episode", "clip")) assertFalse(type, mayDelete(film.copy(type = type), own, "own", signedIn = true))
        assertFalse("not in a library", mayDelete(film.copy(ratingKey = "pd:h"), own, "own", signedIn = true))
        assertFalse("another person's server", mayDelete(film, own.copy(owned = false), "own", signedIn = true))
        assertFalse("a stand-in for the user's own", mayDelete(film, own, "saved", signedIn = true))
        assertFalse(mayDelete(film, own, "own", signedIn = false))
        assertFalse(mayDelete(film, null, "own", signedIn = true))
    }

    @Test fun theFilmIsItsOneTmdbNumber() {
        assertEquals(949, filmTmdb(film))
        assertEquals("the same twice is one", 949, filmTmdb(film.copy(guids = film.guids + PlexGuid("tmdb://949"))))
        assertNull(filmTmdb(film.copy(guids = listOf(PlexGuid("imdb://tt1")))))
        assertNull("two are none", filmTmdb(film.copy(guids = film.guids + PlexGuid("tmdb://950"))))
        assertNull(filmTmdb(film.copy(guids = film.guids + PlexGuid("tmdb://x"))))
    }

    @Test fun onlyThatFilmsRowOnTheRadarrSeerrAsks() {
        val default = listOf(radarr(0, default = true))
        assertEquals(DeleteTarget.Row(31), deleteTarget(film, 949, row, default, false))
        fun no(info: SeerrMediaInfo?, radarrs: List<SeerrService> = default) = assertTrue(deleteTarget(film, 949, info, radarrs, false) is DeleteTarget.None)
        no(null)
        no(row.copy(id = null))
        no(row.copy(tmdbId = 950))
        no(row.copy(tmdbId = null))
        no(row.copy(mediaType = "tv"))
        no(row.copy(serviceId = null))
        no(row.copy(externalServiceId = null))
        // Seerr skips the row's own server when its number is 0.
        assertEquals(DeleteTarget.None(NO_RADARR), deleteTarget(film, 949, row, listOf(radarr(0)), false))
        assertEquals("another Radarr would be asked", DeleteTarget.None(NO_RADARR), deleteTarget(film, 949, row, listOf(radarr(0), radarr(1, default = true)), false))
        assertEquals(DeleteTarget.Row(31), deleteTarget(film, 949, row.copy(serviceId = 2), listOf(radarr(0, default = true), radarr(2)), false))
        no(row.copy(serviceId = 2), listOf(radarr(0, default = true), radarr(2, k4 = true)))
        no(row, listOf(radarr(0, default = true, k4 = true)))
    }

    @Test fun aRadarrThatIsGoneIsNotHelpedByADefaultOne() {
        val lost = DeleteTarget.None(lostRadarrLine(film))
        assertEquals(lost, deleteTarget(film, 949, row.copy(serviceId = 2), listOf(radarr(0, default = true)), false))
        assertEquals(lost, deleteTarget(film, 949, row.copy(serviceId = 2), listOf(radarr(0, default = true), radarr(2, k4 = true)), false))
        assertEquals(lost, deleteTarget(film, 949, row, listOf(radarr(1, default = true)), false))
        assertFalse(lostRadarrLine(film).contains("Default Server"))
    }

    @Test fun theRowNamesTheTitleOnScreen() {
        val radarrs = listOf(radarr(0, default = true))
        val other = DeleteTarget.None(otherCopyLine(film))
        assertEquals(DeleteTarget.Row(31), deleteTarget(film, 949, row.copy(ratingKey = "7", jellyfinMediaId = "zz"), radarrs, jellyfin = false))
        assertEquals(other, deleteTarget(film, 949, row.copy(ratingKey = "8"), radarrs, jellyfin = false))
        val onJf = film.copy(ratingKey = "jf:0a1b2c")
        assertEquals("the Plex number says nothing of Jellyfin's", DeleteTarget.Row(31), deleteTarget(onJf, 949, row.copy(ratingKey = "8"), radarrs, jellyfin = true))
        assertEquals(DeleteTarget.Row(31), deleteTarget(onJf, 949, row.copy(jellyfinMediaId = "0A1B-2C"), radarrs, jellyfin = true))
        assertEquals(other, deleteTarget(onJf, 949, row.copy(jellyfinMediaId = "ffff"), radarrs, jellyfin = true))
    }

    @Test fun theQuestionNamesTheFilmAndWhatStays() {
        val start = "Delete Heat (1995)? Radarr deletes the film's file, and it cannot be brought back. "
        assertEquals(start + "It is not marked as watched.", deleteQuestion(film))
        assertEquals(start + "You have not watched it to the end, and your place in it is lost.", deleteQuestion(film.copy(viewOffset = 5)))
        assertEquals(start + "You have watched it, and your Plex account keeps that.", deleteQuestion(film.copy(viewCount = 1)))
        assertEquals("watched, and begun again", start + "You have watched it, and your Plex account keeps that.", deleteQuestion(film.copy(viewCount = 1, viewOffset = 5)))
    }

    @Test fun deletedIsSaidOnlyWhenItIsKnown() {
        val said = { e: Throwable, gone: Boolean? -> unconfirmedLine(film, "nas", e, gone) }
        assertEquals("Heat (1995) was deleted", said(IOException(), true))
        for (e in listOf(IOException("x"), SeerrException(500, "Request failed with status code 502"), SeerrException(404, null))) for (gone in listOf(false, null)) {
            assertFalse(said(e, gone).contains("was deleted") && !said(e, gone).contains("not known"))
            assertFalse("no codes on screen", Regex("\\d{3}(?!\\d)").containsMatchIn(said(e, gone).replace("1995", "")))
        }
        assertEquals("a file that is there says nothing yet", "Seerr at nas did not answer. " + openLine(film), said(IOException(), false))
        assertEquals("Seerr at nas had trouble with Radarr. " + openLine(film), said(SeerrException(500, "timeout of 10000ms exceeded"), null))
        assertEquals("Seerr at nas no longer has Heat (1995). The film is still there.", said(SeerrException(404, null), false))
        assertEquals(NO_RADARR, deleteRefusal(film, "nas", SeerrException(409, "No Radarr server configured to delete media files")))
        assertTrue(deleteRefusal(film, "nas", SeerrException(403, null))!!.contains("right to manage requests"))
        assertNull(deleteRefusal(film, "nas", SeerrException(500, null)))
        assertNull(deleteRefusal(film, "nas", IOException()))
    }

    @Test fun aDeletedFilmIsKnownByItsKeyOrIdsNeverByItsName() {
        val gone = listOf(DeletedFilm("own", "7", 949, "plex://movie/h"))
        assertTrue(deletedAs(gone, own, PlexItem(ratingKey = "7", type = "movie")) != null)
        assertTrue("on the Jellyfin beside it", deletedAs(gone, own.copy(id = "jf:1"), PlexItem(ratingKey = "jf:x", type = "movie", guids = film.guids)) != null)
        assertTrue(deletedAs(gone, own.copy(id = "two"), film.copy(ratingKey = "99", guids = emptyList())) != null)
        assertNull("another person's copy", deletedAs(gone, own.copy(id = "two", owned = false), film.copy(ratingKey = "99")))
        assertNull(deletedAs(gone, own, PlexItem(ratingKey = "8", type = "movie", title = "Heat", year = 1995)))
        assertNull("a key another server gave", deletedAs(gone, own.copy(id = "two"), PlexItem(ratingKey = "7", type = "movie")))
        assertNull(deletedAs(gone, own, PlexItem(ratingKey = "7", type = "show")))
    }

    @Test fun aDeletedFilmCanBeAskedForAgain() {
        fun info(status: Int, external: Int? = null, vararg asked: Int) = SeerrMediaInfo(status = status, externalServiceId = external, requests = asked.map { SeerrRequestInfo(it) })
        fun state(i: SeerrMediaInfo, deleted: Boolean = false) = seerrState(afterDelete(i, if (deleted) listOf(DeletedFilm("own", "7", 949)) else emptyList()), moreSeasons = false)
        assertEquals(DownloadState.CanAsk, state(info(7)))
        assertEquals("the request that brought it once", DownloadState.CanAsk, state(info(7, null, 2)))
        assertEquals("Seerr's scan of a library that has not noticed", DownloadState.CanAsk, state(info(5), deleted = true))
        assertEquals("downloaded anew", DownloadState.Downloaded, state(info(5, 12), deleted = true))
        assertEquals(DownloadState.Requested, state(info(3, null, 2), deleted = true))
        assertEquals(DownloadState.Downloaded, state(info(5)))
    }

    /** Seerr gave up on Radarr, which deleted the film all the same: the row stays as it was until Seerr's next look. */
    @Test fun aRowThatNamesTheDeletedFilmIsAnOldOne() {
        val gone = listOf(DeletedFilm("own", "7", 949, service = 0, radarr = 12))
        fun row(status: Int, radarr: Int?, service: Int? = 0) = SeerrMediaInfo(status = status, serviceId = service, externalServiceId = radarr)
        fun state(i: SeerrMediaInfo) = seerrState(afterDelete(i, gone), moreSeasons = false)
        for (status in 4..5) {
            assertEquals(DownloadState.CanAsk, state(row(status, 12)))
            assertTrue(blocksRequest(row(status, 12), gone) && blocksRequest(row(status, null), gone))
            assertEquals("Radarr has it anew", false, blocksRequest(row(status, 13), gone))
            assertEquals("another Radarr", false, blocksRequest(row(status, 12, service = 1), gone))
            assertEquals(false, blocksRequest(row(status, 12), emptyList()))
        }
        assertEquals(DownloadState.Downloaded, state(row(5, 13)))
        assertEquals("set to unknown, the number still in it", DownloadState.CanAsk, state(row(1, 12)))
        for (status in 2..3) {
            assertEquals("asked for again: Radarr's new number comes later", row(status, 12), afterDelete(row(status, 12), gone))
            assertFalse(blocksRequest(row(status, 12), gone))
        }
    }
}
