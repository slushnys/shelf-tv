package dev.shelf.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerRulesTest {
    private val id = "vKQi3bBA1y8"

    @Test fun theIdOfEveryKnownAddress() {
        listOf(
            "https://www.youtube.com/watch?v=$id",
            "https://youtube.com/watch?v=$id",
            "https://m.youtube.com/watch?v=$id&t=10s",
            "https://www.youtube.com/watch?feature=share&v=$id",
            "https://youtu.be/$id",
            "https://youtu.be/$id?si=abc",
            "https://www.youtube.com/embed/$id",
            "https://www.youtube.com/shorts/$id#x",
            "https://www.youtube-nocookie.com/embed/$id?rel=0",
        ).forEach { assertEquals(it, id, youtubeId(it)) }
        assertEquals("a-_Z0123456", youtubeId("https://youtu.be/a-_Z0123456"))
    }

    @Test fun nothingElseIsAnId() {
        listOf(
            null, "", id,
            "http://www.youtube.com/watch?v=$id",
            "https://evil.example/watch?v=$id",
            "https://www.youtube.com.evil.example/watch?v=$id",
            "https://evil.example/https://www.youtube.com/watch?v=$id",
            "https://www.youtube.com@evil.example/watch?v=$id",
            "https://evilyoutube.com/watch?v=$id",
            "javascript:alert(1)//https://youtu.be/$id",
            "https://www.youtube.com/watch?v=short",
            "https://www.youtube.com/watch?v=${id}x",
            "https://www.youtube.com/watch?v=$id'+alert(1)+'",
            "https://www.youtube.com/watch?v=$id</script><script>",
            "https://www.youtube.com/watch?v=$id\n&x=1",
            "https://www.youtube.com/watch?v=$id\u2028",
            "https://www.youtube.com/watch?v=vKQi3bBA1y%38",
            "https://www.youtube.com/watch?v=vKQi3bBA1y\u0416",
            "https://www.youtube.com/watch?list=PL123",
            "https://www.youtube.com/watch#v=$id",
            "https://www.youtube.com/results?search_query=v=$id",
            "https://youtu.be/../$id",
        ).forEach { assertNull(it.toString(), youtubeId(it)) }
    }

    @Test fun whatThePageTells() {
        assertEquals(YoutubeEvent.Ready, youtubeEvent("ready"))
        assertEquals(YoutubeEvent.Playing, youtubeEvent("state:1"))
        assertEquals(YoutubeEvent.Paused, youtubeEvent("state:2"))
        assertEquals(YoutubeEvent.Ended, youtubeEvent("state:0"))
        assertEquals(YoutubeEvent.Moved, youtubeEvent("time:12.3"))
        assertEquals(YoutubeEvent.Failed(150), youtubeEvent("error:150"))
        assertEquals("an error it cannot name is one all the same", YoutubeEvent.Failed(0), youtubeEvent("error:undefined"))
        // Buffering, not started and cued change nothing: the clock of trailerStuck goes on.
        listOf(null, "", "state:3", "state:-1", "state:5", "state:", "hello").forEach { assertNull(it.toString(), youtubeEvent(it)) }
    }

    @Test fun onlyAForbiddenEmbedOpensTheYoutubeApp() {
        assertTrue(youtubeAppHasIt(101))
        assertTrue(youtubeAppHasIt(150))
        listOf(0, 2, 5, 100, 153).forEach { assertFalse("$it", youtubeAppHasIt(it)) }
    }

    @Test fun aTrailerThatStandsStillIsGivenUp() {
        assertFalse(trailerStuck(TRAILER_STUCK_MS - 1, paused = false, advert = false))
        assertTrue(trailerStuck(TRAILER_STUCK_MS, paused = false, advert = false))
        assertFalse("paused for an hour", trailerStuck(3_600_000, paused = true, advert = false))
        assertFalse(trailerStuck(TRAILER_STUCK_MS, paused = false, advert = true))
    }
}
