package dev.shelf.tv.jellyfin

import dev.shelf.tv.net.Http
import dev.shelf.tv.net.await
import dev.shelf.tv.plex.LibraryPage
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.plex.TileSheets
import dev.shelf.tv.plex.uriEncode
import dev.shelf.tv.server.DirectStreamPlan
import dev.shelf.tv.server.FilmFiles
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.ScrubThumbs
import dev.shelf.tv.server.ServerKind
import dev.shelf.tv.server.UpNext
import dev.shelf.tv.server.matchByExternalIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Jellyfin's API (checked against the 12.4 server's own OpenAPI document), as a [MediaClient]: the library is per user
 * ([PlexServer.userId]), every id is namespaced ([jfKey]), and playback is direct play of the original file, or the direct
 * stream ([directStream]: the video copied, the audio converted) for audio the TV cannot play. No HLS transcode
 * ([transcodes] = false): a title whose video the TV cannot play fails clearly. Scrub thumbnails are its trickplay tiles,
 * Skip Intro/Credits its media segments.
 *
 * [deviceId] is stable per install, [version] is Shelf's, [device] the TV's model: the server shows them in its sessions.
 */
class JellyfinClient(private val deviceId: String, private val version: String, private val device: String) : MediaClient {

    override val converts = true
    override val transcodes = false

    private val http = Http.client

    private val probeHttp = http.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    private val jsonType = "application/json".toMediaType()

    private fun request(url: String, token: String?): Request.Builder = Request.Builder().url(url)
        .header("Accept", "application/json")
        .header("Authorization", jellyfinAuthHeader(device, deviceId, version, token))

    private suspend fun getText(url: String, token: String?, client: okhttp3.OkHttpClient = http): String =
        client.await(request(url, token).get().build()) { res ->
            if (!res.isSuccessful) throw PlexHttpException(res.code, url)
            res.body?.string() ?: ""
        }

    /** GET [path] on [server], decoded off the main thread (a whole library is several MB of JSON). */
    private suspend fun <T> get(server: PlexServer, path: String, serializer: KSerializer<T>): T {
        val body = getText(server.baseUrl + path, server.token)
        return withContext(Dispatchers.Default) { json.decodeFromString(serializer, body) }
    }

    private suspend fun send(server: PlexServer, method: String, path: String, body: String? = null) {
        val rb = if (method == "GET" || method == "DELETE" && body == null) null else (body ?: "").toRequestBody(jsonType)
        val req = request(server.baseUrl + path, server.token).method(method, rb).build()
        http.await(req) { res -> if (!res.isSuccessful) throw PlexHttpException(res.code, path) }
    }

    private fun user(server: PlexServer) = "userId=" + uriEncode(server.userId.orEmpty())

    private suspend fun items(server: PlexServer, query: String): JfItems =
        get(server, "/Items?" + user(server) + "&" + query, JfItems.serializer())

    // ---------- sign-in ----------

    /** The server's public identity at [baseUrl] (no sign-in needed): answers only if a Jellyfin server is there. */
    suspend fun publicInfo(baseUrl: String): JfPublicInfo =
        json.decodeFromString(JfPublicInfo.serializer(), getText("$baseUrl/System/Info/Public", null, probeHttp))

    suspend fun quickConnectEnabled(baseUrl: String): Boolean =
        runCatching { getText("$baseUrl/QuickConnect/Enabled", null, probeHttp).trim() == "true" }.getOrDefault(false)

    /** Starts Quick Connect: [JfQuickConnect.code] is shown, the user approves it in another Jellyfin app. */
    suspend fun quickConnectInitiate(baseUrl: String): JfQuickConnect {
        val req = request("$baseUrl/QuickConnect/Initiate", null).post(ByteArray(0).toRequestBody()).build()
        val body = http.await(req) { res ->
            if (!res.isSuccessful) throw PlexHttpException(res.code, "QuickConnect/Initiate")
            res.body?.string() ?: ""
        }
        return json.decodeFromString(JfQuickConnect.serializer(), body)
    }

    suspend fun quickConnectState(baseUrl: String, secret: String): JfQuickConnect =
        json.decodeFromString(JfQuickConnect.serializer(), getText("$baseUrl/QuickConnect/Connect?secret=" + uriEncode(secret), null))

    suspend fun authenticateQuickConnect(baseUrl: String, secret: String): JfAuthResult =
        authenticate("$baseUrl/Users/AuthenticateWithQuickConnect", buildJsonObject { put("Secret", secret) }.toString())

    suspend fun authenticateByName(baseUrl: String, userName: String, password: String): JfAuthResult =
        authenticate("$baseUrl/Users/AuthenticateByName", buildJsonObject { put("Username", userName); put("Pw", password) }.toString())

    private suspend fun authenticate(url: String, body: String): JfAuthResult {
        val req = request(url, null).post(body.toRequestBody(jsonType)).build()
        val text = http.await(req) { res ->
            if (!res.isSuccessful) throw PlexHttpException(res.code, url)
            res.body?.string() ?: ""
        }
        return json.decodeFromString(JfAuthResult.serializer(), text)
    }

    /** Checks the saved sign-in: its user, as the server knows them now. Throws PlexHttpException(401) when the token is no longer valid. */
    suspend fun validate(server: PlexServer): JfUser {
        val body = getText(server.baseUrl + "/Users/" + uriEncode(server.userId.orEmpty()), server.token, probeHttp)
        // The answer itself is the check: one that cannot be read only says nothing of the user.
        return try { json.decodeFromString(JfUser.serializer(), body) } catch (e: IllegalArgumentException) { JfUser() }
    }

    /** The first administrator's id, for a sign-in with an API key (the debug hook): a key is not a user. */
    suspend fun firstAdminId(baseUrl: String, token: String): String? {
        val users = json.parseToJsonElement(getText("$baseUrl/Users", token)) as? kotlinx.serialization.json.JsonArray ?: return null
        fun kotlinx.serialization.json.JsonElement.obj() = this as? kotlinx.serialization.json.JsonObject
        val admin = users.firstOrNull { u ->
            (u.obj()?.get("Policy")?.obj()?.get("IsAdministrator") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
        } ?: users.firstOrNull()
        return (admin?.obj()?.get("Id") as? kotlinx.serialization.json.JsonPrimitive)?.content
    }

    /** Ends the session on the server (sign-out); best effort. */
    suspend fun logout(server: PlexServer) = send(server, "POST", "/Sessions/Logout", "")

    // ---------- library ----------

    /** The titles in progress are Up Next's core: failing, they fail it. Without Next Up it is a part ([UpNext.complete]). */
    override suspend fun continueWatching(server: PlexServer): UpNext = coroutineScope {
        val resume = async {
            get(server, "/UserItems/Resume?" + user(server) + "&limit=30&mediaTypes=Video&enableUserData=true&fields=$ROW_FIELDS", JfItems.serializer()).items
        }
        val nextUp = async {
            try {
                get(server, "/Shows/NextUp?" + user(server) + "&limit=30&enableResumable=false&enableUserData=true&fields=$ROW_FIELDS", JfItems.serializer()).items
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Shelf", "next up: ${dev.shelf.tv.server.safeError(e)}")
                null
            }
        }
        val next = nextUp.await()
        UpNext(mergeContinueWatching(resume.await(), next.orEmpty()).map { it.toItem() }, complete = next != null)
    }

    override suspend fun sections(server: PlexServer): List<PlexSection> =
        get(server, "/UserViews?" + user(server), JfItems.serializer()).items.mapNotNull { it.toSection() }

    /** Movies by their own date; shows by their newest episode (DateLastContentAdded), as the Plex client orders them. */
    override suspend fun recentlyAdded(server: PlexServer, section: PlexSection, count: Int): List<PlexItem> {
        val (types, sort) = if (section.type == "show") "Series" to "DateLastContentAdded" else "Movie" to "DateCreated"
        return items(
            server,
            "parentId=${uriEncode(jfId(section.key))}&recursive=true&includeItemTypes=$types&sortBy=$sort&sortOrder=Descending&limit=$count&fields=$ROW_FIELDS",
        ).items.map { it.toItem() }
    }

    override suspend fun allPage(server: PlexServer, section: PlexSection, sort: String, start: Int, size: Int): LibraryPage {
        val (by, order) = jellyfinSort(sort)
        val types = if (section.type == "show") "Series" else "Movie"
        val page = items(
            server,
            "parentId=${uriEncode(jfId(section.key))}&recursive=true&includeItemTypes=$types&sortBy=$by&sortOrder=$order" +
                "&startIndex=$start&limit=$size&enableTotalRecordCount=true&fields=$LIST_FIELDS",
        )
        return LibraryPage(page.items.map { it.toItem() }, page.total ?: (start + page.items.size))
    }

    override suspend fun metadata(server: PlexServer, ratingKey: String): PlexItem? =
        get(server, "/Items/" + uriEncode(jfId(ratingKey)) + "?" + user(server), JfItem.serializer()).toItem()

    override suspend fun metadataBatch(server: PlexServer, ratingKeys: List<String>): List<PlexItem> =
        items(server, "ids=" + ratingKeys.joinToString(",") { k -> uriEncode(jfId(k)) } + "&fields=$ROW_FIELDS").items.map { it.toItem() }

    override suspend fun children(server: PlexServer, ratingKey: String): List<PlexItem> =
        items(server, "parentId=${uriEncode(jfId(ratingKey))}&sortBy=ParentIndexNumber,IndexNumber,SortName&sortOrder=Ascending&fields=$ROW_FIELDS")
            .items.map { it.toItem() }

    /** The item with its media segments as skip markers (Intro, Outro), asked for beside it; a server without segments has none. */
    override suspend fun playable(server: PlexServer, ratingKey: String): PlexItem? = coroutineScope {
        val segments = async {
            try {
                get(server, "/MediaSegments/" + uriEncode(jfId(ratingKey)) + "?includeSegmentTypes=Intro&includeSegmentTypes=Outro", JfSegments.serializer()).items
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
        metadata(server, ratingKey)?.let { item -> item.copy(markers = segmentMarkers(segments.await())) }
    }

    override suspend fun extras(server: PlexServer, ratingKey: String): List<PlexItem> =
        get(server, "/Items/" + uriEncode(jfId(ratingKey)) + "/LocalTrailers?" + user(server), ListSerializer(JfItem.serializer()))
            .map { t ->
                val item = t.toItem()
                // A trailer listed without its media sources still plays as itself (its one source has its own id).
                val media = item.media.ifEmpty { listOf(dev.shelf.tv.plex.PlexMedia(parts = listOf(PlexPart(key = directPlayPath(t.id, t.id))))) }
                item.copy(subtype = "trailer", media = media)
            }

    override suspend fun search(server: PlexServer, query: String): List<PlexItem> =
        items(server, "searchTerm=${uriEncode(query)}&includeItemTypes=Movie,Series,Episode&recursive=true&limit=30&fields=$ROW_FIELDS")
            .items.map { it.toItem() }

    /** All movies and shows of a server's user as last listed, for a question that may be answered from a moment ago. */
    private class Listing(val of: String, val at: Long, val items: List<PlexItem>)
    @Volatile private var listing: Listing? = null

    /**
     * Jellyfin cannot be asked for a given IMDb or TMDB id: all movies and shows are listed once with their ids, matched
     * here, and the matched ones read for their marks and art.
     */
    override suspend fun findHeld(server: PlexServer, titles: List<PlexItem>, maxAgeMs: Long): Map<String, PlexItem> {
        val of = server.id + " " + server.userId
        val asked = System.nanoTime() / 1_000_000
        val all = listing?.takeIf { it.of == of && asked - it.at < maxAgeMs }?.items ?: run {
            val listed = items(server, "recursive=true&includeItemTypes=Movie,Series&fields=ProviderIds&enableImages=false&enableUserData=false")
            withContext(Dispatchers.Default) { listed.items.map { it.toItem() } }.also { listing = Listing(of, asked, it) }
        }
        val matched = matchByExternalIds(titles, all)
        if (matched.isEmpty()) return emptyMap()
        val full = matched.values.distinct().chunked(40).flatMap { metadataBatch(server, it) }.associateBy { it.ratingKey }
        // One the second read does not list (removed in between) counts as matched all the same: never "not in the library".
        val thin = all.associateBy { it.ratingKey }
        return matched.mapNotNull { (key, own) -> (full[own] ?: thin[own])?.let { key to it } }.toMap()
    }

    override suspend fun filmFiles(server: PlexServer, ratingKey: String): FilmFiles {
        val id = uriEncode(jfId(ratingKey))
        val item = try {
            get(server, "/Items/$id?" + user(server), JfItem.serializer())
        } catch (e: PlexHttpException) {
            if (e.code == 404) return FilmFiles.NONE
            throw e
        }
        // Listed says nothing of the file: the library is told later, if at all. The file itself is asked for, without its bytes.
        var there = false
        for (source in item.mediaSources) {
            val url = server.baseUrl + directPlayPath(item.id, source.id)
            val code = http.await(request(url, server.token).head().build()) { it.code }
            if (code != 404 && code !in 200..299) throw PlexHttpException(code, url)
            if (code != 404) there = true
        }
        return FilmFiles(listed = true, there = there, paths = item.mediaSources.mapNotNull { it.path })
    }

    override suspend fun lookAgain(server: PlexServer, was: FilmFiles) {
        if (was.paths.isEmpty()) return
        val updates = buildJsonObject {
            put("Updates", JsonArray(was.paths.map { p -> buildJsonObject { put("Path", p); put("UpdateType", "Deleted") } }))
        }
        send(server, "POST", "/Library/Media/Updated", updates.toString())
    }

    override suspend fun markWatched(server: PlexServer, ratingKey: String) =
        send(server, "POST", "/UserPlayedItems/" + uriEncode(jfId(ratingKey)) + "?" + user(server), "")

    override suspend fun markUnwatched(server: PlexServer, ratingKey: String) =
        send(server, "DELETE", "/UserPlayedItems/" + uriEncode(jfId(ratingKey)) + "?" + user(server))

    /** A next episode (Next Up, no saved position) has nothing to clear: Jellyfin has no hide, so it is not offered. */
    override fun canRemoveFromContinueWatching(item: PlexItem): Boolean = (item.viewOffset ?: 0L) > 0L

    /** Jellyfin has no "hide from Continue Watching": the saved position is cleared, which takes it out of the resume list. */
    override suspend fun removeFromContinueWatching(server: PlexServer, ratingKey: String) =
        send(server, "POST", "/UserItems/" + uriEncode(jfId(ratingKey)) + "/UserData?" + user(server), """{"PlaybackPositionTicks":0}""")

    // ---------- playback ----------

    /** Play sessions reported as started, per item id: the first report of a playback is /Sessions/Playing, the rest progress. */
    private val playSessions = ConcurrentHashMap<String, String>()

    /**
     * [stream] (the direct stream's PlaySessionId) makes the report a conversion's ("Transcode": the server checks it against
     * its own job of that session, and shows the video as copied) and names that session, so the dashboard and the server's
     * playback log tie the report to the stream; without it the report is direct play in a session of its own.
     */
    override suspend fun timeline(server: PlexServer, item: PlexItem, state: String, timeMs: Long, durationMs: Long, stream: String?) {
        val id = jfId(item.ratingKey)
        val stopped = state == "stopped"
        val known = playSessions[id]
        val session = if (stopped) playSessions.remove(id) ?: known ?: UUID.randomUUID().toString()
        else known ?: UUID.randomUUID().toString().also { s -> playSessions[id] = s }
        val path = when {
            stopped -> "/Sessions/Playing/Stopped"
            known == null -> "/Sessions/Playing"
            else -> "/Sessions/Playing/Progress"
        }
        send(server, "POST", path, playbackReport(item, stream ?: session, timeMs, paused = state == "paused", stopped = stopped, converted = stream != null))
    }

    override fun imageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean): String? =
        jellyfinImageUrl(server, path, width, height, png)

    override fun directPlayUrl(server: PlexServer, part: PlexPart): String =
        server.baseUrl + part.key + (if ('?' in part.key) "&" else "?") + "$TOKEN_PARAM=" + uriEncode(server.token)

    override fun subtitleUrl(server: PlexServer, stream: PlexStream): String? =
        stream.key?.let { k -> server.baseUrl + k + "?$TOKEN_PARAM=" + uriEncode(server.token) }

    /** The part's trickplay tiles (see [TileThumbs]), when the server made them. */
    override suspend fun scrubIndex(server: PlexServer, part: PlexPart): ScrubThumbs? {
        val tiles = part.tiles ?: return null
        val itemId = part.key.substringAfter("/Videos/").substringBefore('/')
        return TileThumbs(server, itemId, mediaSourceId(part, itemId), tiles)
    }

    /** Jellyfin remembers a user's audio/subtitle choice from the playback itself: nothing to save. */
    override suspend fun setStreams(server: PlexServer, partId: Long, audioStreamId: Long?, subtitleStreamId: Long?) {}

    /** [jellyfinDirectStreamParams] as the stream's URL: no decision step, the server starts converting at the request. */
    override suspend fun directStream(
        server: PlexServer, item: PlexItem, atMs: Long, session: String, audioStreamId: Long?, subtitleStreamId: Long?, hook: String,
    ): DirectStreamPlan {
        val params = jellyfinDirectStreamParams(item, atMs, session, deviceId, audioStreamId, subtitleStreamId, hook)
        return DirectStreamPlan(
            url = server.baseUrl + "/Videos/" + uriEncode(jfId(item.ratingKey)) + "/stream.mkv?" +
                params.joinToString("&") { (k, v) -> k + "=" + uriEncode(v) } + "&$TOKEN_PARAM=" + uriEncode(server.token),
            request = params.joinToString(" ") { (k, v) -> "$k=$v" } + " $TOKEN_PARAM=redacted",
            decision = null,
            refusal = null,
            carriesSubtitle = params.any { (k, v) -> k == "SubtitleMethod" && v == "Embed" },
            keepsTimestamps = params.any { (k, v) -> k == "CopyTimestamps" && v.equals("true", ignoreCase = true) },
            sidecars = true,
        )
    }

    /** Tells the server the paused player still holds [session] (it ends idle conversions). */
    override suspend fun pingDirectStream(server: PlexServer, session: String) =
        send(server, "POST", "/Sessions/Playing/Ping?playSessionId=" + uriEncode(session), "")

    /** Ends conversion [session] (this device's PlaySessionId): only the Authorization header is taken here, not api_key. */
    override suspend fun stopTranscode(server: PlexServer, session: String) =
        send(server, "DELETE", "/Videos/ActiveEncodings?DeviceId=" + uriEncode(deviceId) + "&PlaySessionId=" + uriEncode(session))

    /**
     * Jellyfin's trickplay tiles of one part as scrub thumbnails: each sheet (one JPEG of [TileSheets.columns] x
     * [TileSheets.rows] thumbnails) fetched once, the last three kept compressed, and only the thumbnail's own region decoded.
     */
    private inner class TileThumbs(
        private val server: PlexServer, private val itemId: String, private val sourceId: String, private val t: TileSheets,
    ) : ScrubThumbs {
        /** A decoder pushed out is recycled (its native sheet freed); one in use then fails its decode, a blank frame at most. */
        private val sheets = object : android.util.LruCache<Int, android.graphics.BitmapRegionDecoder>(3) {
            override fun entryRemoved(evicted: Boolean, key: Int, oldValue: android.graphics.BitmapRegionDecoder, newValue: android.graphics.BitmapRegionDecoder?) {
                if (oldValue !== newValue) oldValue.recycle()
            }
        }
        /**
         * Sheets on their way, one download each: scrubbing cancels the thumbnail's request at every step, and a download it
         * owned would start over each time and never arrive. Downloads run here, apart from the asking coroutine.
         */
        private val loading = HashMap<Int, kotlinx.coroutines.Deferred<android.graphics.BitmapRegionDecoder?>>()
        private val downloads = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        override val size: Int get() = t.count
        override fun indexAt(positionMs: Long): Int = tileIndexAt(t, positionMs)

        private suspend fun sheetOnce(n: Int): android.graphics.BitmapRegionDecoder? {
            sheets.get(n)?.let { d -> return d }
            val d = synchronized(loading) {
                loading.getOrPut(n) {
                    downloads.async {
                        sheet(n).also { dec ->
                            if (dec != null) sheets.put(n, dec)
                            synchronized(loading) { loading.remove(n) }
                        }
                    }
                }
            }
            return d.await()
        }

        override suspend fun image(i: Int): android.graphics.Bitmap? {
            if (i !in 0 until t.count) return null
            val spot = tileSpot(t, i)
            val sheet = sheetOnce(spot.sheet) ?: return null
            return withContext(Dispatchers.Default) {
                // All of it caught: a sheet recycled meanwhile (see sheets) throws on width and height too, not only on the decode.
                runCatching {
                    val right = minOf(spot.left + t.width, sheet.width); val bottom = minOf(spot.top + t.height, sheet.height)
                    if (right <= spot.left || bottom <= spot.top) null
                    else sheet.decodeRegion(android.graphics.Rect(spot.left, spot.top, right, bottom), null)
                }.getOrNull()
            }
        }

        private suspend fun sheet(n: Int): android.graphics.BitmapRegionDecoder? = try {
            val url = server.baseUrl + "/Videos/" + uriEncode(itemId) + "/Trickplay/" + t.width + "/" + n + ".jpg?MediaSourceId=" + uriEncode(sourceId)
            val bytes = http.await(request(url, server.token).get().build()) { res -> if (res.isSuccessful) res.body?.bytes() else null }
            bytes?.let { b ->
                withContext(Dispatchers.Default) {
                    @Suppress("DEPRECATION") // the (bytes, offset, length) overload without isShareable is API 31+
                    android.graphics.BitmapRegionDecoder.newInstance(b, 0, b.size, false)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        /**
         * The token's name in a URL the player fetches itself (it sends no Authorization header). Not the older `api_key`: a
         * server with legacy authorization off (12.4's default) answers that with 401 wherever it asks for a sign-in at all.
         */
        const val TOKEN_PARAM = "ApiKey"
        /** What the Home rows, the episode lists and search need of an item. */
        const val ROW_FIELDS = "Overview,Genres,Taglines,DateCreated,OfficialRating,ChildCount,RecursiveItemCount"
        /** The library grids: thousands of items, so only what a tile shows. */
        const val LIST_FIELDS = "DateCreated,ChildCount,RecursiveItemCount"

        /** A server's sign-in as the app's server: the id namespaced ([jfKey]), the user's token, the user. [admin]: the user runs it. */
        fun server(baseUrl: String, serverId: String, name: String, token: String, userId: String, admin: Boolean = false): PlexServer =
            PlexServer(jfKey(serverId), name, baseUrl.trimEnd('/'), token, ServerKind.JELLYFIN, userId, owned = admin)
    }
}

/**
 * Continue Watching as Plex's hub has it: titles in progress first (Jellyfin's resume list, newest first), then the next
 * episode of each show being watched that is not already there through an episode in progress.
 */
fun mergeContinueWatching(resume: List<JfItem>, nextUp: List<JfItem>): List<JfItem> {
    val ids = resume.mapTo(HashSet()) { it.id }
    val shows = resume.mapNotNullTo(HashSet()) { it.seriesId }
    return (resume + nextUp.filter { n -> n.id !in ids && (n.seriesId == null || n.seriesId !in shows) }).take(30)
}

/**
 * The body of a playback report: the item's first media source at [timeMs], in play session [session]; direct play, or
 * with [converted] the server's conversion of that session (Jellyfin's PlayMethod "Transcode", the direct stream too).
 */
fun playbackReport(item: PlexItem, session: String, timeMs: Long, paused: Boolean, stopped: Boolean, converted: Boolean = false): String {
    val id = jfId(item.ratingKey)
    val sourceId = mediaSourceId(item.media.firstOrNull()?.parts?.firstOrNull(), id)
    return buildJsonObject {
        put("ItemId", id)
        put("MediaSourceId", sourceId)
        put("PlaySessionId", session)
        put("PositionTicks", msToTicks(timeMs.coerceAtLeast(0)))
        if (!stopped) {
            put("IsPaused", paused)
            put("CanSeek", true)
            put("PlayMethod", if (converted) "Transcode" else "DirectPlay")
        }
    }.toString()
}
