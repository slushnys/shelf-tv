package dev.shelf.tv.plex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamDecisionTest {
    private val plex = PlexClient("client-1")

    private fun answer(videoDecision: String = "copy", sub: String = "", code: Int = 1001, transcodeCode: Int = 1001) = """
        {"MediaContainer":{"generalDecisionCode":$code,"generalDecisionText":"Direct play not available; Conversion OK.",
         "transcodeDecisionCode":$transcodeCode,"transcodeDecisionText":"Video is copied, audio is converted",
         "Metadata":[{"Media":[{"container":"mkv","Part":[{"Stream":[
           {"streamType":1,"decision":"$videoDecision","codec":"hevc","width":3840,"height":2160,"selected":true,"id":11},
           {"streamType":2,"decision":"ignore","codec":"aac","channels":2,"id":21},
           {"streamType":2,"decision":"transcode","codec":"eac3","channels":8,"selected":true,"id":22}
           $sub
         ]}]}]}]}}
    """.trimIndent()

    @Test fun parsesCodesVideoAudioAndContainer() {
        val d = plex.parseDecision(200, answer())
        assertEquals(200, d.status)
        assertEquals(1001, d.code)
        assertEquals(1001, d.transcodeCode)
        assertEquals("copy", d.video?.decision)
        assertEquals("hevc", d.video?.codec)
        assertEquals(3840, d.video?.width)
        assertEquals(2160, d.video?.height)
        assertEquals("transcode", d.audio?.decision) // the selected one, not the first
        assertEquals("eac3", d.audio?.codec)
        assertEquals(8, d.audio?.channels)
        assertEquals("22", d.audio?.id)
        assertEquals("mkv", d.container)
        assertNull(d.subtitle)
        assertNull(d.refusal())
    }

    @Test fun summaryIsOneLineWithTheDecisionAndNoToken() {
        val line = plex.parseDecision(200, answer()).summary()
        assertEquals(
            "http=200 code=1001 \"Direct play not available; Conversion OK.\" transcode=1001 \"Video is copied, audio is converted\" " +
                "video=copy hevc 3840x2160 audio=transcode eac3 ch=8 stream=22 sub=- container=mkv",
            line,
        )
        assertFalse('\n' in line)
    }

    @Test fun parsesTheSelectedSubtitleOnly() {
        val withSelected = answer(sub = """,{"streamType":3,"decision":"copy","codec":"srt","selected":true,"id":33}""")
        val d = plex.parseDecision(200, withSelected)
        assertEquals("copy", d.subtitle?.decision)
        assertEquals("srt", d.subtitle?.codec)
        assertEquals("33", d.subtitle?.id)
        assertTrue("sub=copy srt stream=33" in d.summary())
        // a list without a selected subtitle is no subtitle: the first one is not taken for it
        val unselected = answer(sub = """,{"streamType":3,"decision":"burn","codec":"pgs","id":34}""")
        assertNull(plex.parseDecision(200, unselected).subtitle)
        assertNull(plex.parseDecision(200, unselected).refusal(subtitleAsked = true))
    }

    @Test fun aTranscodedVideoIsARefusal() {
        assertEquals("video=transcode", plex.parseDecision(200, answer(videoDecision = "transcode")).refusal())
    }

    @Test fun aBurnedSubtitleIsARefusalOnlyWhenOneWasAsked() {
        val burn = plex.parseDecision(200, answer(sub = """,{"streamType":3,"decision":"burn","codec":"pgs","selected":true,"id":34}"""))
        assertEquals("subtitle=burn", burn.refusal(subtitleAsked = true))
        assertNull(burn.refusal(subtitleAsked = false))
    }

    @Test fun errorCodesAreARefusal() {
        val why = plex.parseDecision(200, answer(code = 2000, transcodeCode = 2001)).refusal()
        assertEquals("decision code=2000 transcode=2001", why)
        assertEquals("decision code=1001 transcode=2003", plex.parseDecision(200, answer(transcodeCode = 2003)).refusal())
    }

    @Test fun anHttpErrorIsAnAnswerWithItsBody() {
        val d = StreamDecision(400, "  bad\n   request  ")
        assertEquals("decision http=400 body= bad request ", d.refusal())
    }

    @Test fun aBodyWithoutAMediaContainerHasNoVideoAndIsRefused() {
        val d = plex.parseDecision(200, """{"other":1}""")
        assertNull(d.video)
        assertEquals("video=-", d.refusal())
    }

    @Test fun selectedAsOneAlsoCounts() {
        val d = plex.parseDecision(200, answer().replace("\"selected\":true,\"id\":22", "\"selected\":1,\"id\":22"))
        assertEquals("22", d.audio?.id)
    }
}
