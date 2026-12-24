package dev.shelf.tv.data

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.ui.SIDECAR_ID_PREFIX
import dev.shelf.tv.ui.savedSubtitle
import dev.shelf.tv.ui.startEmbeddedSubtitle
import dev.shelf.tv.ui.subtitleStreamsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitlePickTest {
    private fun sub(
        id: Long, title: String? = null, lang: String? = "eng", codec: String = "srt", forced: Boolean = false, sdh: Boolean = false, key: String? = null,
    ) = PlexStream(id = id, streamType = 3, codec = codec, languageCode = lang, title = title, forced = forced, hearingImpaired = sdh, key = key)

    private val forced = sub(10, "Forced", forced = true)
    private val full = sub(11, "Full")
    private val sdh = sub(12, "SDH", sdh = true)
    private val french = sub(13, "Full", lang = "fra")
    private val file = listOf(forced, full, sdh, french)

    @Test fun encodesAndParsesEveryField() {
        for (s in file + sub(14, null, lang = null)) assertEquals(SubtitlePick.of(s), SubtitlePick.parse(SubtitlePick.of(s).encode()))
        assertEquals("a b", SubtitlePick.parse(SubtitlePick.of(sub(1, "a\tb")).encode())?.title)
        assertNull(SubtitlePick.parse(null))
        assertNull(SubtitlePick.parse("eng\tFull"))
    }

    @Test fun theSameFileFindsTheExactStream() {
        for (s in file) assertEquals(s, SubtitlePick.of(s).resolve(file))
        // Two tracks alike in everything: the id tells them apart.
        val twins = listOf(sub(1), sub(2))
        for (s in twins) assertEquals(s, SubtitlePick.of(s).resolve(twins))
    }

    @Test fun theNextEpisodeFindsTheSameKindWhateverItsIds() {
        // Jellyfin: the ids are places in the file, and this one has its tracks in another order.
        val next = listOf(sub(10, "SDH", sdh = true), sub(11, "Full", lang = "fra"), sub(12, "Forced", forced = true), sub(13, "Full"))
        assertEquals(13L, SubtitlePick.of(full).resolve(next)?.id)
        assertEquals(12L, SubtitlePick.of(forced).resolve(next)?.id)
        assertEquals(10L, SubtitlePick.of(sdh).resolve(next)?.id)
        assertEquals(11L, SubtitlePick.of(french).resolve(next)?.id)
    }

    @Test fun titlesAloneSayForcedAndSdhToo() {
        val next = listOf(sub(20, "Forced"), sub(21, "English [SDH]"), sub(22, "Dialogue"))
        assertEquals(22L, SubtitlePick.of(full).resolve(next)?.id) // another title, but neither forced nor SDH
        assertEquals(20L, SubtitlePick.of(forced).resolve(next)?.id)
        assertEquals(21L, SubtitlePick.of(sdh).resolve(next)?.id)
    }

    @Test fun noSuchTrackLeavesItToTheLanguage() {
        assertNull(SubtitlePick.of(full).resolve(listOf(forced, sdh, french)))
        assertNull(SubtitlePick.of(full).resolve(listOf(PlexStream(id = 11, streamType = 2, languageCode = "eng", title = "Full"))))
        assertNull(SubtitlePick.of(full).resolve(emptyList()))
    }

    @Test fun offStaysOff() {
        val part = PlexPart(streams = file)
        val pick = SubtitlePick.of(full)
        assertEquals(full, savedSubtitle(part, "en" to "en", pick))
        assertNull(savedSubtitle(part, "en" to "off", pick))
        assertNull(savedSubtitle(part, "en" to null, pick))
        assertNull(savedSubtitle(part, null, pick))
        assertNull(savedSubtitle(part, "en" to "en", null))
        assertNull(startEmbeddedSubtitle(part, "en" to "off", pick))
    }

    @Test fun theDirectStreamStartsWithThePick() {
        val part = PlexPart(streams = file)
        assertEquals(sdh, startEmbeddedSubtitle(part, "en" to "en", SubtitlePick.of(sdh)))
        assertEquals(forced, startEmbeddedSubtitle(part, "en" to "en", SubtitlePick.of(forced)))
        assertEquals(full, startEmbeddedSubtitle(part, "en" to "en")) // without one: the language, as before
        // A sidecar pick plays beside the stream; an embedded one is taken although a sidecar file of the language exists.
        val sidecar = sub(15, "Full", key = "/library/streams/15")
        val both = PlexPart(streams = listOf(sdh, sidecar))
        assertNull(startEmbeddedSubtitle(both, "en" to "en", SubtitlePick.of(sidecar)))
        assertEquals(sdh, startEmbeddedSubtitle(both, "en" to "en", SubtitlePick.of(sdh)))
    }

    // ---------- the player's tracks as the file's streams ----------

    private fun track(id: String, lang: String, label: String? = null, mime: String = MimeTypes.APPLICATION_SUBRIP, forced: Boolean = false) =
        Format.Builder().setId(id).setLanguage(lang).setLabel(label).setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES).setCodecs(mime)
            .setSelectionFlags(if (forced) C.SELECTION_FLAG_FORCED else 0).build()

    @Test fun everyTrackIsItsOwnStream() {
        val sidecar = sub(15, "Full", key = "/library/streams/15")
        val part = PlexPart(streams = file + sidecar)
        val tracks = listOf(
            track("0:3", "en", "Forced", forced = true), track("0:4", "en", "Full"), track("0:5", "en", "SDH"), track("0:6", "fr", "Full"),
            track("1:" + SIDECAR_ID_PREFIX + 15, "en", "English (SRT External)"),
        )
        assertEquals(listOf(10L, 11L, 12L, 13L, 15L), subtitleStreamsFor(part, tracks).map { it?.id })
    }

    @Test fun tracksWithoutNamesGoByFlagCodecAndOrder() {
        val part = PlexPart(streams = listOf(sub(1, codec = "pgs"), sub(2, codec = "pgs", forced = true), sub(3), sub(4)))
        val tracks = listOf(
            track("1", "en", mime = MimeTypes.APPLICATION_PGS), track("2", "en", mime = MimeTypes.APPLICATION_PGS, forced = true),
            track("3", "en"), track("4", "en"), track("5", "en"),
        )
        assertEquals(listOf(1L, 2L, 3L, 4L, null), subtitleStreamsFor(part, tracks).map { it?.id })
    }

    @Test fun aTrackTheServerDoesNotListIsNone() {
        assertEquals(listOf(null), subtitleStreamsFor(PlexPart(streams = listOf(full)), listOf(track("1", "ja"))))
    }
}
