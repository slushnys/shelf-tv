package dev.shelf.tv.jellyfin

import dev.shelf.tv.plex.PlexGuid
import dev.shelf.tv.plex.PlexImage
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMarker
import dev.shelf.tv.plex.PlexMedia
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.plex.PlexTag
import dev.shelf.tv.plex.TileSheets
import dev.shelf.tv.plex.parseParamOverrides
import dev.shelf.tv.plex.uriEncode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ---------- the server's JSON (Jellyfin 12.4, only the fields Shelf reads) ----------

@Serializable
data class JfItems(@SerialName("Items") val items: List<JfItem> = emptyList(), @SerialName("TotalRecordCount") val total: Int? = null)

@Serializable
data class JfNamed(@SerialName("Name") val name: String = "")

@Serializable
data class JfPerson(@SerialName("Name") val name: String = "", @SerialName("Type") val type: String? = null)

@Serializable
data class JfUserData(
    @SerialName("PlaybackPositionTicks") val positionTicks: Long = 0,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("LastPlayedDate") val lastPlayed: String? = null,
    @SerialName("UnplayedItemCount") val unplayedCount: Int? = null,
)

@Serializable
data class JfStream(
    @SerialName("Index") val index: Int = 0,
    @SerialName("Type") val type: String = "",
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsForced") val isForced: Boolean = false,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("ChannelLayout") val channelLayout: String? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("ColorTransfer") val colorTransfer: String? = null,
    @SerialName("RealFrameRate") val realFrameRate: Double? = null,
    @SerialName("AverageFrameRate") val averageFrameRate: Double? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
)

@Serializable
data class JfMediaSource(
    @SerialName("Id") val id: String = "",
    @SerialName("Path") val path: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("MediaStreams") val streams: List<JfStream> = emptyList(),
    @SerialName("DefaultAudioStreamIndex") val defaultAudio: Int? = null,
    @SerialName("DefaultSubtitleStreamIndex") val defaultSubtitle: Int? = null,
)

@Serializable
data class JfItem(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("SeasonName") val seasonName: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("ProductionYear") val year: Int? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Taglines") val taglines: List<String> = emptyList(),
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("DateCreated") val dateCreated: String? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("Studios") val studios: List<JfNamed> = emptyList(),
    @SerialName("People") val people: List<JfPerson> = emptyList(),
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("BackdropImageTags") val backdropTags: List<String> = emptyList(),
    @SerialName("ParentBackdropItemId") val parentBackdropItemId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdropTags: List<String> = emptyList(),
    @SerialName("SeriesPrimaryImageTag") val seriesPrimaryTag: String? = null,
    @SerialName("UserData") val userData: JfUserData? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("RecursiveItemCount") val recursiveItemCount: Int? = null,
    @SerialName("MediaSources") val mediaSources: List<JfMediaSource> = emptyList(),
    @SerialName("ProviderIds") val providerIds: Map<String, String> = emptyMap(),
    /** Per media source id, per thumbnail width. */
    @SerialName("Trickplay") val trickplay: Map<String, Map<String, JfTrickplay>> = emptyMap(),
)

@Serializable
data class JfTrickplay(
    @SerialName("Width") val width: Int = 0,
    @SerialName("Height") val height: Int = 0,
    @SerialName("TileWidth") val tileWidth: Int = 0,
    @SerialName("TileHeight") val tileHeight: Int = 0,
    @SerialName("ThumbnailCount") val count: Int = 0,
    @SerialName("Interval") val intervalMs: Long = 0,
)

/** A media segment (Jellyfin 10.10+, made by a plugin such as Intro Skipper): Intro, Outro, Recap, Preview or Commercial. */
@Serializable
data class JfSegment(
    @SerialName("Type") val type: String = "",
    @SerialName("StartTicks") val startTicks: Long = 0,
    @SerialName("EndTicks") val endTicks: Long = 0,
)

@Serializable
data class JfSegments(@SerialName("Items") val items: List<JfSegment> = emptyList())

@Serializable
data class JfUser(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("Policy") val policy: JfPolicy? = null,
) {
    /** The server is this user's own. Not said counts as no. */
    val isAdmin: Boolean get() = policy?.isAdministrator == true
}

@Serializable
data class JfPolicy(@SerialName("IsAdministrator") val isAdministrator: Boolean = false)

@Serializable
data class JfAuthResult(
    @SerialName("AccessToken") val accessToken: String = "",
    @SerialName("User") val user: JfUser = JfUser(),
    @SerialName("ServerId") val serverId: String = "",
)

@Serializable
data class JfPublicInfo(
    @SerialName("ServerName") val serverName: String = "",
    @SerialName("Id") val id: String = "",
    @SerialName("Version") val version: String? = null,
    @SerialName("LocalAddress") val localAddress: String? = null,
)

@Serializable
data class JfQuickConnect(
    @SerialName("Secret") val secret: String = "",
    @SerialName("Code") val code: String = "",
    @SerialName("Authenticated") val authenticated: Boolean = false,
)

// ---------- ids, time, auth, addresses ----------

/** Every Jellyfin id the app sees carries this prefix (item keys, section keys, the server's id): see [jfKey]. */
const val JF_PREFIX = "jf:"

/** A Jellyfin id as the app's key: namespaced, so it never meets a Plex ratingKey in Prefs, home.json, focus memory or the caches. */
fun jfKey(id: String): String = JF_PREFIX + id

/** The server's own id behind an app key (a key without the prefix passes as it is). */
fun jfId(key: String): String = key.removePrefix(JF_PREFIX)

/** Jellyfin counts time in ticks of 100 ns. */
fun ticksToMs(ticks: Long): Long = ticks / 10_000

fun msToTicks(ms: Long): Long = ms * 10_000

/**
 * The `Authorization` header Jellyfin identifies a client by. [deviceId] is stable per install (the server keys sessions
 * and Quick Connect by it); [token] is absent before sign-in. Quotes, commas and `=` would break the header's own
 * syntax, so they become spaces.
 */
fun jellyfinAuthHeader(device: String, deviceId: String, version: String, token: String?): String {
    fun v(s: String) = s.map { c -> if (c == '"' || c == ',' || c == '=' || c.isISOControl()) ' ' else c }.joinToString("").trim()
    return "MediaBrowser Client=\"Shelf\", Device=\"${v(device)}\", DeviceId=\"${v(deviceId)}\", Version=\"${v(version)}\"" +
        (token?.let { t -> ", Token=\"${v(t)}\"" } ?: "")
}

/**
 * A typed server address as a base URL: `http://` and Jellyfin's port 8096 when only a host was typed, no trailing slash,
 * and a pasted web-app URL (`…/web/index.html#…`) cut back to the server. Null for an empty entry.
 */
fun normalizeJellyfinAddress(input: String): String? {
    var s = input.trim().substringBefore('#').trimEnd('/')
    if (s.isEmpty()) return null
    val schemeTyped = s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)
    if (!schemeTyped) s = "http://$s"
    s = s.replace(Regex("/web(/index\\.html)?$", RegexOption.IGNORE_CASE), "").trimEnd('/')
    val hostPort = s.substringAfter("://").substringBefore('/')
    val hasPort = Regex(":\\d+$").containsMatchIn(hostPort)
    if (!schemeTyped && !hasPort) {
        val path = s.substringAfter("://").substringAfter('/', "")
        s = s.substringBefore("://") + "://" + hostPort + ":8096" + (if (path.isEmpty()) "" else "/$path")
    }
    return s
}

// ---------- library ----------

/** The Plex sort keys the grids store (HomeScreen SORTS, Prefs.librarySort) as Jellyfin's sortBy and sortOrder. */
fun jellyfinSort(plexSort: String): Pair<String, String> = when (plexSort) {
    "addedAt:desc" -> "DateCreated,SortName" to "Descending"
    "originallyAvailableAt:desc" -> "PremiereDate,ProductionYear,SortName" to "Descending"
    else -> "SortName" to "Ascending"
}

/** A view (library) of the kinds the app shows: movies and shows; null for any other. */
fun JfItem.toSection(): PlexSection? = when (collectionType) {
    "movies" -> PlexSection(key = jfKey(id), type = "movie", title = name)
    "tvshows" -> PlexSection(key = jfKey(id), type = "show", title = name)
    else -> null
}

/** Jellyfin's item type as the app's (Plex's) type. */
internal fun appType(jfType: String): String = when (jfType) {
    "Movie" -> "movie"
    "Series" -> "show"
    "Season" -> "season"
    "Episode" -> "episode"
    else -> jfType.lowercase()
}

private fun image(id: String?, type: String, tag: String?): String? =
    if (id.isNullOrEmpty() || tag.isNullOrEmpty()) null else "/Items/$id/Images/$type?tag=$tag"

/** An ISO date ("2026-12-20T10:53:19.3973447Z") in epoch seconds, as Plex's addedAt; null when unreadable. */
internal fun epochSeconds(iso: String?): Long? = iso?.let { s -> runCatching { java.time.Instant.parse(s).epochSecond }.getOrNull() }

/** Plex's videoResolution label for a picture size: "4k", "1080", "720" or "sd" (the width decides, a scope film is 1920x800). */
internal fun resolutionLabel(width: Int?, height: Int?): String? = when {
    width != null -> when {
        width >= 3200 -> "4k"; width >= 1700 -> "1080"; width >= 1200 -> "720"; else -> "sd"
    }
    height != null -> when {
        height >= 1600 -> "4k"; height >= 900 -> "1080"; height >= 600 -> "720"; else -> "sd"
    }
    else -> null
}

/** Jellyfin's subtitle codec as the extension of its sidecar URL; null when the player cannot load it as a sidecar. */
internal fun sidecarFormat(codec: String?): String? = when (codec?.lowercase()) {
    "subrip", "srt" -> "srt"
    "ass" -> "ass"
    "ssa" -> "ssa"
    "webvtt", "vtt" -> "vtt"
    else -> null
}

/** The direct play path of media source [sourceId] of [itemId]: the original file, ranged, as it is (`static=true`). */
fun directPlayPath(itemId: String, sourceId: String): String =
    "/Videos/$itemId/stream?static=true&MediaSourceId=" + uriEncode(sourceId)

/**
 * The first media source as the app's media: one part whose key is the direct play path, its streams with Jellyfin's stream
 * index as their id (what AudioPick keeps and playback reports name). The default audio/subtitle stream is `selected`.
 * External subtitle files get a sidecar key; streams inside the file have none (the player reads them from the file).
 */
fun JfMediaSource.toMedia(itemId: String, fallbackTicks: Long?, tiles: TileSheets? = null): PlexMedia {
    val video = streams.firstOrNull { s -> s.type == "Video" }
    val audio = streams.filter { s -> s.type == "Audio" }
    val defaultAudio = audio.firstOrNull { s -> s.index == defaultAudio } ?: audio.firstOrNull { s -> s.isDefault } ?: audio.firstOrNull()
    val sourceId = id.ifEmpty { itemId }
    val mapped = streams.mapNotNull { s ->
        val kind = when (s.type) { "Video" -> 1; "Audio" -> 2; "Subtitle" -> 3; else -> return@mapNotNull null }
        PlexStream(
            id = s.index.toLong(),
            streamType = kind,
            codec = s.codec,
            languageCode = s.language?.takeUnless { l -> l.isBlank() || l == "und" },
            displayTitle = s.displayTitle,
            title = s.title,
            selected = when (kind) {
                1 -> s === video
                2 -> s === defaultAudio
                else -> defaultSubtitle != null && defaultSubtitle >= 0 && s.index == defaultSubtitle
            },
            default = s.isDefault,
            forced = s.isForced,
            key = if (kind == 3 && s.isExternal) {
                sidecarFormat(s.codec)?.let { f -> "/Videos/$itemId/${uriEncode(sourceId)}/Subtitles/${s.index}/Stream.$f" }
            } else null,
            index = s.index,
            channels = s.channels,
            audioChannelLayout = s.channelLayout,
            frameRate = s.realFrameRate ?: s.averageFrameRate,
            colorTrc = s.colorTransfer,
            doviPresent = if (kind == 1) s.videoRangeType?.startsWith("DOVI", ignoreCase = true) == true else null,
        )
    }
    return PlexMedia(
        container = container,
        videoCodec = video?.codec,
        audioCodec = defaultAudio?.codec,
        videoResolution = resolutionLabel(video?.width, video?.height),
        audioChannels = defaultAudio?.channels,
        bitrate = bitrate?.let { b -> (b / 1000).toInt() },
        width = video?.width,
        height = video?.height,
        parts = listOf(
            PlexPart(
                key = directPlayPath(itemId, sourceId),
                container = container,
                duration = (runTimeTicks ?: fallbackTicks)?.let(::ticksToMs),
                streams = mapped,
                tiles = tiles,
            ),
        ),
    )
}

/** The trickplay sheets to scrub with, of one media source's widths: the one nearest 320 px wide; null when there is none usable. */
fun trickplayTiles(byWidth: Map<String, JfTrickplay>?): TileSheets? =
    byWidth.orEmpty().values
        .filter { t -> t.width > 0 && t.height > 0 && t.tileWidth > 0 && t.tileHeight > 0 && t.count > 0 && t.intervalMs > 0 }
        .minByOrNull { t -> kotlin.math.abs(t.width - 320) }
        ?.let { t -> TileSheets(t.width, t.height, t.tileWidth, t.tileHeight, t.count, t.intervalMs) }

/** Where thumbnail [i] of [t] is: its sheet (the JPEG's number), and its top left corner on it in px. */
data class TileSpot(val sheet: Int, val left: Int, val top: Int)

fun tileSpot(t: TileSheets, i: Int): TileSpot {
    val perSheet = t.columns * t.rows
    val n = i % perSheet
    return TileSpot(i / perSheet, (n % t.columns) * t.width, (n / t.columns) * t.height)
}

/** The thumbnail shown at [positionMs]: one per interval from the start (as Jellyfin's own player picks it), the last at the end; -1 for none. */
fun tileIndexAt(t: TileSheets, positionMs: Long): Int =
    if (t.count <= 0 || t.intervalMs <= 0) -1 else (positionMs.coerceAtLeast(0) / t.intervalMs).coerceAtMost(t.count - 1L).toInt()

/**
 * The skip markers of [segments] (what the player's Skip buttons read): the first Intro as "intro", every Outro as "credits",
 * the last of them the final ones (Jellyfin has no flag for it).
 */
fun segmentMarkers(segments: List<JfSegment>): List<PlexMarker> {
    val real = segments.filter { s -> s.endTicks > s.startTicks }
    val outros = real.filter { s -> s.type == "Outro" }.sortedBy { s -> s.startTicks }
    return listOfNotNull(real.firstOrNull { s -> s.type == "Intro" }?.let { s -> PlexMarker("intro", ticksToMs(s.startTicks), ticksToMs(s.endTicks)) }) +
        outros.map { s -> PlexMarker("credits", ticksToMs(s.startTicks), ticksToMs(s.endTicks), isFinal = s === outros.last()) }
}

/** Jellyfin's ProviderIds ({"Imdb": "tt…", "Tmdb": "…", "Tvdb": "…"}) as the external ids Plex lists ("imdb://tt…"). */
fun providerGuids(ids: Map<String, String>): List<PlexGuid> = ids.mapNotNull { (k, v) ->
    val scheme = when (k.lowercase()) { "imdb" -> "imdb"; "tmdb" -> "tmdb"; "tvdb" -> "tvdb"; else -> return@mapNotNull null }
    v.trim().takeIf { x -> x.isNotEmpty() }?.let { x -> PlexGuid("$scheme://$x") }
}

/** The media source id a part's direct play path names (its MediaSourceId), else [itemId]. */
fun mediaSourceId(part: PlexPart?, itemId: String): String =
    part?.key?.substringAfter("MediaSourceId=", "")?.substringBefore('&')
        ?.takeIf { s -> s.isNotEmpty() }?.let { s -> java.net.URLDecoder.decode(s, "UTF-8") } ?: itemId

/**
 * Jellyfin's direct stream of [item] (`/Videos/<id>/stream.mkv`): the video copied as it is (its own codec asked for, so it
 * is never re-encoded, Dolby Vision RPU and enhancement layer kept), audio stream [audioStreamId] converted to E-AC3 5.1
 * (ffmpeg's encoder makes no more), from [atMs] on whole seconds; its timestamps count from 0 there (no CopyTimestamps: the
 * player at 0 would see minutes of buffer), as Plex's do. [subtitleStreamId]: that embedded stream muxed in (Embed), else
 * none (Drop; the player adds the sidecar files). One session per request ([session] = PlaySessionId, [deviceId] the
 * client's, which the stop names). [overrides] is the `debug.shelf.ds` test hook: replaces or adds, an empty value removes.
 */
fun jellyfinDirectStreamParams(
    item: PlexItem,
    atMs: Long,
    session: String,
    deviceId: String,
    audioStreamId: Long?,
    subtitleStreamId: Long?,
    overrides: String,
): List<Pair<String, String>> {
    val part = item.media.firstOrNull()?.parts?.firstOrNull()
    val video = part?.streams?.firstOrNull { s -> s.streamType == 1 }
    val p = linkedMapOf(
        "MediaSourceId" to mediaSourceId(part, jfId(item.ratingKey)),
        "Static" to "false",
        "DeviceId" to deviceId,
        "PlaySessionId" to session,
        "VideoCodec" to (video?.codec?.lowercase() ?: item.media.firstOrNull()?.videoCodec?.lowercase() ?: "hevc"),
        "AllowVideoStreamCopy" to "true",
        "AudioCodec" to "eac3",
        "AllowAudioStreamCopy" to "false",
        "AudioBitrate" to "1536000",
        "MaxAudioChannels" to "6",
    )
    audioStreamId?.let { id -> p["AudioStreamIndex"] = id.toString() }
    val sub = subtitleStreamId?.let { id -> part?.streams?.firstOrNull { s -> s.streamType == 3 && s.id == id } }
    if (sub != null) {
        p["SubtitleStreamIndex"] = sub.id.toString()
        p["SubtitleMethod"] = "Embed"
        p["SubtitleCodec"] = when (sub.codec?.lowercase()) { "subrip", "srt" -> "srt"; "ass", "ssa" -> "ass"; else -> "copy" }
    } else {
        p["SubtitleMethod"] = "Drop"
    }
    p["StartTimeTicks"] = msToTicks(atMs / 1000 * 1000).toString()
    for ((k, v) in parseParamOverrides(overrides)) if (v.isEmpty()) p.remove(k) else p[k] = v
    return p.toList()
}

/**
 * A Jellyfin item as the app's item. Keys are namespaced ([jfKey]); art paths are the server's own image paths (made into
 * URLs by [jellyfinImageUrl]). Watched is Jellyfin's Played flag (its PlayCount also counts unfinished plays); a show or
 * season counts as watched when no episode is left unplayed.
 */
fun JfItem.toItem(): PlexItem {
    val type = appType(type)
    val ud = userData
    val showLike = type == "show" || type == "season"
    val unplayed = ud?.unplayedCount ?: 0
    val leaves = if (showLike) maxOf(recursiveItemCount ?: 0, unplayed, if (ud?.played == true) 1 else 0) else null
    val backdrop = image(id, "Backdrop", backdropTags.firstOrNull())
    val parentBackdrop = image(parentBackdropItemId, "Backdrop", parentBackdropTags.firstOrNull())
    val seriesPoster = image(seriesId, "Primary", seriesPrimaryTag)
    return PlexItem(
        ratingKey = jfKey(id),
        type = type,
        title = name,
        grandparentTitle = seriesName.takeIf { type == "episode" },
        grandparentRatingKey = seriesId?.takeIf { type == "episode" }?.let(::jfKey),
        parentTitle = if (type == "episode") seasonName else seriesName.takeIf { type == "season" },
        parentRatingKey = (if (type == "episode") seasonId else seriesId.takeIf { type == "season" })?.let(::jfKey),
        parentIndex = parentIndexNumber.takeIf { type == "episode" },
        index = indexNumber,
        year = year,
        summary = overview,
        tagline = taglines.firstOrNull(),
        thumb = image(id, "Primary", imageTags["Primary"]),
        art = backdrop ?: parentBackdrop.takeIf { type != "episode" },
        parentThumb = seriesPoster.takeIf { type == "season" },
        grandparentThumb = seriesPoster.takeIf { type == "episode" },
        grandparentArt = parentBackdrop.takeIf { type == "episode" },
        viewOffset = ud?.positionTicks?.takeIf { t -> t > 0 }?.let(::ticksToMs),
        duration = runTimeTicks?.let(::ticksToMs),
        viewCount = if (ud?.played == true) maxOf(ud.playCount, 1) else 0,
        leafCount = leaves,
        viewedLeafCount = leaves?.let { n -> if (ud?.played == true) n else (n - unplayed).coerceAtLeast(0) },
        childCount = childCount,
        contentRating = officialRating,
        audienceRating = communityRating,
        studio = studios.firstOrNull()?.name,
        addedAt = epochSeconds(dateCreated),
        lastViewedAt = epochSeconds(ud?.lastPlayed),
        genres = genres.map { g -> PlexTag(g) },
        directors = people.filter { p -> p.type == "Director" }.map { p -> PlexTag(p.name) },
        roles = people.filter { p -> p.type == "Actor" }.map { p -> PlexTag(p.name) },
        images = listOfNotNull(image(id, "Logo", imageTags["Logo"])?.let { u -> PlexImage("clearLogo", u) }),
        guids = providerGuids(providerIds),
        media = mediaSources.firstOrNull()?.let { s -> listOf(s.toMedia(id, runTimeTicks, trickplayTiles(trickplay[s.id.ifEmpty { id }]))) }.orEmpty(),
    )
}

/**
 * Jellyfin's image URL for [path] (an image path from [toItem]) at [width]x[height]: a picture fills the box (scaled, not
 * cropped, as Plex's minSize=1 does); a logo ([png]) fits inside it, as PNG for its transparency. Images need no token.
 */
fun jellyfinImageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean = false): String? {
    if (path.isNullOrBlank()) return null
    if (path.startsWith("http")) return path
    val sep = if ('?' in path) "&" else "?"
    return server.baseUrl + path + sep +
        (if (png) "maxWidth=$width&maxHeight=$height&format=Png" else "fillWidth=$width&fillHeight=$height") + "&quality=90"
}
