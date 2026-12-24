package dev.shelf.tv.data

import dev.shelf.tv.plex.PlexStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioPickTest {
    private fun audio(id: Long, codec: String, channels: Int, lang: String? = "eng", title: String? = null) =
        PlexStream(id = id, streamType = 2, codec = codec, languageCode = lang, channels = channels, title = title)

    private val trueHd = audio(19092, "truehd", 8)
    private val ac3 = audio(19093, "ac3", 6)

    @Test fun encodesAndParsesEveryField() {
        val pick = AudioPick.of(audio(5, "truehd", 8, "eng", "Full"))
        assertEquals(AudioPick(5, "eng", "truehd", 8, "Full"), AudioPick.parse(pick.encode()))
    }

    @Test fun missingFieldsStayNull() {
        val pick = AudioPick(7, null, null, null, null)
        assertEquals(pick, AudioPick.parse(pick.encode()))
        assertEquals(pick, AudioPick.parse("7"))
    }

    @Test fun aTabInATitleCannotShiftTheFields() {
        val pick = AudioPick.parse(AudioPick(1, "eng", "ac3", 6, "a\tb").encode())
        assertEquals("a b", pick?.title)
        assertEquals(6, pick?.channels)
    }

    @Test fun nothingOrJunkParsesToNull() {
        assertNull(AudioPick.parse(null))
        assertNull(AudioPick.parse(""))
        assertNull(AudioPick.parse("eng\t"))
        assertNull(AudioPick.parse("x\teng\tac3\t6\t"))
    }

    @Test fun aMovieFindsItsExactStream() {
        val streams = listOf(ac3, trueHd)
        assertEquals(trueHd, AudioPick.of(trueHd).resolve(streams))
        assertEquals(ac3, AudioPick.of(ac3).resolve(streams))
    }

    @Test fun theExactStreamWinsOverAnotherOfTheSameKind() {
        val a = audio(1, "ac3", 6)
        val b = audio(2, "ac3", 6)
        assertEquals(b, AudioPick.of(b).resolve(listOf(a, b)))
    }

    @Test fun anEpisodeFindsTheSameKindOfTrack() {
        val pick = AudioPick.of(trueHd)
        val next = listOf(audio(30001, "ac3", 6), audio(30002, "truehd", 8), audio(30003, "truehd", 8, "fra"))
        assertEquals(30002L, pick.resolve(next)?.id)
    }

    @Test fun theKindsTitleBreaksATie() {
        val pick = AudioPick.of(audio(1, "ac3", 2, "eng", "Commentary"))
        val next = listOf(audio(10, "ac3", 2), audio(11, "ac3", 2, "eng", "Commentary"))
        assertEquals(11L, pick.resolve(next)?.id)
    }

    @Test fun anIdAloneIsNoMatch() {
        // Jellyfin's ids are places in the file: the next episode's stream 2 can be another language.
        val pick = AudioPick.of(audio(2, "ac3", 6))
        assertEquals(3L, pick.resolve(listOf(audio(1, "ac3", 6, "fra"), audio(2, "ac3", 6, "deu"), audio(3, "ac3", 6)))?.id)
        assertNull(pick.resolve(listOf(audio(2, "ac3", 6, "deu"))))
    }

    @Test fun noMatchOrAnIncompleteKindResolvesToNull() {
        assertNull(AudioPick.of(trueHd).resolve(listOf(ac3)))
        assertNull(AudioPick.of(trueHd).resolve(listOf(audio(9, "truehd", 6)))) // other channel count
        assertNull(AudioPick(99, null, "truehd", 8, null).resolve(listOf(trueHd))) // no language: not the same kind
    }

    @Test fun onlyAudioStreamsMatch() {
        val sub = PlexStream(id = 19092, streamType = 3, codec = "srt", languageCode = "eng")
        assertNull(AudioPick.of(trueHd).resolve(listOf(sub)))
    }
}
