package dev.shelf.tv.ui

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.server.ServerKind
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
        assertTrue(isSidecarFormat(Format.Builder().setId("1:" + SIDECAR_ID_PREFIX + 14).build())) // as the player lists it, merged
        assertEquals(14L, sidecarStreamId(Format.Builder().setId("2:" + SIDECAR_ID_PREFIX + 14).build()))
        assertFalse(isSidecarFormat(Format.Builder().setId("3").build()))
        assertFalse(isSidecarFormat(Format.Builder().setId("0:3").build()))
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

    // ---------- start failures ----------

    @Test fun aRefusalIsA4xxExceptTheOnesThatAskForAnotherTry() {
        for (c in listOf(400, 401, 403, 404, 410, 499)) assertTrue("$c", isRefusalStatus(c))
        for (c in listOf(408, 429, 500, 502, 503, 200, 301)) assertFalse("$c", isRefusalStatus(c))
        assertFalse(isRefusalStatus(null))
    }

    @Test fun onlyNetworkBlipsAreRetried() {
        val badStatus = 2004 // ERROR_CODE_IO_BAD_HTTP_STATUS
        assertFalse(isRetryableNetworkError(badStatus, 400)) // the log of 2026-12-21: 400 on every retry
        assertFalse(isRetryableNetworkError(badStatus, 404))
        assertTrue(isRetryableNetworkError(badStatus, 503))
        assertTrue(isRetryableNetworkError(badStatus, 408))
        assertTrue(isRetryableNetworkError(2001, null)) // network connection failed
        assertTrue(isRetryableNetworkError(2002, null)) // timeout
        assertFalse(isRetryableNetworkError(4001, null)) // not an IO error at all
        assertFalse(isRetryableNetworkError(3001, null))
    }

    @Test fun aRefusedStartIsStartedAgainOnceThenDirectPlayedThenFallsBackToTheServer() {
        assertEquals(StartFailureStep.FRESH_SESSION, startFailureStep(400, freshTried = false, canDirectPlay = true, triesLeft = true))
        assertEquals(StartFailureStep.FRESH_SESSION, startFailureStep(400, freshTried = false, canDirectPlay = false, triesLeft = true))
        assertEquals(StartFailureStep.DIRECT_PLAY, startFailureStep(400, freshTried = true, canDirectPlay = true, triesLeft = true))
        assertEquals(StartFailureStep.SERVER_FALLBACK, startFailureStep(400, freshTried = true, canDirectPlay = false, triesLeft = true))
    }

    @Test fun otherStartFailuresKeepTheServerFallback() {
        for (fresh in listOf(false, true)) for (direct in listOf(false, true)) {
            for (status in listOf(500, 503, 429)) {
                assertEquals(StartFailureStep.RETRY, startFailureStep(status, fresh, direct, triesLeft = true)) // a moment's trouble costs nothing
                assertEquals(StartFailureStep.SERVER_FALLBACK, startFailureStep(status, fresh, direct, triesLeft = false))
            }
        }
    }

    @Test fun onlyTheTrackPickedIsSavedOnTheServer() {
        val audio = androidx.media3.common.C.TRACK_TYPE_AUDIO
        val text = androidx.media3.common.C.TRACK_TYPE_TEXT
        // TrueHD converted by the server, Subtitles Off picked: nothing is said of the audio (it was the Commentary once).
        assertEquals(StreamsToSave(null, 0), streamsToSave(text, converting = true, audio = 13, subtitle = 0))
        assertEquals(StreamsToSave(null, 21), streamsToSave(text, converting = false, audio = 12, subtitle = 21))
        assertEquals(StreamsToSave(12, null), streamsToSave(audio, converting = false, audio = 12, subtitle = 21))
        assertNull(streamsToSave(audio, converting = true, audio = 13, subtitle = 21))
        assertNull(streamsToSave(text, converting = false, audio = 12, subtitle = null)) // a track the server does not list
        assertNull(streamsToSave(audio, converting = false, audio = null, subtitle = 0))
    }

    private fun audio(id: Long, codec: String, ch: Int, lang: String = "eng", selected: Boolean = false) =
        PlexStream(id = id, streamType = 2, codec = codec, languageCode = lang, channels = ch, selected = selected)

    private val dune = PlexPart(streams = listOf(
        audio(19092, "truehd", 8, selected = true), // the saved pick: not playable here
        audio(19093, "ac3", 6),
        audio(19094, "ac3", 2),
        audio(19095, "ac3", 6, lang = "rus"),
        PlexStream(id = 20000, streamType = 3, codec = "srt", languageCode = "eng"),
    ))

    @Test fun theBestDirectPlayAudioIsTheSameLanguageWithMostChannels() {
        val playable = setOf(19093L, 19094L, 19095L)
        assertEquals(19093L, bestPlayableAudio(dune, playable, dune.streams[0])?.id) // TrueHD pick -> AC3 5.1, not stereo, not Russian
        assertEquals(19095L, bestPlayableAudio(dune, playable, dune.streams[3])?.id)
    }

    @Test fun theBestDirectPlayAudioNeedsAPlayableTrackOfTheLanguage() {
        assertNull(bestPlayableAudio(dune, setOf(19095L), dune.streams[0])) // only Russian plays
        assertNull(bestPlayableAudio(dune, emptySet(), dune.streams[0]))
        assertNull(bestPlayableAudio(dune, null, dune.streams[0])) // direct play's tracks not seen yet
        assertNull(bestPlayableAudio(null, setOf(1L), null))
        assertNull(bestPlayableAudio(dune, setOf(20000L), null)) // a subtitle stream is no audio
    }

    @Test fun equalChannelsPreferTheSelectedStreamThenTheFilesOrder() {
        val part = PlexPart(streams = listOf(audio(1, "ac3", 6), audio(2, "eac3", 6, selected = true), audio(3, "ac3", 6)))
        assertEquals(2L, bestPlayableAudio(part, setOf(1L, 2L, 3L), part.streams[0])?.id)
        assertEquals(1L, bestPlayableAudio(part, setOf(1L, 3L), part.streams[0])?.id)
    }

    @Test fun withoutAReferenceStreamAnyLanguageCounts() {
        assertEquals(19093L, bestPlayableAudio(dune, setOf(19093L, 19095L), null)?.id)
    }
}

class ParallelReaderTest {
    @org.junit.Test fun directPlayUrlsOnly() {
        org.junit.Assert.assertTrue(readsInParallel("/library/parts/123/456/file.mkv", "X-Plex-Token=t"))
        org.junit.Assert.assertTrue(readsInParallel("/Videos/e7f3/stream", "static=true&MediaSourceId=e7f3&ApiKey=t"))
        org.junit.Assert.assertFalse(readsInParallel("/Videos/e7f3/stream", "MediaSourceId=e7f3"))
        org.junit.Assert.assertFalse(readsInParallel("/Videos/e7f3/stream.mkv", "Static=false&AudioCodec=eac3"))
        org.junit.Assert.assertFalse(readsInParallel("/video/:/transcode/universal/start.mkv", "session=s"))
        org.junit.Assert.assertFalse(readsInParallel(null, null))
    }

    @Test fun directStreamRequestOfEitherServer() {
        assertTrue(isDirectStreamPath("/video/:/transcode/universal/start.mkv"))
        assertTrue(isDirectStreamPath("/Videos/0123456789abcdef0123456789abcdef/stream.mkv"))
        assertFalse(isDirectStreamPath("/Videos/e7f3/stream"))
        assertFalse(isDirectStreamPath("/library/parts/1/file.mkv"))
        assertFalse(isDirectStreamPath(null))
    }

    // ---------- what plays, and who sends it ----------

    @Test fun theBadgeSaysWhoConvertsAndToWhat() {
        assertEquals("Direct play", playModeBadge("direct", ServerKind.JELLYFIN, null, null))
        assertEquals("Audio converted by Plex, E-AC3 7.1", playModeBadge("directstream", ServerKind.PLEX, MimeTypes.AUDIO_E_AC3, 8))
        assertEquals("Audio converted by Jellyfin, E-AC3 5.1", playModeBadge("directstream", ServerKind.JELLYFIN, MimeTypes.AUDIO_E_AC3, 6))
        assertEquals("Audio converted by Jellyfin", playModeBadge("directstream", ServerKind.JELLYFIN, null, null)) // not known yet
        assertEquals("Converted by Plex", playModeBadge("transcode", ServerKind.PLEX, MimeTypes.AUDIO_AAC, 2))
    }

    @Test fun aConvertedRowSaysWhatItBecomes() {
        assertEquals("Plex, E-AC3 7.1", expectedConversion(ServerKind.PLEX, 8))
        assertEquals("Jellyfin, E-AC3 5.1", expectedConversion(ServerKind.JELLYFIN, 8)) // Jellyfin's encoder stops at 5.1
        assertEquals("Jellyfin, E-AC3 5.1", expectedConversion(ServerKind.JELLYFIN, 6))
        assertEquals("Plex, E-AC3 Stereo", expectedConversion(ServerKind.PLEX, 2))
        assertEquals("Plex, E-AC3", expectedConversion(ServerKind.PLEX, null))
        assertEquals("Plex, AC3 5.1", conversionText(ServerKind.PLEX, convertedCodecName(MimeTypes.AUDIO_AC3), 6))
        assertEquals("Jellyfin direct play", playSourceText(ServerKind.JELLYFIN, "direct"))
        assertEquals("Plex direct stream", playSourceText(ServerKind.PLEX, "directstream"))
        assertEquals("Plex transcode", playSourceText(ServerKind.PLEX, "transcode"))
    }

    @Test fun theCopiedVideoIsTheFilesOwn() {
        assertTrue(copiedVideo("hevc", dolbyVision = true, MimeTypes.VIDEO_DOLBY_VISION))
        assertFalse(copiedVideo("hevc", dolbyVision = true, MimeTypes.VIDEO_H265)) // Dolby Vision lost
        assertTrue(copiedVideo("hevc", dolbyVision = false, MimeTypes.VIDEO_H265))
        assertFalse(copiedVideo("hevc", dolbyVision = false, MimeTypes.VIDEO_H264)) // converted
        assertTrue(copiedVideo("h264", dolbyVision = false, MimeTypes.VIDEO_H264))
        assertTrue(copiedVideo("vc1", dolbyVision = false, MimeTypes.VIDEO_H264)) // unknown: not judged
    }
}
