package dev.shelf.tv.plex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

@Serializable
data class PlexPin(val id: Long, val code: String, val authToken: String? = null)

@Serializable
data class PlexResource(
    val name: String = "",
    val clientIdentifier: String = "",
    val provides: String = "",
    val owned: Boolean = false,
    val accessToken: String? = null,
    val connections: List<PlexConnection> = emptyList(),
)

@Serializable
data class PlexConnection(
    val uri: String = "",
    val local: Boolean = false,
    val relay: Boolean = false,
)

@Serializable
data class MediaContainerEnvelope(@SerialName("MediaContainer") val container: MediaContainer = MediaContainer())

@Serializable
data class MediaContainer(
    val size: Int = 0,
    val totalSize: Int? = null,
    @SerialName("Metadata") val metadata: List<PlexItem> = emptyList(),
    @SerialName("Directory") val directories: List<PlexSection> = emptyList(),
    @SerialName("Hub") val hubs: List<PlexHub> = emptyList(),
)

@Serializable
data class PlexHub(
    val title: String = "",
    val hubIdentifier: String = "",
    @SerialName("Metadata") val metadata: List<PlexItem> = emptyList(),
)

@Serializable
data class PlexSection(
    val key: String = "",
    val type: String = "",
    val title: String = "",
    /** Bumped by Plex when the section's items change; lets the app skip reloading an unchanged library. */
    val updatedAt: Long? = null,
    val contentChangedAt: Long? = null,
)

/** One page of a section listing; [total] is the whole section's size, [rows] how many the server sent (some may be left out of [items]). */
data class LibraryPage(val items: List<PlexItem>, val total: Int, val rows: Int = items.size)

@Serializable
data class PlexTag(val tag: String = "")

@Serializable
data class PlexOnDeck(@SerialName("Metadata") @Serializable(with = OneOrManyItems::class) val metadata: List<PlexItem> = emptyList())

/** Plex's JSON sends OnDeck's Metadata as one object (an array everywhere else): take either. */
internal object OneOrManyItems : JsonTransformingSerializer<List<PlexItem>>(ListSerializer(PlexItem.serializer())) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonObject) JsonArray(listOf(element)) else element
}

@Serializable
data class PlexRating(val image: String = "", val value: Double? = null, val type: String = "")

@Serializable
data class PlexImage(val type: String = "", val url: String = "")

/** A stretch of a title ("intro", "credits"); [isFinal]: the credits the title ends with, not ones in the middle of it. */
@Serializable
data class PlexMarker(
    val type: String = "",
    val startTimeOffset: Long = 0,
    val endTimeOffset: Long = 0,
    @SerialName("final") @Serializable(with = LooseBoolean::class) val isFinal: Boolean = false,
)

/** Plex's flags come as true, 1 or "1", depending on the element and the server's version: take any; one it cannot read is false. */
internal object LooseBoolean : JsonTransformingSerializer<Boolean>(Boolean.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        JsonPrimitive((element as? JsonPrimitive)?.content?.lowercase().let { v -> v == "true" || v == "1" })
}

@Serializable
data class PlexStream(
    val id: Long = 0,
    val streamType: Int = 0, // 1 video, 2 audio, 3 subtitle
    val codec: String? = null,
    val language: String? = null,
    val languageCode: String? = null,
    val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null,
    val selected: Boolean = false,
    val default: Boolean = false,
    val forced: Boolean = false,
    /** Subtitles for the deaf and hard of hearing, where the server flags them (see SubtitlePick). */
    @Serializable(with = LooseBoolean::class) val hearingImpaired: Boolean = false,
    val key: String? = null, // sidecar subtitle files only
    val index: Int? = null,
    val title: String? = null,
    val channels: Int? = null,
    val audioChannelLayout: String? = null,
    val frameRate: Double? = null,
    val colorTrc: String? = null,
    @SerialName("DOVIPresent") val doviPresent: Boolean? = null,
)

@Serializable
data class PlexPart(
    val id: Long = 0,
    val key: String = "",
    val container: String? = null,
    val duration: Long? = null,
    val indexes: String? = null, // "sd" when Plex generated scrub thumbnails
    @SerialName("Stream") val streams: List<PlexStream> = emptyList(),
    /** Jellyfin's trickplay scrub thumbnails of this part (Plex has [indexes] instead). */
    val tiles: TileSheets? = null,
)

/**
 * Scrub thumbnails as tile sheets (Jellyfin's trickplay): [count] thumbnails of [width]x[height] px, one per [intervalMs],
 * [columns]x[rows] to a sheet (one JPEG), in rows.
 */
@Serializable
data class TileSheets(val width: Int, val height: Int, val columns: Int, val rows: Int, val count: Int, val intervalMs: Long)

/** An external id of a title ("imdb://tt15239678", "tmdb://693134", "tvdb://…"): Plex's Guid tags (includeGuids=1), Jellyfin's ProviderIds. */
@Serializable
data class PlexGuid(val id: String = "")

@Serializable
data class PlexMedia(
    val id: Long = 0,
    val container: String? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val videoResolution: String? = null,
    val audioChannels: Int? = null,
    val bitrate: Int? = null, // kbps
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("Part") val parts: List<PlexPart> = emptyList(),
) {
    /** True when the picture is bigger than 1080p (4K, or whatever the sizes say when the label is missing). */
    val above1080p: Boolean
        get() = videoResolution?.lowercase() == "4k" || (height ?: 0) > 1088 || (width ?: 0) > 1920
}

/** Apple-TV-style quality badges: 4K, Dolby Vision/HDR10, Dolby Atmos, 5.1, CC. */
fun PlexItem.qualityBadges(): List<String> {
    val m = media.firstOrNull() ?: return emptyList()
    val streams = m.parts.firstOrNull()?.streams.orEmpty()
    val video = streams.firstOrNull { it.streamType == 1 }
    val audio = streams.firstOrNull { it.streamType == 2 && it.selected } ?: streams.firstOrNull { it.streamType == 2 }
    val out = mutableListOf<String>()
    when (m.videoResolution?.lowercase()) {
        "4k" -> out += "4K"
        "1080", "720" -> out += "HD"
        "sd", "480", "576" -> out += "SD"
    }
    when {
        video?.doviPresent == true -> out += "Dolby Vision"
        video?.colorTrc == "smpte2084" -> out += "HDR10"
        video?.colorTrc == "arib-std-b67" -> out += "HLG"
    }
    val audioText = listOfNotNull(audio?.displayTitle, audio?.extendedDisplayTitle, audio?.title).joinToString(" ")
    val codec = (audio?.codec ?: m.audioCodec)?.lowercase()
    when {
        audioText.contains("Atmos", ignoreCase = true) -> out += "Dolby Atmos"
        audioText.contains("DTS:X", ignoreCase = true) -> out += "DTS:X"
        codec == "truehd" -> out += "Dolby TrueHD"
        codec == "dca" || codec == "dts" -> out += "DTS"
    }
    when (if (audio != null) audio.channels else m.audioChannels) {
        6 -> out += "5.1"
        8 -> out += "7.1"
    }
    if (streams.any { it.streamType == 3 }) out += "CC"
    return out
}

@Serializable
data class PlexItem(
    val ratingKey: String = "",
    val key: String = "",
    val guid: String? = null,
    val type: String = "",
    val title: String = "",
    val grandparentTitle: String? = null,
    val grandparentRatingKey: String? = null,
    val parentTitle: String? = null,
    val parentRatingKey: String? = null,
    val parentIndex: Int? = null,
    val index: Int? = null,
    val year: Int? = null,
    val summary: String? = null,
    val tagline: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val parentThumb: String? = null,
    val grandparentThumb: String? = null,
    val grandparentArt: String? = null,
    val viewOffset: Long? = null,
    val duration: Long? = null,
    val viewCount: Int? = null,
    val leafCount: Int? = null,
    val viewedLeafCount: Int? = null,
    val childCount: Int? = null,
    val contentRating: String? = null,
    val audienceRating: Double? = null,
    val rating: Double? = null,
    val studio: String? = null,
    val addedAt: Long? = null,
    val lastViewedAt: Long? = null,
    @SerialName("Genre") val genres: List<PlexTag> = emptyList(),
    @SerialName("Director") val directors: List<PlexTag> = emptyList(),
    @SerialName("Role") val roles: List<PlexTag> = emptyList(),
    @SerialName("OnDeck") val onDeck: PlexOnDeck? = null,
    @SerialName("Image") val images: List<PlexImage> = emptyList(),
    @SerialName("Rating") val ratings: List<PlexRating> = emptyList(),
    val ratingImage: String? = null,
    val audienceRatingImage: String? = null,
    @SerialName("Marker") val markers: List<PlexMarker> = emptyList(),
    @SerialName("Guid") val guids: List<PlexGuid> = emptyList(),
    @SerialName("Media") val media: List<PlexMedia> = emptyList(),
    val subtype: String? = null,
    val extraType: Int? = null,
    /** The release date ("2026-12-18"). */
    val originallyAvailableAt: String? = null,
    /** Plex: the file has gone, the title waits in the library's trash. */
    val deletedAt: Long? = null,
    /** An online title: the account has watched it (null: the answer did not say). */
    val seenOnline: Boolean? = null,
) {
    /** IMDb score if Plex's metadata agent supplied one. */
    val imdbRating: Double?
        get() = ratings.firstOrNull { it.image.startsWith("imdb://") && it.value != null }?.value
            ?: rating?.takeIf { ratingImage?.startsWith("imdb://") == true }
            ?: audienceRating?.takeIf { audienceRatingImage?.startsWith("imdb://") == true }

    /** Transparent title artwork, when Plex has one. */
    val clearLogo: String? get() = images.firstOrNull { it.type == "clearLogo" }?.url

    /** The item that owns the title artwork: the show for episodes/seasons. */
    val titleOwnerKey: String
        get() = when {
            isEpisode -> grandparentRatingKey ?: ratingKey
            isSeason -> parentRatingKey ?: ratingKey
            else -> ratingKey
        }

    val isEpisode get() = type == "episode"
    val isShow get() = type == "show"
    val isSeason get() = type == "season"
    val isMovie get() = type == "movie"

    /** Wide background art; episodes fall back to their show. */
    val backdrop: String? get() = art ?: grandparentArt ?: thumb

    /** Poster-shaped art; episodes use the show poster. */
    val poster: String? get() = if (isEpisode) grandparentThumb ?: parentThumb ?: thumb else thumb

    val headline: String get() = if (isEpisode) grandparentTitle ?: title else title

    val episodeLabel: String?
        get() = if (isEpisode && parentIndex != null && index != null) "S$parentIndex · E$index" else null

    val progress: Float
        get() {
            val d = duration ?: return 0f
            val o = viewOffset ?: return 0f
            return if (d > 0) (o.toFloat() / d).coerceIn(0f, 1f) else 0f
        }

    val watched: Boolean
        get() = when {
            isShow || isSeason -> (leafCount ?: 0) > 0 && leafCount == viewedLeafCount
            else -> (viewCount ?: 0) > 0 && (viewOffset ?: 0L) == 0L
        }

    val unwatchedCount: Int get() = ((leafCount ?: 0) - (viewedLeafCount ?: 0)).coerceAtLeast(0)
}

/** One stream of a [StreamDecision]: "copy" or "transcode", and what it becomes (codec, size, channels); [id] is the file's stream. */
class DecidedStream(val decision: String?, val codec: String?, val width: Int?, val height: Int?, val channels: Int?, val id: String?)

/**
 * The server's answer to a direct stream's decision request (PlexClient.streamDecision): its codes (1000 direct play,
 * 1001 conversion; 2000 and up an error) and what it does with the video and the audio. [body] only for an HTTP error.
 */
class StreamDecision(
    val status: Int,
    val body: String = "",
    val code: Int? = null,
    val text: String? = null,
    val transcodeCode: Int? = null,
    val transcodeText: String? = null,
    val video: DecidedStream? = null,
    val audio: DecidedStream? = null,
    /** The selected subtitle stream, if the server lists one (a request with subtitles=none may still list the part's). */
    val subtitle: DecidedStream? = null,
    val container: String? = null,
) {
    /**
     * Why the direct stream cannot start on this answer (null: it can): an HTTP error, an error code, video the server
     * would not copy, or (only when [subtitleAsked]) a subtitle it would burn into the picture.
     */
    fun refusal(subtitleAsked: Boolean = false): String? = when {
        status !in 200..299 -> "decision http=$status body=${body.take(300).replace(Regex("\\s+"), " ")}"
        (code ?: 0) >= 2000 || (transcodeCode ?: 0) >= 2000 -> "decision code=${code ?: "-"} transcode=${transcodeCode ?: "-"}"
        video?.decision != "copy" -> "video=${video?.decision ?: "-"}"
        subtitleAsked && subtitle?.decision == "burn" -> "subtitle=burn"
        else -> null
    }

    /** The answer as one log line. */
    fun summary(): String = buildString {
        append("http=").append(status).append(" code=").append(code ?: "-")
        text?.let { t -> append(" \"").append(t).append('"') }
        append(" transcode=").append(transcodeCode ?: "-")
        transcodeText?.takeIf { t -> t != text }?.let { t -> append(" \"").append(t).append('"') }
        append(" video=").append(video?.let { v -> "${v.decision ?: "-"} ${v.codec ?: "-"} ${v.width ?: "-"}x${v.height ?: "-"}" } ?: "-")
        append(" audio=").append(audio?.let { a -> "${a.decision ?: "-"} ${a.codec ?: "-"} ch=${a.channels ?: "-"} stream=${a.id ?: "-"}" } ?: "-")
        append(" sub=").append(subtitle?.let { x -> "${x.decision ?: "-"} ${x.codec ?: "-"} stream=${x.id ?: "-"}" } ?: "-")
        append(" container=").append(container ?: "-")
    }
}

/**
 * A resolved, reachable server. [kind] is dev.shelf.tv.server.ServerKind (a home.json written before Jellyfin reads as
 * Plex); [userId] is the signed-in user, for a server whose library is per user (Jellyfin). A Jellyfin server's [id] is
 * namespaced like its items' keys.
 */
@Serializable
data class PlexServer(
    val id: String,
    val name: String,
    val baseUrl: String,
    val token: String,
    val kind: String = dev.shelf.tv.server.ServerKind.PLEX,
    val userId: String? = null,
    /** The Plex account owns it, or the Jellyfin user administers it. Not known (a sign-in kept by an older Shelf, until the next connect) counts as no. */
    val owned: Boolean = false,
)
