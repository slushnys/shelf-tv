package dev.shelf.tv.ui

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectStreamTest {
    // ---------- offsets ----------

    @Test fun theStreamCountsFromWholeSecondsOfTheStart() {
        assertEquals(90_000L, directStreamBaseOffsetMs(90_999, keepsTimestamps = false))
        assertEquals(0L, directStreamBaseOffsetMs(999, keepsTimestamps = false))
        assertEquals(3_600_000L, directStreamBaseOffsetMs(3_600_000, keepsTimestamps = false))
        assertEquals(0L, directStreamBaseOffsetMs(90_999, keepsTimestamps = true)) // copyts=1: the file's own timestamps
    }

    @Test fun titlePositionIsTheTargetWhileASessionLoadsElseOffsetPlusPlayerPosition() {
        assertEquals(125_000L, titlePositionMs(125_000, 90_000, 4_000))
        assertEquals(94_000L, titlePositionMs(null, 90_000, 4_000))
        assertEquals(90_000L, titlePositionMs(null, 90_000, -5)) // a player that has not started reads negative
        assertEquals(4_000L, titlePositionMs(null, 0, 4_000))
    }

    @Test fun aSeekMapsToAnOffsetAndBackToTheSamePosition() {
        // seek to 1:30:00.700 -> session at offset 5400 s; the player then reports its own position from 0
        val target = 5_400_700L
        val base = directStreamBaseOffsetMs(target, false)
        assertEquals(5_400_000L, base)
        // the player is 700 ms short of the target when it starts: the title reads a little before the target, never after
        assertEquals(5_400_000L, titlePositionMs(null, base, 0))
        assertTrue(titlePositionMs(null, base, 0) <= target)
    }

    // ---------- decision reuse ----------

    private fun params(offset: String, session: String, audio: String? = null, sub: String? = null) = buildList {
        add("path" to "/library/metadata/1")
        add("offset" to offset)
        audio?.let { add("audioStreamID" to it) }
        sub?.let { add("subtitleStreamID" to it) }
        add("session" to session)
        add("X-Plex-Session-Identifier" to session)
        add("X-Plex-Platform" to "Generic")
    }

    @Test fun aSeekKeepsTheDecisionKeyButAChoiceChangesIt() {
        val first = decisionKey(params("90", "s1", "5"))
        assertEquals(first, decisionKey(params("3600", "s2", "5")))
        assertNotEquals(first, decisionKey(params("90", "s1", "6"))) // another audio stream
        assertNotEquals(first, decisionKey(params("90", "s1", "5", sub = "9"))) // a subtitle
        assertFalse("session" in first || "offset" in first)
    }

    // ---------- embedded subtitles ----------

    private val engEmbedded = PlexStream(id = 10, streamType = 3, codec = "srt", languageCode = "eng", selected = true)
    private val engForced = PlexStream(id = 11, streamType = 3, codec = "srt", languageCode = "eng", forced = true)
    private val rusPgs = PlexStream(id = 12, streamType = 3, codec = "pgs", languageCode = "rus")
    private val fraVob = PlexStream(id = 13, streamType = 3, codec = "dvdsub", languageCode = "fra")
    private val deuSidecar = PlexStream(id = 14, streamType = 3, codec = "srt", languageCode = "deu", key = "/library/streams/14")
    private val audio = PlexStream(id = 1, streamType = 2, codec = "aac")
    private val part = PlexPart(streams = listOf(audio, engEmbedded, engForced, rusPgs, fraVob, deuSidecar))

    @Test fun embeddedSubtitlesAreTheRenderableStreamsWithoutAFile() {
        assertEquals(listOf(10L, 11L, 12L), embeddedSubtitles(part).map { it.id })
        assertTrue(embeddedSubtitles(null).isEmpty())
        assertTrue(isRenderableSubtitleCodec("PGS") && isRenderableSubtitleCodec("ass") && !isRenderableSubtitleCodec("dvdsub") && !isRenderableSubtitleCodec(null))
    }

    @Test fun theStartingSubtitleFollowsTheSavedChoice() {
        assertEquals(10L, startEmbeddedSubtitle(part, "en" to "en")?.id) // the selected one of the language, not the forced one
        assertEquals(12L, startEmbeddedSubtitle(part, null to "ru")?.id)
        assertNull(startEmbeddedSubtitle(part, "en" to "off"))
        assertNull(startEmbeddedSubtitle(part, "en" to null))
        assertNull(startEmbeddedSubtitle(part, "en" to "de")) // a sidecar file of that language plays by itself
        assertNull(startEmbeddedSubtitle(part, "en" to "fr")) // VobSub has no renderer
        assertNull(startEmbeddedSubtitle(part, "en" to "ja")) // none of it
    }

    @Test fun withoutASavedChoicePlexsSelectedStreamDecides() {
        assertEquals(10L, startEmbeddedSubtitle(part, null)?.id)
        val none = PlexPart(streams = listOf(audio, engEmbedded.copy(selected = false), rusPgs))
        assertNull(startEmbeddedSubtitle(none, null))
        assertNull(startEmbeddedSubtitle(PlexPart(streams = listOf(audio)), "en" to "en"))
        assertNull(startEmbeddedSubtitle(null, null))
    }

    @Test fun aForcedStreamIsTheLastChoiceOfALanguage() {
        val p = PlexPart(streams = listOf(engForced, engEmbedded.copy(selected = false, id = 20)))
        assertEquals(20L, startEmbeddedSubtitle(p, null to "en")?.id)
        assertEquals(11L, startEmbeddedSubtitle(PlexPart(streams = listOf(engForced)), null to "en")?.id)
    }

    @Test fun sidecarFormatsAreToldByTheirId() {
        assertTrue(isSidecarFormat(Format.Builder().setId(SIDECAR_ID_PREFIX + 14).build()))
        assertFalse(isSidecarFormat(Format.Builder().setId("3").build()))
        assertFalse(isSidecarFormat(Format.Builder().build()))
    }

    // ---------- surround ----------

    private fun audioFormat(mime: String, ch: Int) = Format.Builder().setSampleMimeType(mime).setChannelCount(ch).build()

    @Test fun multichannelAudioThatIsDecodedToPcmIsTheDownmixCase() {
        assertTrue(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_AAC, 6)))
        assertTrue(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_AAC, 8)))
        assertTrue(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_OPUS, 6)))
        assertTrue(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_FLAC, 6)))
        assertFalse(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_AAC, 2))) // stereo AAC stays plain direct play
        assertFalse(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_E_AC3, 6))) // passthrough
        assertFalse(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_AC3, 6)))
        assertFalse(decodesToMultichannelPcm(audioFormat(MimeTypes.AUDIO_TRUEHD, 8)))
        assertFalse(decodesToMultichannelPcm(Format.Builder().build()))
    }
}
