package dev.shelf.tv.jellyfin

import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMarker
import dev.shelf.tv.plex.TileSheets
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinStage2Test {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
    private val id = "0123456789abcdef0123456789abcdef"

    // Dune: Part Two as the 12.4 server answers /Items/<id> (trimmed): streams 0 hevc DV, 1 ac3 lit, 4 truehd eng, 7 subrip.
    private val dune = """
        {"Id":"$id","Name":"Dune: Part Two","Type":"Movie","ProductionYear":2024,"RunTimeTicks":99490240000,
         "ProviderIds":{"Imdb":"tt15239678","Tmdb":"693134","TmdbCollection":"726871"},
         "Trickplay":{"$id":{"320":{"Width":320,"Height":180,"TileWidth":10,"TileHeight":10,"ThumbnailCount":995,"Interval":10000,"Bandwidth":6107}}},
         "MediaSources":[{"Id":"$id","Container":"mkv","MediaStreams":[
           {"Index":0,"Type":"Video","Codec":"hevc","Width":3840,"Height":2160,"VideoRangeType":"DOVIWithEL"},
           {"Index":1,"Type":"Audio","Codec":"ac3","Language":"lit","Channels":6,"IsDefault":true},
           {"Index":4,"Type":"Audio","Codec":"truehd","Language":"eng","Channels":8},
           {"Index":7,"Type":"Subtitle","Codec":"subrip","Language":"eng"}],"DefaultAudioStreamIndex":1}]}
    """.trimIndent()

    private fun item(): PlexItem = json.decodeFromString(JfItem.serializer(), dune).toItem()

    @Test fun providerIdsAndTilesMapped() {
        val it = item()
        assertEquals(listOf("imdb://tt15239678", "tmdb://693134"), it.guids.map { g -> g.id })
        assertEquals(TileSheets(320, 180, 10, 10, 995, 10000), it.media.single().parts.single().tiles)
        assertEquals(id, mediaSourceId(it.media.single().parts.single(), "other"))
    }

    @Test fun directStreamCopiesVideoConvertsAudio() {
        val p = jellyfinDirectStreamParams(item(), 600_400, "sess-1", "dev-1", audioStreamId = 4, subtitleStreamId = null, overrides = "").toMap()
        assertEquals(id, p["MediaSourceId"])
        assertEquals("false", p["Static"])
        assertEquals("dev-1", p["DeviceId"]); assertEquals("sess-1", p["PlaySessionId"])
        assertEquals("hevc", p["VideoCodec"]); assertEquals("true", p["AllowVideoStreamCopy"])
        assertEquals("eac3", p["AudioCodec"]); assertEquals("false", p["AllowAudioStreamCopy"]); assertEquals("6", p["MaxAudioChannels"])
        assertEquals("4", p["AudioStreamIndex"])
        assertEquals("6000000000", p["StartTimeTicks"]) // whole seconds: the player's offset (directStreamBaseOffsetMs) is the same
        assertEquals("Drop", p["SubtitleMethod"]); assertNull(p["SubtitleStreamIndex"])
        assertNull(p["CopyTimestamps"]); assertFalse(p.keys.any { k -> k.equals("api_key", ignoreCase = true) || k.equals("ApiKey", ignoreCase = true) })
    }

    @Test fun directStreamEmbedsAPickedSubtitleAndTakesTheHook() {
        val p = jellyfinDirectStreamParams(item(), 0, "s", "d", 4, subtitleStreamId = 7, overrides = "AudioBitrate=640000&MaxAudioChannels=&CopyTimestamps=true").toMap()
        assertEquals("7", p["SubtitleStreamIndex"]); assertEquals("Embed", p["SubtitleMethod"]); assertEquals("srt", p["SubtitleCodec"])
        assertEquals("640000", p["AudioBitrate"]); assertNull(p["MaxAudioChannels"]); assertEquals("true", p["CopyTimestamps"])
        // A subtitle id that is not one of the file's subtitle streams is not asked for.
        assertEquals("Drop", jellyfinDirectStreamParams(item(), 0, "s", "d", 4, subtitleStreamId = 4, overrides = "").toMap()["SubtitleMethod"])
    }

    @Test fun tileMath() {
        val t = TileSheets(320, 180, 10, 10, 995, 10000)
        assertEquals(0, tileIndexAt(t, 0)); assertEquals(0, tileIndexAt(t, 9_999)); assertEquals(1, tileIndexAt(t, 10_000))
        assertEquals(994, tileIndexAt(t, 99_490_240)); assertEquals(0, tileIndexAt(t, -5))
        assertEquals(TileSpot(0, 0, 0), tileSpot(t, 0))
        assertEquals(TileSpot(0, 9 * 320, 0), tileSpot(t, 9))
        assertEquals(TileSpot(0, 0, 180), tileSpot(t, 10))
        assertEquals(TileSpot(0, 9 * 320, 9 * 180), tileSpot(t, 99))
        assertEquals(TileSpot(1, 3 * 320, 2 * 180), tileSpot(t, 123))
        assertEquals(TileSpot(9, 4 * 320, 9 * 180), tileSpot(t, 994))
        assertEquals(-1, tileIndexAt(t.copy(count = 0), 5))
    }

    @Test fun tilesNearest320AndUsable() {
        val a = JfTrickplay(320, 180, 10, 10, 995, 10000); val b = JfTrickplay(640, 360, 5, 5, 995, 10000)
        assertEquals(320, trickplayTiles(mapOf("640" to b, "320" to a))?.width)
        assertEquals(640, trickplayTiles(mapOf("640" to b, "320" to a.copy(count = 0)))?.width)
        assertNull(trickplayTiles(null))
    }

    @Test fun segmentsAsSkipMarkers() {
        val rickAndMorty = json.decodeFromString(JfSegments.serializer(), """{"Items":[
            {"Type":"Intro","StartTicks":947374150,"EndTicks":1266270000},{"Type":"Outro","StartTicks":12573390000,"EndTicks":12889960000}]}""").items
        assertEquals(listOf(PlexMarker("intro", 94_737, 126_627), PlexMarker("credits", 1_257_339, 1_288_996, isFinal = true)), segmentMarkers(rickAndMorty))
        val dune = listOf(JfSegment("Outro", 95494570000, 99490240000), JfSegment("Recap", 0, 10), JfSegment("Intro", 5, 5))
        assertEquals(listOf(PlexMarker("credits", 9_549_457, 9_949_024, isFinal = true)), segmentMarkers(dune))
        // Two outros: only the last is the end of the title.
        assertEquals(
            listOf(PlexMarker("credits", 1_000, 2_000), PlexMarker("credits", 5_000, 6_000, isFinal = true)),
            segmentMarkers(listOf(JfSegment("Outro", 50_000_000, 60_000_000), JfSegment("Outro", 10_000_000, 20_000_000))),
        )
        assertTrue(segmentMarkers(emptyList()).isEmpty())
    }
}
