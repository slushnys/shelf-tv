package dev.shelf.tv.seerr

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Only what Shelf reads of Seerr's answers (3.5.2, /api/v1), everything optional.

@Serializable
data class SeerrStatus(val version: String? = null)

/** [mediaServerType]: 1 = Plex, 2 = Jellyfin (which takes no Plex sign-in). */
@Serializable
data class SeerrPublic(val mediaServerType: Int? = null)

@Serializable
data class SeerrUser(val id: Int = 0, val displayName: String = "")

/** One download Radarr or Sonarr has in its queue for a title; [timeLeft] "00:12:34" ("1.02:03:04" over a day). */
@Serializable
data class SeerrDownload(val size: Double? = null, val sizeLeft: Double? = null, val timeLeft: String? = null)

@Serializable
data class SeerrSeasonStatus(val seasonNumber: Int = 0, val status: Int = 0)

/** A request's [status]: 1 pending approval, 2 approved, 3 declined, 4 failed, 5 completed. */
@Serializable
data class SeerrRequestInfo(val status: Int = 0, val seasons: List<SeerrSeasonStatus> = emptyList())

/**
 * What Seerr knows of a title. [status]: 1 unknown, 2 pending approval, 3 processing, 4 partly available, 5 available,
 * 6 blocklisted, 7 deleted. [tmdbId] and [mediaType] ("movie", "tv") say which title it is; [id] is Seerr's own number for
 * it. [serviceId]: the Radarr or Sonarr that has it, and [externalServiceId] its number there; both absent when none does.
 * [ratingKey], [jellyfinMediaId]: the title in the library Seerr scans, as of its last scan. All of these are of the copy that is not 4K.
 */
@Serializable
data class SeerrMediaInfo(
    val id: Int? = null,
    val tmdbId: Int? = null,
    val mediaType: String? = null,
    val status: Int = 1,
    val downloadStatus: List<SeerrDownload> = emptyList(),
    val requests: List<SeerrRequestInfo> = emptyList(),
    val seasons: List<SeerrSeasonStatus> = emptyList(),
    val serviceId: Int? = null,
    val externalServiceId: Int? = null,
    val ratingKey: String? = null,
    val jellyfinMediaId: String? = null,
)

@Serializable
data class SeerrMediaList(val results: List<SeerrMediaInfo> = emptyList())

@Serializable
data class SeerrVideo(val site: String? = null, val type: String? = null, val url: String? = null)

@Serializable
data class SeerrSeason(val seasonNumber: Int = 0, val episodeCount: Int = 0)

/** `/movie/<tmdb>` and `/tv/<tmdb>`; [mediaInfo] absent = never requested. */
@Serializable
data class SeerrTitle(
    val mediaInfo: SeerrMediaInfo? = null,
    val relatedVideos: List<SeerrVideo> = emptyList(),
    val seasons: List<SeerrSeason> = emptyList(),
)

/** One Radarr or Sonarr server Seerr sends to. */
@Serializable
data class SeerrService(
    val id: Int = 0,
    val is4k: Boolean = false,
    val isDefault: Boolean = false,
    val activeProfileId: Int? = null,
    val activeDirectory: String? = null,
)

@Serializable
data class SeerrProfile(val id: Int = 0, val name: String = "")

@Serializable
data class SeerrFolder(val path: String = "", val freeSpace: Long? = null)

@Serializable
data class SeerrServiceDetail(val profiles: List<SeerrProfile> = emptyList(), val rootFolders: List<SeerrFolder> = emptyList())

/** The default quality Seerr asks for, and the free space where it lands. */
data class SeerrQuality(val profile: String, val freeBytes: Long?)

/** Auto-Request: Seerr downloads everything on the user's Watchlist by itself. */
data class AutoRequest(val movies: Boolean, val shows: Boolean) {
    val on: Boolean get() = movies || shows
}

private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.content == "true"

fun autoRequestOf(settings: JsonObject) = AutoRequest(settings.flag("watchlistSyncMovies"), settings.flag("watchlistSyncTv"))

/**
 * The user's settings with Auto-Request off, everything else as read: the POST replaces all fields, so the whole object
 * goes back.
 */
fun autoRequestOff(settings: JsonObject): JsonObject =
    JsonObject(settings + mapOf("watchlistSyncMovies" to JsonPrimitive(false), "watchlistSyncTv" to JsonPrimitive(false)))
