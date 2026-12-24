package dev.shelf.tv.ui

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class TrackNamesTest {
    @Before fun english() = Locale.setDefault(Locale.ENGLISH)

    @Test fun languageNamesFromCodes() {
        assertEquals("English", languageName("en"))
        assertEquals("Lithuanian", languageName("lt"))
        assertEquals("zz", languageName("zz")) // a code the JVM does not know is shown as it is
        assertNull(languageName("und"))
        assertNull(languageName(C.LANGUAGE_UNDETERMINED))
        assertNull(languageName(null))
    }

    @Test fun trackNameIsTheLanguageWithTheFilesTitleInBracketsWhenItSaysMore() {
        assertEquals("English", trackName("en", null))
        assertEquals("English", trackName("en", "  "))
        assertEquals("English (Full)", trackName("en", "Full"))
        assertEquals("English (Forced)", trackName("en", "Forced"))
        assertEquals("English SDH", trackName("en", "English SDH")) // the title already names the language
        assertEquals("english", trackName("en", "english")) // the title as written
        assertEquals("Commentary", trackName(null, "Commentary"))
        assertEquals("Commentary", trackName("und", " Commentary "))
        assertNull(trackName(null, null))
    }

    @Test fun trackLabelJoinsNameCodecChannelsAndNote() {
        assertEquals("English  ·  Dolby Digital+  ·  7.1", trackLabel("English", "Dolby Digital+", 8))
        assertEquals("English  ·  AAC  ·  Stereo  ·  converted", trackLabel("English", "AAC", 2, "converted"))
        assertEquals("English  ·  5.1", trackLabel("English", null, 6))
        assertEquals("English  ·  Mono", trackLabel("English", null, 1))
        assertEquals("English", trackLabel("English", null, 4)) // no name for 4 channels
        assertEquals("English", trackLabel("English", null, Format.NO_VALUE))
    }

    @Test fun codecNames() {
        assertEquals("AAC", audioCodecName(MimeTypes.AUDIO_AAC))
        assertEquals("Dolby Digital", audioCodecName(MimeTypes.AUDIO_AC3))
        assertEquals("Dolby Digital+", audioCodecName(MimeTypes.AUDIO_E_AC3))
        assertEquals("Dolby Atmos", audioCodecName(MimeTypes.AUDIO_E_AC3_JOC))
        assertEquals("Dolby TrueHD", audioCodecName(MimeTypes.AUDIO_TRUEHD))
        assertEquals("DTS-HD", audioCodecName(MimeTypes.AUDIO_DTS_HD))
        assertNull(audioCodecName("audio/x-unknown"))
        assertNull(audioCodecName(null))
    }

    @Test fun plexCodecsMapToMimeTypes() {
        fun mime(codec: String, title: String? = null) = plexAudioMime(PlexStream(codec = codec, displayTitle = title))
        assertEquals(MimeTypes.AUDIO_AAC, mime("AAC"))
        assertEquals(MimeTypes.AUDIO_E_AC3, mime("eac3", "English (EAC3 5.1)"))
        assertEquals(MimeTypes.AUDIO_E_AC3_JOC, mime("eac3", "English (EAC3 Atmos 7.1)"))
        assertEquals(MimeTypes.AUDIO_TRUEHD, mime("truehd"))
        assertEquals(MimeTypes.AUDIO_DTS, mime("dca"))
        assertNull(mime("wma"))
    }

    @Test fun plexAudioRowsAreNamedLikeThePlayersOwn() {
        val s = PlexStream(streamType = 2, codec = "eac3", languageCode = "eng", title = "Full", channels = 8)
        assertEquals("English (Full)  ·  Dolby Digital+  ·  7.1", plexAudioLabel(s, 0))
        assertEquals("English (Full)  ·  Dolby Digital+  ·  7.1  ·  converted", plexAudioLabel(s, 0, "converted"))
        assertEquals("Track 3  ·  AAC  ·  Stereo", plexAudioLabel(PlexStream(codec = "aac", channels = 2), 2))
    }

    @Test fun plexSubtitleRowsAreNamedAsDirectPlayNamesThem() {
        // direct play: trackName(Format.language, Format.label), the file's track name being the stream's title
        assertEquals("English (Full)", plexSubtitleLabel(PlexStream(streamType = 3, languageCode = "eng", title = "Full")))
        assertEquals("English", plexSubtitleLabel(PlexStream(streamType = 3, languageCode = "eng")))
        assertEquals("Subtitles", plexSubtitleLabel(PlexStream(streamType = 3)))
        assertEquals("Commentary", plexSubtitleLabel(PlexStream(streamType = 3, title = "Commentary")))
    }

    @Test fun aTrackIsMatchedToItsPlexStream() {
        val eng51 = PlexStream(id = 1, streamType = 2, codec = "eac3", languageCode = "eng", channels = 6, displayTitle = "English (EAC3 5.1)")
        val engStereo = PlexStream(id = 2, streamType = 2, codec = "aac", languageCode = "eng", channels = 2, displayTitle = "English (AAC Stereo)")
        val rus = PlexStream(id = 3, streamType = 2, codec = "ac3", languageCode = "rus", channels = 6, displayTitle = "Russian (AC3 5.1)")
        val sub = PlexStream(id = 4, streamType = 3, codec = "srt", languageCode = "eng", displayTitle = "English (SRT)")
        val part = PlexPart(streams = listOf(eng51, engStereo, rus, sub))
        fun fmt(mime: String, lang: String, ch: Int = Format.NO_VALUE, label: String? = null) =
            Format.Builder().setSampleMimeType(mime).setLanguage(lang).setChannelCount(ch).setLabel(label).build()
        assertEquals(3L, plexStreamFor(part, 2, fmt(MimeTypes.AUDIO_AC3, "ru", 6))?.id)
        assertEquals(2L, plexStreamFor(part, 2, fmt(MimeTypes.AUDIO_AAC, "en", 2))?.id)
        assertEquals(1L, plexStreamFor(part, 2, fmt(MimeTypes.AUDIO_E_AC3, "en", 6))?.id)
        assertEquals(2L, plexStreamFor(part, 2, fmt(MimeTypes.AUDIO_AAC, "en", 2, "English (AAC Stereo)"))?.id) // by the title first
        assertEquals(4L, plexStreamFor(part, 3, fmt(MimeTypes.APPLICATION_SUBRIP, "en"))?.id)
        assertNull(plexStreamFor(part, 3, fmt(MimeTypes.APPLICATION_SUBRIP, "fr")))
    }

    @Test fun badgesOfTheVideoReallyPlaying() {
        fun f(w: Int, h: Int, trc: Int = Format.NO_VALUE) = Format.Builder().setWidth(w).setHeight(h)
            .setColorInfo(androidx.media3.common.ColorInfo.Builder().setColorTransfer(trc).build()).build()
        assertEquals(listOf("4K", "HDR10"), playingVideoBadges(f(3840, 2160, C.COLOR_TRANSFER_ST2084)))
        assertEquals(listOf("4K"), playingVideoBadges(f(3840, 1600)))
        assertEquals(listOf("HD"), playingVideoBadges(f(1920, 1080)))
        assertEquals(listOf("HD", "HLG"), playingVideoBadges(f(1280, 720, C.COLOR_TRANSFER_HLG)))
        assertEquals(listOf("SD"), playingVideoBadges(f(720, 480)))
        // Dolby Vision kept by the direct stream (its HDR10 base layer is not named beside it).
        val dv = Format.Builder().setWidth(3840).setHeight(2160).setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION)
            .setColorInfo(androidx.media3.common.ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build()).build()
        assertEquals(listOf("4K", "Dolby Vision"), playingVideoBadges(dv))
    }

    @Test fun scrubSteps() {
        val film = 2 * 3_600_000L
        val from = 3_600_000L
        fun step(repeat: Int, dir: Int, heldMs: Long) = scrubTo(from, dir, repeat, heldMs, gapMs = 50, durationMs = film) - from
        assertEquals(-10_000L, step(0, -1, 0)) // a tap
        assertEquals(5_500L, step(1, 1, 500)) // the first repeat of a held key
        assertEquals(-18_000L, step(60, -1, 3_000)) // full speed: 360 s of film a second
    }

    @Test fun clockText() {
        assertEquals("0:05", clock(5_400))
        assertEquals("12:34", clock(754_000))
        assertEquals("1:01:01", clock(3_661_000))
        assertEquals("0:00", clock(-5))
    }
}
