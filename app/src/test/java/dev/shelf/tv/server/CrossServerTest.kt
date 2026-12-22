package dev.shelf.tv.server

import dev.shelf.tv.data.AudioPick
import dev.shelf.tv.plex.PlexGuid
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMedia
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossServerTest {
    private val jfDune = PlexItem(ratingKey = "jf:e7f3", type = "movie", title = "Dune: Part Two", year = 2024,
        guids = listOf(PlexGuid("imdb://tt15239678"), PlexGuid("tmdb://693134")))
    private val plexDune = PlexItem(ratingKey = "2979", type = "movie", title = "Dune: Part Two", year = 2024,
        guids = listOf(PlexGuid("IMDB://tt15239678"), PlexGuid("tvdb://1"), PlexGuid("plex://movie/5d77")))

    // Dune's audio on Jellyfin (stream index as id) and on Plex (its own ids).
    private val jfTrueHd = PlexStream(id = 4, streamType = 2, codec = "truehd", languageCode = "eng", channels = 8, title = "TrueHD Atmos 7.1")
    private val plexStreams = listOf(
        PlexStream(id = 4, streamType = 2, codec = "ac3", languageCode = "lit", channels = 6), // the same number, another track
        PlexStream(id = 90001, streamType = 2, codec = "ac3", languageCode = "eng", channels = 6),
        PlexStream(id = 90002, streamType = 2, codec = "truehd", languageCode = "eng", channels = 8, title = "TrueHD Atmos 7.1"),
        PlexStream(id = 90003, streamType = 3, codec = "srt", languageCode = "eng", forced = false),
        PlexStream(id = 90004, streamType = 3, codec = "srt", languageCode = "eng", forced = true),
        PlexStream(id = 90005, streamType = 2, codec = "dca", languageCode = "rus", channels = 6),
    )

    @Test fun sameTitleByExternalIds() {
        assertEquals(setOf("imdb://tt15239678", "tmdb://693134"), externalIds(jfDune))
        assertTrue(sameTitle(jfDune, plexDune))
        assertFalse(sameTitle(jfDune, plexDune.copy(type = "show")))
        assertFalse(sameTitle(jfDune, plexDune.copy(guids = listOf(PlexGuid("imdb://tt0000001")))))
        assertFalse(sameTitle(jfDune.copy(guids = listOf(PlexGuid("plex://movie/5d77"))), plexDune)) // only external ids count
    }

    @Test fun candidatesAreTheSameTypeAndYear() {
        val search = listOf(plexDune, plexDune.copy(ratingKey = "1", year = 2021), plexDune.copy(ratingKey = "2", type = "show"), plexDune.copy(ratingKey = "3", year = null))
        assertEquals(listOf("2979", "3"), twinCandidates(jfDune, search).map { it.ratingKey })
    }

    @Test fun episodeBySeasonAndNumber() {
        val ep = PlexItem(ratingKey = "jf:x", type = "episode", parentIndex = 8, index = 9)
        val season = listOf(PlexItem(ratingKey = "a", type = "episode", parentIndex = 8, index = 8), PlexItem(ratingKey = "b", type = "episode", parentIndex = 8, index = 9))
        assertEquals("b", sameEpisode(ep, season)?.ratingKey)
        assertNull(sameEpisode(ep.copy(index = 10), season))
    }

    @Test fun audioMatchesByKindNeverById() {
        assertEquals(90002L, matchingStream(jfTrueHd, plexStreams)?.id)
        assertNull(matchingStream(jfTrueHd.copy(channels = 6), plexStreams))
        assertEquals(90005L, matchingStream(PlexStream(id = 2, streamType = 2, codec = "dts", languageCode = "rus", channels = 6), plexStreams)?.id)
        // The Jellyfin pick as saved (AudioPick) resolves on Plex's copy by kind as well.
        assertEquals(90002L, AudioPick.of(jfTrueHd).copy(streamId = -1).resolve(plexStreams)?.id)
    }

    @Test fun subtitleMatchesCodecFamilyAndForced() {
        assertEquals(90003L, matchingStream(PlexStream(id = 7, streamType = 3, codec = "subrip", languageCode = "en"), plexStreams)?.id)
        assertEquals(90004L, matchingStream(PlexStream(id = 8, streamType = 3, codec = "subrip", languageCode = "eng", forced = true), plexStreams)?.id)
    }

    @Test fun onlyAbove51NeedsPlex() {
        assertTrue(needsPlexForSurround(jfTrueHd))
        assertFalse(needsPlexForSurround(jfTrueHd.copy(channels = 6)))
        assertFalse(needsPlexForSurround(null))
        assertEquals("srt", sameCodecName("SubRip")); assertEquals("dts", sameCodecName("dca")); assertEquals("pgs", sameCodecName("PGSSUB"))
    }

    @Test fun safeErrorNeverQuotesAnAnswer() {
        assertEquals("HTTP 401", safeError(PlexHttpException(401, "/Users/x")))
        val decode = kotlinx.serialization.SerializationException("Unexpected JSON token at offset 9: {\"AccessToken\":\"SECRET\"}")
        assertEquals("unexpected answer", safeError(decode))
        assertEquals("ConnectException: Failed to connect to /192.168.1.50:8096", safeError(java.net.ConnectException("Failed to connect to /192.168.1.50:8096")))
        assertFalse(safeError(java.io.IOException("{\"AccessToken\":\"SECRET\"}")).contains("SECRET"))
    }

    // ---------- the copy that is the file, and the stream choice on Plex ----------

    private fun media(ms: Long?, height: Int = 2160, dv: Boolean = true, parts: Int = 1) = PlexMedia(
        videoResolution = if (height > 1088) "4k" else "1080", height = height,
        parts = List(parts) { PlexPart(duration = ms, streams = listOf(PlexStream(streamType = 1, codec = "hevc", doviPresent = dv))) },
    )

    @Test fun theTwinsCopyIsTheOneOfTheSameLength() {
        val file = media(9_960_000)
        // Another cut first, then the same file: the same file.
        assertEquals(1, twinMediaIndex(file, listOf(media(10_620_000), media(9_962_500))))
        // No copy within 5 s: none (an extended edition is not the file).
        assertNull(twinMediaIndex(file, listOf(media(9_970_000), media(9_940_000))))
        assertNull(twinMediaIndex(file, emptyList()))
        // Unknown lengths never match; a split copy (two parts) neither.
        assertNull(twinMediaIndex(media(null), listOf(media(9_960_000))))
        assertNull(twinMediaIndex(file, listOf(media(null), media(9_960_000, parts = 2))))
    }

    @Test fun ofCopiesOfTheSameLengthTheSameSizeAndDolbyVisionWin() {
        val file = media(9_960_000)
        // A 1080p copy a hair closer in length loses to the 4K one.
        assertEquals(1, twinMediaIndex(file, listOf(media(9_960_000, height = 1080, dv = false), media(9_963_000))))
        // Both 4K: Dolby Vision as the file has it.
        assertEquals(1, twinMediaIndex(file, listOf(media(9_960_000, dv = false), media(9_961_000))))
        // All else equal: the closest length.
        assertEquals(0, twinMediaIndex(file, listOf(media(9_961_000), media(9_964_000))))
        // A 1080p file takes the 1080p copy.
        assertEquals(0, twinMediaIndex(media(9_960_000, height = 1080, dv = false), listOf(media(9_960_000, height = 1080, dv = false), media(9_960_000))))
    }

    @Test fun selectionIsChangedOnlyWhereItDiffers() {
        val part = PlexPart(streams = plexStreams.map { x -> if (x.id == 90001L || x.id == 90004L) x.copy(selected = true) else x })
        val now = selectionOf(part)
        assertEquals(StreamSelection(90001, 90004), now)
        assertNull(selectionChange(now, StreamSelection(90001, null))) // no subtitle wanted: the part's is left as it is
        assertNull(selectionChange(now, StreamSelection(90001, 90004)))
        assertEquals(StreamSelection(90002, null), selectionChange(now, StreamSelection(90002, null)))
        assertEquals(StreamSelection(null, 90003), selectionChange(now, StreamSelection(90001, 90003)))
        assertEquals(StreamSelection(null, null), selectionOf(PlexPart()))
    }

    @Test fun restoreGivesBackWhatWasChanged() {
        val before = StreamSelection(90001, null)
        // The audio was changed: the audio goes back; the subtitle was not touched.
        assertEquals(StreamSelection(90001, null), selectionRestore(before, StreamSelection(90002, null)))
        // A subtitle was set where none was shown: back to none (0).
        assertEquals(StreamSelection(90001, 0), selectionRestore(before, StreamSelection(90002, 90003)))
        assertEquals(StreamSelection(null, 0), selectionRestore(before, StreamSelection(null, 90003)))
        // Set as it was: nothing to put back.
        assertNull(selectionRestore(before, StreamSelection(90001, null)))
        // With a subtitle shown before, that one comes back.
        assertEquals(StreamSelection(null, 90004), selectionRestore(StreamSelection(90001, 90004), StreamSelection(null, 90003)))
    }
}
