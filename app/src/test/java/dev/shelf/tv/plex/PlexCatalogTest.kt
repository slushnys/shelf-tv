package dev.shelf.tv.plex

import dev.shelf.tv.server.matchByExternalIds
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexCatalogTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    private val row = """{"ratingKey":"5d7768","guid":"plex://movie/5d7768","type":"movie","title":"Dune: Part Two","year":2024,
        "originallyAvailableAt":"2024-02-28","thumb":"https://image.tmdb.org/p.jpg","art":"/library/metadata/1/art",
        "Image":[{"type":"background","url":"https://metadata-static.plex.tv/bg.jpg"},{"type":"clearLogo","url":"https://metadata-static.plex.tv/logo.png"}],
        "Guid":[{"id":"imdb://tt15239678"},{"id":"tmdb://693134"}],"Rating":[{"image":"imdb://image.rating","value":8.5}],
        "Genre":[{"tag":"Action","id":"x"}],"Media":[{"odd":true}],"somethingNew":{"a":1}}"""

    @Test fun aRowBecomesACatalogTitle() {
        val item = parseCatalogPage(json, """{"MediaContainer":{"totalSize":1,"Metadata":[$row]}}""").items.single()
        assertEquals("pd:5d7768", item.ratingKey)
        assertTrue(item.isCatalog)
        assertEquals("plex://movie/5d7768", item.guid)
        assertEquals("2024-02-28", item.originallyAvailableAt)
        assertEquals("https://image.tmdb.org/p.jpg", item.thumb)
        // A relative path is nobody's picture: the Image entry stands in.
        assertEquals("https://metadata-static.plex.tv/bg.jpg", item.art)
        assertEquals("https://metadata-static.plex.tv/logo.png", item.clearLogo)
        assertEquals(693134, item.externalNumber("tmdb"))
        assertNull(item.externalNumber("tvdb"))
        assertEquals(8.5, item.imdbRating!!, 0.0)
        assertTrue(item.media.isEmpty())
    }

    @Test fun anUnreadableRowIsLeftOutNotTheList() {
        val page = parseCatalogPage(
            json,
            """{"MediaContainer":{"totalSize":4,"Metadata":[$row,{"ratingKey":"a","type":"movie","title":"Bad","year":{"no":1}},
                {"ratingKey":"b","type":"clip","title":"A clip"},{"ratingKey":"c","type":"show","title":"Silo"}]}}""",
        )
        assertEquals(4, page.rows)
        assertEquals(listOf("pd:5d7768", "pd:c"), page.items.map { it.ratingKey })
        assertEquals("plex://show/c", page.items[1].guid)
    }

    @Test(expected = SerializationException::class)
    fun anAnswerOfAnotherShapeIsAnErrorNotAnEmptyList() {
        parseCatalogPage(json, """{"error":"nope"}""")
    }

    @Test fun searchDropsNoiseAndTakesEitherMetadataShape() {
        fun hit(id: String, score: Double, list: Boolean = false): String {
            val m = """{"ratingKey":"$id","type":"movie","title":"T$id"}"""
            return """{"score":$score,"Metadata":${if (list) "[$m]" else m}}"""
        }
        val body = """{"MediaContainer":{"SearchResults":[{"SearchResult":[${hit("1", 0.9)},${hit("2", 0.31)}]},
            {"SearchResult":[${hit("3", 0.6, list = true)},${hit("4", 0.32, list = true)}]}]}}"""
        // 0.35 of the best (0.9) is 0.315.
        assertEquals(listOf("pd:1", "pd:3", "pd:4"), parseCatalogSearch(json, body).map { it.ratingKey })
        val many = (1..20).joinToString(",") { hit("n$it", 0.8) }
        assertEquals(12, parseCatalogSearch(json, """{"MediaContainer":{"SearchResults":[{"SearchResult":[$many]}]}}""").size)
        assertTrue(parseCatalogSearch(json, """{"MediaContainer":{"size":0}}""").isEmpty())
    }

    @Test fun artGoesThroughTheResizerAtMeasuredSizes() {
        val art = "https://image.tmdb.org/a b.jpg"
        fun size(w: Int, h: Int) = catalogImageUrl(art, w, h).substringAfter("photo?").substringBefore("&url=")
        assertEquals("width=300&height=450", size(300, 450))
        assertEquals("width=900&height=360", size(900, 360))
        assertEquals("size=medium-240&scale=1", size(64, 36))
        assertEquals("size=medium-360&scale=1", size(320, 180))
        assertEquals("size=large-1280&scale=1", size(600, 338))
        assertEquals("size=large-1920&scale=1", size(1920, 1080))
        assertEquals("https%3A%2F%2Fimage.tmdb.org%2Fa%20b.jpg", catalogImageUrl(art, 300, 450).substringAfter("url="))
        assertEquals("http://10.0.2.2:9000/p.jpg", catalogImageUrl("http://10.0.2.2:9000/p.jpg", 300, 450))
    }

    @Test fun jellyfinMatchesByExternalIdAndType() {
        fun item(key: String, type: String, vararg ids: String) =
            PlexItem(ratingKey = key, type = type, title = key, guids = ids.map { PlexGuid(it) })
        val library = listOf(item("jf:1", "movie", "tmdb://5"), item("jf:2", "show", "tmdb://6"), item("jf:3", "movie", "imdb://TT7"))
        val titles = listOf(item("pd:a", "movie", "tmdb://5"), item("pd:b", "movie", "tmdb://6"), item("pd:c", "movie", "imdb://tt7"), item("pd:d", "movie"))
        assertEquals(mapOf("pd:a" to "jf:1", "pd:c" to "jf:3"), matchByExternalIds(titles, library))
    }

    @Test fun aTitleWithoutIdsGoesByName() {
        fun title(key: String, name: String, year: Int?, type: String = "movie", id: String? = null) =
            PlexItem(ratingKey = key, type = type, title = name, year = year, guids = listOfNotNull(id?.let { PlexGuid(it) }))
        val library = listOf(title("jf:1", "Amélie", 2001, id = "imdb://tt1"), title("jf:2", "Heat", 1995, id = "imdb://tt2"))
        fun match(t: PlexItem) = matchByExternalIds(listOf(t), library)[t.ratingKey]
        assertEquals("jf:1", match(title("pd:1", "Amelie", 2002)))
        assertNull("another year", match(title("pd:1", "Heat", 1986)))
        assertNull("a year not known proves nothing", match(title("pd:1", "Heat", null)))
        assertNull("a show", match(title("pd:1", "Heat", 1995, type = "show")))
        // With ids of its own the name does not count.
        assertNull(match(title("pd:1", "Heat", 1995, id = "imdb://tt9")))
    }
}
