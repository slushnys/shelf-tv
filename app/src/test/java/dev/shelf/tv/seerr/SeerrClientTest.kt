package dev.shelf.tv.seerr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeerrClientTest {
    @Test fun lanHostOnlyOnTheHomeNetwork() {
        assertEquals("192.168.1.50", lanHost("https://192-168-1-50.0123abcd.plex.direct:32400"))
        assertEquals("10.0.2.2", lanHost("http://10.0.2.2:8096"))
        assertEquals("172.31.0.9", lanHost("http://172.31.0.9:32400/"))
        assertEquals("nas", lanHost("http://nas:32400"))
        assertEquals("media.local", lanHost("http://Media.local:8096"))
        assertEquals("box.lan", lanHost("http://box.lan"))
        assertNull(lanHost("https://85-12-3-4.0123abcd.plex.direct:32400"))
        assertNull(lanHost("http://172.32.0.1:32400"))
        assertNull(lanHost("https://jellyfin.example.com"))
        assertNull(lanHost("http://[fe80::1]:8096"))
        assertNull(lanHost("http://300.1.1.1"))
        assertNull(lanHost(""))
    }

    @Test fun typedAddresses() {
        assertEquals("http://192.168.1.20:5055", normalizeSeerrAddress(" 192.168.1.20 "))
        assertEquals("http://192.168.1.20:80", normalizeSeerrAddress("192.168.1.20:80/"))
        assertEquals("https://seerr.example.com", normalizeSeerrAddress("https://seerr.example.com/"))
        assertEquals("http://nas:5055", normalizeSeerrAddress("nas/api/v1"))
        assertEquals("http://nas:5055/seerr", normalizeSeerrAddress("nas/seerr"))
        assertNull(normalizeSeerrAddress("   "))
        assertNull(normalizeSeerrAddress("my seerr"))
    }

    @Test fun theSessionCookie() {
        assertEquals(
            "connect.sid=s%3Aabc.def",
            parseSessionCookie(listOf("XSRF-TOKEN=1; Path=/", "connect.sid=s%3Aabc.def; Path=/; Expires=Wed, 01 Jan 2031 00:00:00 GMT; HttpOnly")),
        )
        assertNull(parseSessionCookie(listOf("other=1", "connect.sid=; Path=/")))
        assertNull(parseSessionCookie(emptyList()))
    }

    @Test fun autoRequestOffKeepsEveryOtherField() {
        val read = Json.parseToJsonElement(
            """{"username":"a","email":"a@b.c","locale":"en","movieQuotaLimit":3,"watchlistSyncMovies":true,"watchlistSyncTv":true}""",
        ) as JsonObject
        assertEquals(AutoRequest(movies = true, shows = true), autoRequestOf(read))
        val off = autoRequestOff(read)
        assertEquals(AutoRequest(movies = false, shows = false), autoRequestOf(off))
        assertEquals(read.keys, off.keys)
        for (key in listOf("username", "email", "locale", "movieQuotaLimit")) assertEquals(read[key], off[key])
    }

    @Test fun requestBodies() {
        assertEquals("""{"mediaType":"movie","mediaId":5}""", requestBody(show = false, tmdb = 5, seasons = null, tvdb = 7))
        assertEquals("""{"mediaType":"tv","mediaId":5,"seasons":[1,2],"tvdbId":7}""", requestBody(show = true, tmdb = 5, seasons = listOf(1, 2), tvdb = 7))
        assertEquals("""{"mediaType":"tv","mediaId":5,"seasons":"all"}""", requestBody(show = true, tmdb = 5, seasons = null, tvdb = null))
        assertEquals("""{"mediaType":"movie","mediaId":5,"is4k":false,"serverId":0}""", requestBody(show = false, tmdb = 5, seasons = null, tvdb = null, serverId = 0))
    }
}
