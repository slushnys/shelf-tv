package dev.shelf.tv.plex

import android.util.Log
import dev.shelf.tv.BuildConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Titles known to Plex online (the account's Watchlist, its search), which no server need have. Their keys are "pd:" + the
// online id, as Jellyfin's are "jf:", so they never meet a server's own keys. The service is not documented by Plex.

const val CATALOG_PREFIX = "pd:"

fun catalogKey(id: String): String = CATALOG_PREFIX + id
fun catalogId(key: String): String = key.removePrefix(CATALOG_PREFIX)
fun isCatalogKey(key: String): Boolean = key.startsWith(CATALOG_PREFIX)

val PlexItem.isCatalog: Boolean get() = isCatalogKey(ratingKey)

/** The number of [scheme] ("tmdb", "tvdb") among the title's external ids. */
fun PlexItem.externalNumber(scheme: String): Int? =
    guids.firstNotNullOfOrNull { g -> g.id.takeIf { it.startsWith("$scheme://") }?.substringAfter("://")?.toIntOrNull() }

/** plex.tv's two online services. The account token goes to them, so only a debug build may point them elsewhere. */
object PlexCloud {
    @Volatile private var base: String? = null
    val discover: String get() = base ?: "https://discover.provider.plex.tv"
    val metadata: String get() = base ?: "https://metadata.provider.plex.tv"

    /** Debug builds (`--es debug_cloud <base>`) and the unit tests: both services at [url] for this process. */
    fun debugUse(url: String?) {
        if (BuildConfig.DEBUG) base = url?.trimEnd('/')
    }
}

/** What a read of the Watchlist said. */
sealed interface WatchlistRead {
    /** Nothing changed since the read that answered with the tag sent along. */
    data object Unchanged : WatchlistRead
    /** The whole list, newest added first; [etag] to ask with next time. */
    class Titles(val items: List<PlexItem>, val etag: String?) : WatchlistRead
}

/** Only what Shelf reads of an online title, everything optional: the service may change what it sends. No Media. */
@Serializable
internal data class CatalogDto(
    val ratingKey: String? = null,
    val guid: String? = null,
    val type: String? = null,
    val title: String? = null,
    val year: Int? = null,
    val summary: String? = null,
    val tagline: String? = null,
    val contentRating: String? = null,
    val duration: Long? = null,
    val originallyAvailableAt: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val childCount: Int? = null,
    val rating: Double? = null,
    val ratingImage: String? = null,
    val audienceRating: Double? = null,
    val audienceRatingImage: String? = null,
    @SerialName("Genre") val genres: List<PlexTag> = emptyList(),
    @SerialName("Director") val directors: List<PlexTag> = emptyList(),
    @SerialName("Role") val roles: List<PlexTag> = emptyList(),
    @SerialName("Rating") val ratings: List<PlexRating> = emptyList(),
    @SerialName("Image") val images: List<PlexImage> = emptyList(),
    @SerialName("Guid") val guids: List<PlexGuid> = emptyList(),
    // As they come: a mark that cannot be read must not cost the title.
    val viewCount: JsonElement? = null,
    val viewState: JsonElement? = null,
    @SerialName("UserState") val userState: JsonElement? = null,
)

/** What the account says of an online title (its `userState`): how often it was played, or how far a show was. */
@Serializable
internal data class UserStateDto(val viewCount: Int? = null, val viewState: String? = null)

/**
 * A film played to its end once, a show whose every episode was; null: not said. [whole]: [state] is all the account has to
 * say, and a film that was never played has no count there. What a list sends along may be a part (when it was put on the
 * Watchlist, say): nothing in it is no "not watched".
 */
internal fun seenOf(state: UserStateDto, show: Boolean, whole: Boolean): Boolean? = when {
    show -> if (state.viewState != null) state.viewState == "complete" else false.takeIf { whole }
    state.viewCount != null -> state.viewCount > 0
    state.viewState != null -> state.viewState == "complete"
    else -> false.takeIf { whole }
}

/** A `UserState` element, sent as an object or as a list of one; null: it is neither. */
internal fun userStateOf(json: Json, element: JsonElement?): UserStateDto? {
    val o = element as? JsonObject ?: (element as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
    return json.decodeFromJsonElement(UserStateDto.serializer(), o)
}

private fun seenInRow(json: Json, state: JsonElement?, show: Boolean): Boolean? = try {
    userStateOf(json, state)?.let { seenOf(it, show, whole = false) }
} catch (e: IllegalArgumentException) { // SerializationException is one
    null
}

/** The answer of `/library/metadata/<id>/userState`. Throws for one of another shape: that is no "not watched". */
internal fun parseUserState(json: Json, body: String, show: Boolean): Boolean {
    val state = userStateOf(json, mediaContainer(json, body)["UserState"]) ?: throw SerializationException("no UserState")
    return seenOf(state, show, whole = true) ?: throw SerializationException("no state")
}

/** The title as the app's item; null for what is no movie or show, or has no id or name. Art is kept only as absolute URLs. */
internal fun CatalogDto.toItem(json: Json? = null): PlexItem? {
    val kind = type?.takeIf { it == "movie" || it == "show" } ?: return null
    val name = title?.takeIf { it.isNotBlank() } ?: return null
    val id = (ratingKey?.takeIf { it.isNotBlank() } ?: guid?.takeIf { it.startsWith("plex://") }?.substringAfterLast('/'))
        ?.takeIf { it.isNotBlank() } ?: return null
    fun absolute(u: String?) = u?.takeIf { it.startsWith("http") }
    val pictures = images.filter { absolute(it.url) != null }
    return PlexItem(
        ratingKey = catalogKey(id),
        type = kind,
        title = name,
        guid = guid?.takeIf { it.startsWith("plex://") } ?: "plex://$kind/$id",
        year = year,
        summary = summary,
        tagline = tagline,
        contentRating = contentRating,
        duration = duration,
        originallyAvailableAt = originallyAvailableAt,
        thumb = absolute(thumb) ?: pictures.firstOrNull { it.type == "coverPoster" }?.url,
        art = absolute(art) ?: pictures.firstOrNull { it.type == "background" }?.url,
        childCount = childCount,
        rating = rating,
        ratingImage = ratingImage,
        audienceRating = audienceRating,
        audienceRatingImage = audienceRatingImage,
        genres = genres,
        directors = directors,
        roles = roles,
        ratings = ratings,
        images = pictures,
        guids = guids,
        seenOnline = json?.let { seenInRow(it, userState, kind == "show") ?: seenInRow(it, JsonObject(listOfNotNull(viewCount?.let { v -> "viewCount" to v }, viewState?.let { v -> "viewState" to v }).toMap()), kind == "show") },
    )
}

/** One row of an answer; a row that cannot be read is null, never the end of the whole list. */
internal fun catalogItemOf(json: Json, element: JsonElement): PlexItem? = try {
    json.decodeFromJsonElement(CatalogDto.serializer(), element).toItem(json)
} catch (e: SerializationException) {
    null
} catch (e: IllegalArgumentException) {
    null
}

/** One page of a listing: [rows] as sent, [items] those that could be read. */
internal class CatalogPageData(val items: List<PlexItem>, val rows: Int, val total: Int?)

private fun mediaContainer(json: Json, body: String): JsonObject =
    (json.parseToJsonElement(body) as? JsonObject)?.get("MediaContainer") as? JsonObject
        // Not "an empty list": an answer of another shape must never empty the Watchlist.
        ?: throw SerializationException("no MediaContainer")

internal fun parseCatalogPage(json: Json, body: String): CatalogPageData {
    val container = mediaContainer(json, body)
    val rows = container["Metadata"] as? JsonArray ?: JsonArray(emptyList())
    val total = (container["totalSize"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
    return CatalogPageData(rows.mapNotNull { catalogItemOf(json, it) }, rows.size, total)
}

/** Search results under this share of the best one's score are noise. */
private const val SEARCH_SCORE_SHARE = 0.35
private const val SEARCH_LIMIT = 12

internal fun parseCatalogSearch(json: Json, body: String): List<PlexItem> {
    val groups = mediaContainer(json, body)["SearchResults"] as? JsonArray ?: return emptyList()
    val found = groups.flatMap { g -> ((g as? JsonObject)?.get("SearchResult") as? JsonArray).orEmpty() }.flatMap { entry ->
        val o = entry as? JsonObject ?: return@flatMap emptyList<Pair<PlexItem, Double>>()
        val score = (o["score"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
        val metadata = when (val m = o["Metadata"]) {
            is JsonArray -> m.toList()
            is JsonObject -> listOf(m)
            else -> emptyList()
        }
        metadata.mapNotNull { m -> catalogItemOf(json, m)?.let { it to score } }
    }
    val best = found.maxOfOrNull { it.second } ?: return emptyList()
    return found.filter { it.second >= best * SEARCH_SCORE_SHARE }
        .sortedByDescending { it.second }
        .map { it.first }
        .distinctBy { it.ratingKey }
        .take(SEARCH_LIMIT)
}

/**
 * Plex's image resizer for [url] (online art comes at its original size, megabytes of it). It answers directly only for
 * some sizes: these are measured ones. A plain http URL (a debug build's pretend cloud) is loaded as it is.
 */
fun catalogImageUrl(url: String, w: Int, h: Int): String {
    if (!url.startsWith("https://")) return url
    val size = when {
        h > w -> "width=300&height=450"
        w == 900 && h == 360 -> "width=900&height=360" // a logo
        w <= 240 -> "size=medium-240&scale=1"
        w <= 360 -> "size=medium-360&scale=1"
        w <= 1280 -> "size=large-1280&scale=1"
        else -> "size=large-1920&scale=1"
    }
    return "https://images.plex.tv/photo?$size&url=${uriEncode(url)}"
}

/** Logged, not thrown: rows the app could not read are simply not shown. */
internal fun logSkipped(what: String, skipped: Int) {
    if (skipped > 0) Log.w("Shelf", "$what: $skipped rows could not be read, left out")
}
