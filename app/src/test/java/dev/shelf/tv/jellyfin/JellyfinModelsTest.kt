package dev.shelf.tv.jellyfin

import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.plex.qualityBadges
import dev.shelf.tv.server.ServerKind
import dev.shelf.tv.server.isJellyfin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TOKEN = "SECRET-TOKEN-123"

class JellyfinModelsTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
    private val server = JellyfinClient.server("http://jf.lan:8096/", "srv1", "Home", TOKEN, "user1")
    private val client = JellyfinClient("device-1", "1.7.0", "BRAVIA 4K VH2")

    // Trimmed from the 12.4 server's answer for Dune: Part Two (2160p DV 7.6 remux).
    private val movie = """
        {"Name":"Dune: Part Two","Id":"e7f3","Type":"Movie","ProductionYear":2024,"Overview":"Paul…","Taglines":["Long live the fighters."],
         "OfficialRating":"PG-13","CommunityRating":8.144,"RunTimeTicks":99490240000,"DateCreated":"2026-12-20T10:53:19.3973447Z",
         "Genres":["Science Fiction"],"Studios":[{"Name":"Legendary Pictures"}],"People":[{"Name":"Denis Villeneuve","Type":"Director"},{"Name":"Zendaya","Type":"Actor"}],
         "ImageTags":{"Logo":"lg","Primary":"pr"},"BackdropImageTags":["bd"],
         "UserData":{"PlaybackPositionTicks":0,"PlayCount":8,"Played":false},
         "MediaSources":[{"Id":"e7f3","Container":"mkv","Bitrate":56718757,"DefaultAudioStreamIndex":1,"DefaultSubtitleStreamIndex":-1,"MediaStreams":[
           {"Index":0,"Type":"Video","Codec":"hevc","Language":"eng","VideoRangeType":"DOVIWithEL","ColorTransfer":"smpte2084","RealFrameRate":23.976025,"Width":3840,"Height":2160},
           {"Index":1,"Type":"Audio","Codec":"ac3","Language":"lit","DisplayTitle":"Lithuanian - Dolby Digital - 5.1 - Default","IsDefault":true,"Channels":6},
           {"Index":2,"Type":"Audio","Codec":"eac3","Language":"rus","Title":"Dub","IsDefault":true,"Channels":6},
           {"Index":4,"Type":"Audio","Codec":"truehd","Language":"eng","Title":"Original","DisplayTitle":"Original - English - Dolby TrueHD + Dolby Atmos - 7.1","Channels":8},
           {"Index":5,"Type":"Audio","Codec":"ac3","Language":"eng","Title":"Original Core","Channels":6},
           {"Index":8,"Type":"Subtitle","Codec":"subrip","Language":"eng","Title":"Full","IsExternal":false},
           {"Index":10,"Type":"Subtitle","Codec":"subrip","Language":"lit","IsExternal":true},
           {"Index":11,"Type":"Subtitle","Codec":"PGSSUB","Language":"eng","IsExternal":true},
           {"Index":9,"Type":"EmbeddedImage","Codec":"mjpeg"}]}]}
    """.trimIndent()

    private val episode = """
        {"Name":"Pilot","Id":"ep1","Type":"Episode","SeriesId":"sh1","SeriesName":"Rick and Morty","SeasonId":"se1","SeasonName":"Season 1",
         "IndexNumber":1,"ParentIndexNumber":1,"RunTimeTicks":13200000000,"ImageTags":{"Primary":"still"},
         "ParentBackdropItemId":"sh1","ParentBackdropImageTags":["shbd"],"SeriesPrimaryImageTag":"shpr",
         "UserData":{"PlaybackPositionTicks":6000000000,"PlayCount":0,"Played":false}}
    """.trimIndent()

    private fun item(text: String): PlexItem = json.decodeFromString(JfItem.serializer(), text).toItem()

    @Test fun keysAreNamespaced() {
        assertEquals("jf:abc", jfKey("abc"))
        assertEquals("abc", jfId("jf:abc"))
        assertEquals("4242", jfId("4242"))
        val m = item(movie)
        assertEquals("jf:e7f3", m.ratingKey)
        assertEquals("jf:e7f3", m.titleOwnerKey) // Prefs tracks_/audio_pick_ keys, logos and focus memory follow it
        val e = item(episode)
        assertEquals("jf:sh1", e.grandparentRatingKey)
        assertEquals("jf:se1", e.parentRatingKey)
        assertEquals("jf:sh1", e.titleOwnerKey)
        assertEquals("jf:srv1", server.id)
        assertTrue(server.isJellyfin)
        assertEquals(ServerKind.JELLYFIN, server.kind)
        assertEquals("http://jf.lan:8096", server.baseUrl)
    }

    @Test fun ticks() {
        assertEquals(9_949_024L, ticksToMs(99_490_240_000L))
        assertEquals(600_000_000L, msToTicks(60_000L))
        assertEquals(60_000L, ticksToMs(msToTicks(60_000L)))
    }

    @Test fun movieMapping() {
        val m = item(movie)
        assertTrue(m.isMovie)
        assertEquals("Dune: Part Two", m.title)
        assertEquals(2024, m.year)
        assertEquals("Long live the fighters.", m.tagline)
        assertEquals(9_949_024L, m.duration)
        assertNull(m.viewOffset)
        assertFalse(m.watched) // PlayCount 8 but not Played: unfinished plays
        assertEquals("/Items/e7f3/Images/Primary?tag=pr", m.thumb)
        assertEquals("/Items/e7f3/Images/Backdrop?tag=bd", m.art)
        assertEquals("/Items/e7f3/Images/Logo?tag=lg", m.clearLogo)
        assertEquals(listOf("Denis Villeneuve"), m.directors.map { it.tag })
        assertEquals(listOf("Zendaya"), m.roles.map { it.tag })
        assertEquals("Legendary Pictures", m.studio)
        assertEquals(1797763999L, m.addedAt)
        assertNull(m.imdbRating) // CommunityRating is not IMDb's
    }

    @Test fun mediaAndStreams() {
        val media = item(movie).media.single()
        assertEquals("4k", media.videoResolution)
        assertTrue(media.above1080p)
        assertEquals(56718, media.bitrate)
        val part = media.parts.single()
        assertEquals("/Videos/e7f3/stream?static=true&MediaSourceId=e7f3", part.key)
        assertEquals(9_949_024L, part.duration)
        val video = part.streams.single { it.streamType == 1 }
        assertEquals(true, video.doviPresent)
        assertEquals("smpte2084", video.colorTrc)
        assertEquals(23.976025, video.frameRate!!, 1e-9)
        val audio = part.streams.filter { it.streamType == 2 }
        assertEquals(listOf(1L, 2L, 4L, 5L), audio.map { it.id })
        assertEquals(listOf(1L), audio.filter { it.selected }.map { it.id }) // DefaultAudioStreamIndex, not every IsDefault
        assertEquals(5, audio.single { it.id == 5L }.index)
        val subs = part.streams.filter { it.streamType == 3 }
        assertTrue(subs.none { it.selected }) // DefaultSubtitleStreamIndex -1
        assertNull(subs.single { it.id == 8L }.key) // inside the file: the player reads it there
        assertEquals("/Videos/e7f3/e7f3/Subtitles/10/Stream.srt", subs.single { it.id == 10L }.key)
        assertNull(subs.single { it.id == 11L }.key) // PGS cannot be a sidecar
        assertTrue(part.streams.none { it.id == 9L }) // embedded cover image
        assertEquals(listOf("4K", "Dolby Vision", "5.1", "CC"), item(movie).qualityBadges())
    }

    @Test fun episodeMapping() {
        val e = item(episode)
        assertTrue(e.isEpisode)
        assertEquals("Rick and Morty", e.headline)
        assertEquals("S1 · E1", e.episodeLabel)
        assertEquals(600_000L, e.viewOffset)
        assertEquals("/Items/sh1/Images/Primary?tag=shpr", e.poster)
        assertEquals("/Items/sh1/Images/Backdrop?tag=shbd", e.backdrop)
        assertEquals("/Items/ep1/Images/Primary?tag=still", e.thumb)
        assertTrue(e.media.isEmpty())
    }

    @Test fun showWatchedCounts() {
        val show = item("""{"Id":"sh1","Type":"Series","Name":"S","RecursiveItemCount":50,"UserData":{"UnplayedItemCount":12,"Played":false}}""")
        assertTrue(show.isShow)
        assertEquals(12, show.unwatchedCount)
        assertFalse(show.watched)
        val done = item("""{"Id":"sh2","Type":"Series","Name":"S","RecursiveItemCount":10,"UserData":{"UnplayedItemCount":0,"Played":true}}""")
        assertTrue(done.watched)
        assertEquals(0, done.unwatchedCount)
        val played = item("""{"Id":"m","Type":"Movie","Name":"M","UserData":{"PlayCount":1,"Played":true}}""")
        assertTrue(played.watched)
    }

    @Test fun sections() {
        val views = json.decodeFromString(
            JfItems.serializer(),
            """{"Items":[{"Id":"v1","Name":"Movies","CollectionType":"movies"},{"Id":"v2","Name":"Shows","CollectionType":"tvshows"},{"Id":"v3","Name":"Music","CollectionType":"music"}]}""",
        ).items.mapNotNull { it.toSection() }
        assertEquals(listOf("jf:v1" to "movie", "jf:v2" to "show"), views.map { it.key to it.type })
    }

    @Test fun authHeader() {
        assertEquals(
            "MediaBrowser Client=\"Shelf\", Device=\"BRAVIA 4K VH2\", DeviceId=\"dev-1\", Version=\"1.7.0\"",
            jellyfinAuthHeader("BRAVIA 4K VH2", "dev-1", "1.7.0", null),
        )
        assertEquals(
            "MediaBrowser Client=\"Shelf\", Device=\"TV  x  y\", DeviceId=\"dev-1\", Version=\"1.7.0\", Token=\"abc\"",
            jellyfinAuthHeader("TV \"x\" y", "dev-1", "1.7.0", "abc"),
        )
    }

    @Test fun addresses() {
        assertEquals("http://192.168.1.50:8096", normalizeJellyfinAddress("192.168.1.50"))
        assertEquals("http://192.168.1.50:8096", normalizeJellyfinAddress(" 192.168.1.50:8096/ "))
        assertEquals("http://jf.lan:8096", normalizeJellyfinAddress("http://jf.lan:8096/web/index.html#/home.html"))
        assertEquals("https://media.example.com", normalizeJellyfinAddress("https://media.example.com/"))
        assertEquals("http://jf.lan", normalizeJellyfinAddress("http://jf.lan")) // a typed scheme keeps its port
        assertEquals("http://nas:8096/jellyfin", normalizeJellyfinAddress("nas/jellyfin"))
        assertNull(normalizeJellyfinAddress("  "))
    }

    @Test fun sorts() {
        assertEquals("DateCreated,SortName" to "Descending", jellyfinSort("addedAt:desc"))
        assertEquals("SortName" to "Ascending", jellyfinSort("titleSort"))
        assertEquals("PremiereDate,ProductionYear,SortName" to "Descending", jellyfinSort("originallyAvailableAt:desc"))
    }

    @Test fun urls() {
        val part = item(movie).media.single().parts.single()
        assertEquals("http://jf.lan:8096/Videos/e7f3/stream?static=true&MediaSourceId=e7f3&ApiKey=$TOKEN", client.directPlayUrl(server, part))
        val sub = part.streams.single { it.id == 10L }
        assertEquals("http://jf.lan:8096/Videos/e7f3/e7f3/Subtitles/10/Stream.srt?ApiKey=$TOKEN", client.subtitleUrl(server, sub))
        assertNull(client.subtitleUrl(server, part.streams.single { it.id == 8L }))
        assertEquals(
            "http://jf.lan:8096/Items/e7f3/Images/Primary?tag=pr&fillWidth=300&fillHeight=450&quality=90",
            client.imageUrl(server, "/Items/e7f3/Images/Primary?tag=pr", 300, 450),
        )
        val logo = client.imageUrl(server, "/Items/e7f3/Images/Logo?tag=lg", 900, 360, png = true)!!
        assertEquals("http://jf.lan:8096/Items/e7f3/Images/Logo?tag=lg&maxWidth=900&maxHeight=360&format=Png&quality=90", logo)
        assertFalse(logo.contains(TOKEN)) // images are anonymous: no token in Coil's URLs
        assertNull(client.imageUrl(server, null, 1, 1))
        assertEquals("https://x/y.jpg", client.imageUrl(server, "https://x/y.jpg", 1, 1))
        assertTrue(client.converts) // the direct stream (stage 2)
        assertFalse(client.transcodes) // no HLS transcode
    }

    @Test fun playbackReportBody() {
        val m = item(movie)
        val o = json.parseToJsonElement(playbackReport(m, "sess", 61_000, paused = true, stopped = false)).jsonObject
        assertEquals("e7f3", o["ItemId"]!!.jsonPrimitive.content)
        assertEquals("e7f3", o["MediaSourceId"]!!.jsonPrimitive.content)
        assertEquals("sess", o["PlaySessionId"]!!.jsonPrimitive.content)
        assertEquals("610000000", o["PositionTicks"]!!.jsonPrimitive.content)
        assertEquals("true", o["IsPaused"]!!.jsonPrimitive.content)
        assertEquals("DirectPlay", o["PlayMethod"]!!.jsonPrimitive.content)
        // The direct stream: the server's conversion, in the stream's own session.
        val stream = json.parseToJsonElement(playbackReport(m, "stream-session", 61_000, paused = false, stopped = false, converted = true)).jsonObject
        assertEquals("Transcode", stream["PlayMethod"]!!.jsonPrimitive.content)
        assertEquals("stream-session", stream["PlaySessionId"]!!.jsonPrimitive.content)
        val stop = json.parseToJsonElement(playbackReport(m, "sess", -5, paused = false, stopped = true)).jsonObject
        assertEquals("0", stop["PositionTicks"]!!.jsonPrimitive.content)
        assertNull(stop["IsPaused"])
        // An item with no media yet (a report before playable() returned) names the item as its own source.
        val bare = json.parseToJsonElement(playbackReport(PlexItem(ratingKey = "jf:abc"), "s", 0, false, false)).jsonObject
        assertEquals("abc", bare["MediaSourceId"]!!.jsonPrimitive.content)
    }

    @Test fun continueWatchingMerge() {
        fun jf(id: String, series: String? = null) = JfItem(id = id, seriesId = series)
        val merged = mergeContinueWatching(listOf(jf("m1"), jf("e5", "sA")), listOf(jf("e6", "sA"), jf("e1", "sB"), jf("m1")))
        assertEquals(listOf("m1", "e5", "e1"), merged.map { it.id })
    }

    @Test fun plexServerFromOldCacheReadsAsPlex() {
        val old = json.decodeFromString(PlexServer.serializer(), """{"id":"abc","name":"Home","baseUrl":"http://p:32400","token":"t"}""")
        assertEquals(ServerKind.PLEX, old.kind)
        assertFalse(old.isJellyfin)
        assertNull(old.userId)
    }

    @Test fun unusedHelpersStayPure() {
        assertEquals("4k", resolutionLabel(3840, 2160))
        assertEquals("1080", resolutionLabel(1920, 800))
        assertEquals("720", resolutionLabel(null, 720))
        assertNull(resolutionLabel(null, null))
        assertEquals("srt", sidecarFormat("subrip"))
        assertNull(sidecarFormat("pgssub"))
        assertEquals("show", appType("Series"))
        assertNull(epochSeconds("not a date"))
        assertEquals(PlexPart(key = "/Videos/a/stream?static=true&MediaSourceId=a").key, directPlayPath("a", "a"))
        assertEquals(PlexStream().streamType, 0)
    }
}
