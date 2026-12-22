package dev.shelf.tv.plex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TOKEN = "SECRET-TOKEN-123"

class PlexClientTest {
    private val plex = PlexClient("client-1")
    private val server = PlexServer("srv", "Home", "http://plex.lan:32400", TOKEN)
    private val item = PlexItem(ratingKey = "4242")

    private fun params(
        audio: Long? = null,
        hook: String = "",
        subtitle: Long? = null,
        offsetMs: Long = 90_500,
    ) = plex.directStreamParams(item, offsetMs, "sess-1", audio, hook, subtitle)

    private fun asMap(p: List<Pair<String, String>>) = p.toMap()

    // ---------- direct stream parameters ----------

    @Test fun directStreamOfAnotherCopy() {
        assertEquals("0", asMap(params())["mediaIndex"])
        assertEquals("2", asMap(plex.directStreamParams(item, 0, "sess-1", null, "", null, mediaIndex = 2))["mediaIndex"])
    }

    @Test fun directStreamDefaults() {
        val p = asMap(params())
        assertEquals("http", p["protocol"])
        assertEquals("0", p["directPlay"])
        assertEquals("1", p["directStream"])
        assertEquals("0", p["directStreamAudio"])
        assertEquals("0", p["copyts"])
        assertEquals("none", p["subtitles"])
        assertEquals("Generic", p["X-Plex-Platform"])
        assertEquals("/library/metadata/4242", p["path"])
        assertEquals("90", p["offset"]) // whole seconds
        assertEquals("sess-1", p["session"])
        assertEquals("sess-1", p["X-Plex-Session-Identifier"])
        assertEquals("client-1", p["X-Plex-Client-Identifier"])
        assertFalse("audioStreamID" in p)
        assertFalse("subtitleStreamID" in p)
        assertFalse("advancedSubtitles" in p)
    }

    @Test fun directStreamProfileWithoutSubtitleIsTheOneThatWasVerifiedOnTheTv() {
        assertEquals(
            "add-transcode-target(type=videoProfile&context=streaming&protocol=http&container=mkv&videoCodec=hevc,h264&audioCodec=eac3,ac3&replace=true)" +
                "+add-limitation(scope=videoAudioCodec&scopeName=eac3&type=upperBound&name=audio.channels&value=8&replace=true)" +
                "+add-limitation(scope=videoAudioCodec&scopeName=ac3&type=upperBound&name=audio.channels&value=6&replace=true)",
            asMap(params())["X-Plex-Client-Profile-Extra"],
        )
    }

    @Test fun directStreamParameterOrderIsStable() {
        val keys = params(audio = 7).map { it.first }
        assertEquals(
            listOf(
                "hasMDE", "path", "mediaIndex", "partIndex", "protocol", "directPlay", "directStream", "directStreamAudio", "fastSeek",
                "copyts", "offset", "location", "subtitles", "audioStreamID", "audioBoost", "autoAdjustQuality", "mediaBufferSize",
                "session", "X-Plex-Session-Identifier", "X-Plex-Client-Identifier", "X-Plex-Product", "X-Plex-Version", "X-Plex-Platform",
                "X-Plex-Client-Profile-Name", "X-Plex-Client-Profile-Extra",
            ),
            keys,
        )
    }

    @Test fun audioStreamIsAsked() {
        assertEquals("55", asMap(params(audio = 55))["audioStreamID"])
    }

    @Test fun paramsNeverCarryTheToken() {
        val all = params(audio = 1, subtitle = 2, hook = "X-Plex-Token=evil&foo=bar")
        assertTrue(all.none { (k, v) -> k == "X-Plex-Token" || TOKEN in v })
        assertEquals("bar", all.toMap()["foo"])
        assertNull(all.toMap()["X-Plex-Token"])
    }

    @Test fun embeddedSubtitleRequest() {
        val p = asMap(params(subtitle = 99))
        assertEquals("embedded", p["subtitles"])
        assertEquals("99", p["subtitleStreamID"])
        assertEquals("text", p["advancedSubtitles"])
        val profile = p["X-Plex-Client-Profile-Extra"]!!
        assertTrue(profile, "audioCodec=eac3,ac3&subtitleCodec=srt,ass,pgs,dvbsub&replace=true)" in profile)
        assertTrue("+add-limitation(scope=videoAudioCodec&scopeName=eac3" in profile)
    }

    // ---------- the debug.shelf.ds hook ----------

    @Test fun hookReplacesAddsAndRemoves() {
        val p = asMap(params(hook = "maxVideoBitrate=200000&directStreamAudio=1&fastSeek=&X-Plex-Client-Profile-Name=Chrome"))
        assertEquals("200000", p["maxVideoBitrate"])
        assertEquals("1", p["directStreamAudio"])
        assertFalse("fastSeek" in p)
        assertEquals("Chrome", p["X-Plex-Client-Profile-Name"])
    }

    @Test fun hookKeepsTheOrderOfReplacedParameters() {
        val keys = params(hook = "copyts=1").map { it.first }
        assertEquals(keys.indexOf("copyts"), keys.indexOf("fastSeek") + 1)
    }

    @Test fun hookCanTurnTheSubtitleRequestIntoBurnInOrRemoveIt() {
        val burn = asMap(params(subtitle = 3, hook = "subtitles=burn"))
        assertEquals("burn", burn["subtitles"])
        assertEquals("3", burn["subtitleStreamID"])
        val gone = asMap(params(subtitle = 3, hook = "subtitleStreamID=&advancedSubtitles="))
        assertFalse("subtitleStreamID" in gone)
        assertFalse("advancedSubtitles" in gone)
    }

    @Test fun hookReplacesTheSubtitleCodecsOfTheProfile() {
        val profile = asMap(params(subtitle = 3, hook = "subtitleCodec=srt"))["X-Plex-Client-Profile-Extra"]!!
        assertTrue("&subtitleCodec=srt&replace=true)" in profile)
        val none = asMap(params(subtitle = 3, hook = "subtitleCodec="))["X-Plex-Client-Profile-Extra"]!!
        assertFalse("subtitleCodec" in none)
        // never sent as a parameter of its own
        assertFalse("subtitleCodec" in asMap(params(subtitle = 3, hook = "subtitleCodec=srt")))
    }

    @Test fun hookIgnoresBlankPairsAndTrimsValues() {
        assertEquals(listOf("a" to "1", "b" to ""), parseParamOverrides(" a = 1 && =x&b"))
        assertEquals(emptyList<Pair<String, String>>(), parseParamOverrides(""))
        assertEquals(listOf("a" to "1"), parseParamOverrides("X-Plex-Token=abc&a=1"))
    }

    // ---------- direct stream URL ----------

    @Test fun directStreamUrlEncodesEveryValueAndEndsWithTheToken() {
        val url = plex.directStreamUrl(server, "start.mkv", params(audio = 7))
        assertTrue(url.startsWith("http://plex.lan:32400/video/:/transcode/universal/start.mkv?hasMDE=1&path=%2Flibrary%2Fmetadata%2F4242&"))
        assertTrue(url.endsWith("&X-Plex-Token=$TOKEN"))
        assertEquals(1, Regex("X-Plex-Token").findAll(url).count())
        // the profile's own '(' ')' '&' '=' '+' ',' are encoded, so it stays one parameter
        val profile = url.substringAfter("X-Plex-Client-Profile-Extra=").substringBefore("&X-Plex-Token")
        assertFalse("&" in profile || "(" in profile || "=" in profile || "+" in profile.replace("%2B", ""))
        assertTrue("%28type%3DvideoProfile" in profile)
    }

    @Test fun decisionUrlSharesTheParameters() {
        val p = params()
        val d = plex.directStreamUrl(server, "decision", p)
        val s = plex.directStreamUrl(server, "start.mkv", p)
        assertEquals(d.substringAfter('?'), s.substringAfter('?'))
        assertTrue("/decision?" in d)
    }

    // ---------- HLS transcode ----------

    private val fourK = PlexItem(ratingKey = "4242", media = listOf(PlexMedia(videoResolution = "4k", width = 3840, height = 2160)))
    private val hd = PlexItem(ratingKey = "4242", media = listOf(PlexMedia(videoResolution = "1080", width = 1920, height = 1080)))

    private val hls1080 = "http://plex.lan:32400/video/:/transcode/universal/start.m3u8" +
        "?path=%2Flibrary%2Fmetadata%2F4242&mediaIndex=0&partIndex=0&protocol=hls&fastSeek=1&directPlay=0&directStream=1" +
        "&directStreamAudio=1&videoQuality=100&maxVideoBitrate=40000&subtitles=auto&offset=90&session=S1&X-Plex-Session-Identifier=S1" +
        "&X-Plex-Client-Identifier=client-1&X-Plex-Product=Shelf&X-Plex-Platform=Android&X-Plex-Version=1.0&X-Plex-Token=$TOKEN"

    @Test fun hls1080pSettingIsTodaysRequestForA4kSource() {
        assertEquals(hls1080, plex.transcodeUrl(server, fourK, 90_500, "S1", upTo4k = false))
        assertEquals(hls1080, plex.transcodeUrl(server, fourK, 90_500, "S1")) // the default is the 1080p request
    }

    @Test fun hlsUpTo4kLeavesA1080pSourceUnchanged() {
        assertEquals(hls1080, plex.transcodeUrl(server, hd, 90_500, "S1", upTo4k = true))
        assertEquals(hls1080, plex.transcodeUrl(server, PlexItem(ratingKey = "4242"), 90_500, "S1", upTo4k = true)) // no media info at all
    }

    @Test fun hlsUpTo4kAsksFor2160pAndAcceptsHevcForA4kSource() {
        val url = plex.transcodeUrl(server, fourK, 90_500, "S1", upTo4k = true)
        assertTrue("&maxVideoBitrate=80000&videoResolution=3840x2160&subtitles=auto&" in url)
        assertFalse("maxVideoBitrate=40000" in url)
        val profile = url.substringAfter("X-Plex-Client-Profile-Extra=").substringBefore("&X-Plex-Token")
        assertEquals("append-transcode-target-codec%28type%3DvideoProfile%26context%3Dstreaming%26protocol%3Dhls%26videoCodec%3Dhevc%29", profile)
        assertTrue(url.endsWith("&X-Plex-Token=$TOKEN"))
        // everything else is as before
        assertEquals(
            hls1080.replace("maxVideoBitrate=40000", "maxVideoBitrate=80000&videoResolution=3840x2160")
                .replace("&X-Plex-Token=", "&X-Plex-Client-Profile-Extra=$profile&X-Plex-Token="),
            url,
        )
    }

    @Test fun above1080pFollowsLabelOrSize() {
        assertTrue(PlexMedia(videoResolution = "4k").above1080p)
        assertTrue(PlexMedia(height = 2160).above1080p)
        assertTrue(PlexMedia(width = 3840).above1080p)
        assertFalse(PlexMedia(videoResolution = "1080", width = 1920, height = 1080).above1080p)
        assertFalse(PlexMedia(height = 1088).above1080p)
        assertFalse(PlexMedia().above1080p)
    }

    @Test fun uriEncodeMatchesAndroidsUriEncode() {
        assertEquals("%2Flibrary%2Fmetadata%2F1", uriEncode("/library/metadata/1"))
        assertEquals("a-b_c.d~e!f'g(h)i*j", uriEncode("a-b_c.d~e!f'g(h)i*j"))
        assertEquals("a%20b%26c%3Dd%2Be%2Cf", uriEncode("a b&c=d+e,f"))
        assertEquals("%C3%A4%E2%82%AC", uriEncode("ä€"))
    }

    // ---------- recently added ----------

    @Test fun recentlyAddedPaths() {
        val show = PlexSection(key = "2", type = "show", title = "TV")
        assertEquals(
            "/library/sections/2/all?type=2&sort=episode.addedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=24",
            plex.recentlyAddedPath(show, 24, byNewestEpisode = true),
        )
        assertEquals(
            "/library/sections/2/all?sort=addedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=24",
            plex.recentlyAddedPath(show, 24, byNewestEpisode = false),
        )
    }
}
