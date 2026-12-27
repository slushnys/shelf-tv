package dev.shelf.tv.plex

import android.net.Uri
import android.os.Build
import android.util.Log
import dev.shelf.tv.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import dev.shelf.tv.server.DirectStreamPlan
import dev.shelf.tv.server.FilmFiles
import dev.shelf.tv.server.ScrubThumbs
import dev.shelf.tv.server.UpNext
import dev.shelf.tv.ui.RequestFailure
import dev.shelf.tv.ui.isNoAnswerStatus
import dev.shelf.tv.ui.requestFailure
import java.io.IOException
import java.util.concurrent.TimeUnit

class PlexClient(private val clientId: String) : dev.shelf.tv.server.MediaClient {

    override val converts = true
    override val transcodes = true

    // Derived from the app-wide client: one connection pool and TLS session cache.
    private val http = Http.client

    private val probeHttp = http.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    private val wsHttp = http.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    private fun Request.Builder.plexHeaders(token: String?): Request.Builder = apply {
        header("Accept", "application/json")
        header("X-Plex-Client-Identifier", clientId)
        header("X-Plex-Product", "Shelf")
        header("X-Plex-Version", "1.0")
        header("X-Plex-Platform", "Android")
        header("X-Plex-Device", Build.MODEL ?: "Android TV")
        header("X-Plex-Device-Name", "Shelf on ${Build.MODEL ?: "TV"}")
        if (token != null) header("X-Plex-Token", token)
    }

    /**
     * Blocking OkHttp call on the IO pool that is cancelled together with the calling coroutine
     * (a plain execute() would keep running after its caller was cancelled).
     */
    private suspend fun <T> OkHttpClient.run(req: Request, read: (okhttp3.Response) -> T): T = coroutineScope {
        val call = newCall(req)
        val work = async(Dispatchers.IO) { call.execute().use(read) }
        try {
            work.await()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

    private suspend fun get(url: String, token: String?, client: OkHttpClient = http): String {
        val req = Request.Builder().url(url).plexHeaders(token).get().build()
        return client.run(req) { res ->
            if (!res.isSuccessful) throw PlexHttpException(res.code, url)
            res.body?.string() ?: ""
        }
    }

    // ---------- plex.tv account ----------

    suspend fun createPin(): PlexPin {
        val req = Request.Builder()
            .url("https://plex.tv/api/v2/pins?strong=false")
            .plexHeaders(null)
            .post(ByteArray(0).toRequestBody())
            .build()
        return http.run(req) { res ->
            if (!res.isSuccessful) throw PlexHttpException(res.code, "pins")
            json.decodeFromString(PlexPin.serializer(), res.body!!.string())
        }
    }

    suspend fun checkPin(id: Long): PlexPin =
        json.decodeFromString(PlexPin.serializer(), get("https://plex.tv/api/v2/pins/$id", null))

    /** Finds every server on the account and resolves the fastest reachable connection. */
    suspend fun discoverServers(accountToken: String): List<PlexServer> = coroutineScope {
        val body = get("https://clients.plex.tv/api/v2/resources?includeHttps=1&includeRelay=1", accountToken)
        val resources = json.decodeFromString<List<PlexResource>>(body)
            .filter { "server" in it.provides.split(',') }
            .sortedByDescending { it.owned }
        resources.map { res ->
            async {
                val token = res.accessToken ?: accountToken
                val ordered = res.connections.sortedWith(
                    compareBy<PlexConnection> { it.relay }.thenByDescending { it.local }
                )
                // Probe everything at once but take the best-ranked answer as soon as every
                // better-ranked probe has failed; the slower ones are cancelled.
                val reachable = coroutineScope {
                    val probes = ordered.map { c ->
                        async {
                            try {
                                get("${c.uri}/identity", token, probeHttp); c
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                        }
                    }
                    var best: PlexConnection? = null
                    for (p in probes) {
                        best = p.await()
                        if (best != null) break
                    }
                    probes.forEach { it.cancel() }
                    best
                }
                reachable?.let { PlexServer(res.clientIdentifier, res.name, it.uri.trimEnd('/'), token, owned = res.owned) }
            }
        }.awaitAll().filterNotNull()
    }

    // ---------- plex.tv online: the Watchlist, its titles and its search (the account's token, never a server's) ----------

    /** The online services take `includeUserState` where it was tried. When they fail with it and not without, it is not asked again. */
    @Volatile private var asksStates = true

    /** [ask] with the account's watched marks asked for beside what it reads; without them should the service not take that. */
    private suspend fun <T> withStates(ask: suspend (extra: String) -> T): T {
        if (!asksStates) return ask("")
        return try {
            ask("&includeUserState=1")
        } catch (e: PlexHttpException) {
            if (e.code == 401 || e.code == 429) throw e
            withoutStates("HTTP ${e.code}", ask)
        } catch (e: IllegalArgumentException) { // an answer that cannot be read
            withoutStates("unreadable", ask)
        }
    }

    private suspend fun <T> withoutStates(why: String, ask: suspend (extra: String) -> T): T = ask("").also {
        asksStates = false
        Log.i("Shelf", "watched online: the lists do not take the question ($why)")
    }

    /**
     * The whole Watchlist, newest added first, a page at a time. [etag] (from a complete read, with no write since) goes with
     * the first page: unchanged, the answer is [WatchlistRead.Unchanged]. Any failing page throws: half a list is no list.
     */
    suspend fun watchlist(accountToken: String, etag: String? = null): WatchlistRead = withStates { watchlist(accountToken, etag, it) }

    private suspend fun watchlist(accountToken: String, etag: String?, extra: String): WatchlistRead {
        val items = LinkedHashMap<String, PlexItem>() // a change between pages can repeat a row
        var start = 0
        var skipped = 0
        var tag: String? = null
        while (start < WATCHLIST_MOST) {
            val url = PlexCloud.discover + "/library/sections/watchlist/all?sort=watchlistedAt:desc&includeGuids=1" +
                "&X-Plex-Container-Start=$start&X-Plex-Container-Size=$WATCHLIST_PAGE$extra"
            val asked = if (start == 0) etag else null
            val req = Request.Builder().url(url).plexHeaders(accountToken)
                .apply { if (asked != null) header("If-None-Match", asked) }.get().build()
            val answer = http.run(req) { res ->
                if (res.code == 304 && asked != null) null
                else if (!res.isSuccessful) throw PlexHttpException(res.code, url)
                else (res.body?.string() ?: "") to res.header("ETag")
            } ?: return WatchlistRead.Unchanged
            val page = withContext(Dispatchers.Default) { parseCatalogPage(json, answer.first) }
            if (start == 0) tag = answer.second
            if (start == 0 && page.rows == 0 && (page.total ?: 0) > 0) throw IOException("an empty first page of a list with titles")
            page.items.forEach { items[it.ratingKey] = it }
            skipped += page.rows - page.items.size
            start += page.rows
            if (page.rows < WATCHLIST_PAGE || (page.total != null && start >= page.total)) break
        }
        if (items.isEmpty() && skipped > 0) throw IOException("no row of the Watchlist could be read")
        logSkipped("watchlist", skipped)
        return WatchlistRead.Titles(items.values.toList(), tag)
    }

    /** One online title in full: summary, ratings, cast, logo, external ids. */
    suspend fun catalogItem(accountToken: String, id: String): PlexItem? {
        return withStates {
            val body = get("${PlexCloud.discover}/library/metadata/$id?includeGuids=1$it", accountToken)
            withContext(Dispatchers.Default) { parseCatalogPage(json, body).items.firstOrNull() }
        }
    }

    /** Movies and shows Plex knows that match [query], best first, the noise left out. */
    suspend fun catalogSearch(accountToken: String, query: String): List<PlexItem> {
        return withStates {
            val body = get(
                "${PlexCloud.discover}/library/search?query=${uriEncode(query)}&limit=12&searchTypes=movies,tv" +
                    "&searchProviders=discover&includeMetadata=1$it",
                accountToken,
            )
            withContext(Dispatchers.Default) { parseCatalogSearch(json, body) }
        }
    }

    /** The account has watched online title [id], on whatever server. Throws when it cannot say. */
    suspend fun seenOnline(accountToken: String, id: String, show: Boolean): Boolean {
        val body = get("${PlexCloud.metadata}/library/metadata/${uriEncode(id)}/userState", accountToken)
        return parseUserState(json, body, show)
    }

    /** Marks online title [id] as watched on the account. */
    suspend fun markSeenOnline(accountToken: String, id: String) {
        get("${PlexCloud.metadata}/actions/scrobble?key=${uriEncode(id)}&identifier=com.plexapp.plugins.library", accountToken)
    }

    /** Puts title [id] on the Watchlist or takes it off. The same again changes nothing. */
    suspend fun setWatchlisted(accountToken: String, id: String, on: Boolean) {
        val action = if (on) "addToWatchlist" else "removeFromWatchlist"
        val req = Request.Builder().url("${PlexCloud.discover}/actions/$action?ratingKey=${uriEncode(id)}")
            .plexHeaders(accountToken).put(ByteArray(0).toRequestBody()).build()
        http.run(req) { res -> if (!res.isSuccessful) throw PlexHttpException(res.code, action) }
    }

    // ---------- media server ----------

    private suspend fun container(server: PlexServer, path: String): MediaContainer {
        val body = get(server.baseUrl + path, server.token)
        // Off the main thread: a whole library is several MB of JSON.
        return withContext(Dispatchers.Default) { json.decodeFromString(MediaContainerEnvelope.serializer(), body).container }
    }

    /** True for an answer that says the server does not know the request (an older server), not that it could not serve it now. */
    private fun notKnown(e: Exception): Boolean = e is PlexHttpException && (e.code == 400 || e.code == 404)

    /** The Continue Watching hub. On Deck is another list: used when the server has no such hub or nothing in it, never when it failed. */
    override suspend fun continueWatching(server: PlexServer): UpNext {
        val hub = try {
            container(server, "/hubs/continueWatching/items?X-Plex-Container-Size=30").metadata
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!notKnown(e)) throw e
            emptyList()
        }
        return UpNext(hub.ifEmpty { container(server, "/library/onDeck?X-Plex-Container-Size=30").metadata })
    }

    override suspend fun sections(server: PlexServer): List<PlexSection> =
        container(server, "/library/sections").directories.filter { it.type == "movie" || it.type == "show" }

    /**
     * The newest titles of [section]. A show library is ordered by each show's newest episode (`type=2&sort=episode.addedAt:desc`,
     * the field scoping the API doc describes: a show's own addedAt never moves when an episode arrives); should the server not
     * take that sort, by the show's own date as before. Movies: by their own date.
     */
    override suspend fun recentlyAdded(server: PlexServer, section: PlexSection, count: Int): List<PlexItem> {
        if (section.type == "show") {
            val byEpisode = try {
                container(server, recentlyAddedPath(section, count, byNewestEpisode = true)).metadata
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not reached, busy or refused: the row stays as it was, rather than change to another order. Which status a
                // server gives to a sort it does not take is not known, so any other one counts as that.
                if (e !is PlexHttpException || e.code == 401 || e.code == 503) throw e
                Log.w("Shelf", "recently added: ${section.title} not sorted by newest episode (${dev.shelf.tv.server.safeError(e)}): by the show's own date")
                emptyList()
            }
            if (byEpisode.isNotEmpty()) return byEpisode
            Log.w("Shelf", "recently added: ${section.title} by newest episode is empty: by the show's own date")
        }
        return container(server, recentlyAddedPath(section, count, byNewestEpisode = false)).metadata
    }

    internal fun recentlyAddedPath(section: PlexSection, count: Int, byNewestEpisode: Boolean): String =
        "/library/sections/${section.key}/all?" + (if (byNewestEpisode) "type=2&sort=episode.addedAt:desc" else "sort=addedAt:desc") +
            "&X-Plex-Container-Start=0&X-Plex-Container-Size=$count"

    suspend fun all(server: PlexServer, section: PlexSection, sort: String): List<PlexItem> =
        container(
            server,
            "/library/sections/${section.key}/all?sort=$sort&X-Plex-Container-Start=0&X-Plex-Container-Size=5000",
        ).metadata

    override suspend fun allPage(server: PlexServer, section: PlexSection, sort: String, start: Int, size: Int): LibraryPage {
        val c = container(
            server,
            "/library/sections/${section.key}/all?sort=$sort&X-Plex-Container-Start=$start&X-Plex-Container-Size=$size",
        )
        return LibraryPage(c.metadata, c.totalSize ?: (start + c.metadata.size))
    }

    /** The server's own items with these plex:// [guids] ([show]: shows, else movies); one it lacks is simply absent. */
    suspend fun heldByGuid(server: PlexServer, guids: List<String>, show: Boolean): List<PlexItem> =
        guids.chunked(GUIDS_PER_REQUEST).flatMap { chunk ->
            // Each guid encoded on its own, the comma between them as it is.
            val list = chunk.joinToString(",") { uriEncode(it) }
            container(server, "/library/all?type=${if (show) 2 else 1}&guid=$list&includeGuids=1").metadata
        }

    override suspend fun findHeld(server: PlexServer, titles: List<PlexItem>, maxAgeMs: Long): Map<String, PlexItem> {
        val out = HashMap<String, PlexItem>()
        for ((show, group) in titles.groupBy { it.isShow }) {
            val byGuid = group.mapNotNull { t -> t.guid?.takeIf { it.startsWith("plex://") }?.let { it to t.ratingKey } }.toMap()
            if (byGuid.isEmpty()) continue
            for (item in heldByGuid(server, byGuid.keys.toList(), show)) {
                val key = byGuid[item.guid] ?: continue
                if (key !in out) out[key] = item // several copies: the first
            }
        }
        return out
    }

    override suspend fun metadata(server: PlexServer, ratingKey: String): PlexItem? =
        container(server, "/library/metadata/$ratingKey?includeOnDeck=1").metadata.firstOrNull()

    /** Full metadata of several items in one request: Plex takes a comma-separated list of ratingKeys. */
    override suspend fun metadataBatch(server: PlexServer, ratingKeys: List<String>): List<PlexItem> =
        container(server, "/library/metadata/${ratingKeys.joinToString(",")}").metadata

    override suspend fun children(server: PlexServer, ratingKey: String): List<PlexItem> =
        container(server, "/library/metadata/$ratingKey/children").metadata

    override fun imageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean): String? =
        plexImageUrl(server, path, width, height, png)

    /** Full metadata incl. media parts/streams, intro/credit markers and the external ids (Guid), for playback. */
    override suspend fun playable(server: PlexServer, ratingKey: String): PlexItem? =
        container(server, "/library/metadata/$ratingKey?includeMarkers=1&includeChapters=0&includeGuids=1").metadata.firstOrNull()

    /**
     * Trailer from Plex's online metadata service (what the official apps play when the
     * library has no local extras). [guid] is the item's "plex://movie|show/<id>".
     */
    suspend fun onlineTrailer(accountToken: String, guid: String): String? {
        val id = guid.takeIf { it.startsWith("plex://") }?.substringAfterLast('/') ?: return null
        val body = get("${PlexCloud.metadata}/library/metadata/$id/extras", accountToken)
        val items = json.parseToJsonElement(body).jsonObject["MediaContainer"]?.jsonObject?.get("Metadata")?.jsonArray
            ?: return null
        fun field(o: kotlinx.serialization.json.JsonObject, k: String) = o[k]?.jsonPrimitive?.contentOrNull
        val objs = items.map { it.jsonObject }
        val trailer = objs.firstOrNull { field(it, "subtype") == "trailer" && field(it, "title")?.contains("Trailer", true) == true }
            ?: objs.firstOrNull { field(it, "subtype") == "trailer" }
            ?: return null
        return trailer["Media"]?.jsonArray?.firstOrNull()?.jsonObject?.let { field(it, "url") }
    }

    override suspend fun extras(server: PlexServer, ratingKey: String): List<PlexItem> =
        container(server, "/library/metadata/$ratingKey/extras").metadata

    override suspend fun search(server: PlexServer, query: String): List<PlexItem> {
        val hubs = container(server, "/hubs/search?query=${Uri.encode(query)}&limit=30&includeCollections=0").hubs
        return hubs.flatMap { it.metadata }.filter { it.isMovie || it.isShow || it.isEpisode }
    }

    private suspend fun send(server: PlexServer, method: String, path: String) {
        val req = Request.Builder().url(server.baseUrl + path).plexHeaders(server.token)
            .method(method, if (method == "GET") null else ByteArray(0).toRequestBody())
            .build()
        http.run(req) { res -> if (!res.isSuccessful) throw PlexHttpException(res.code, path) }
    }

    override suspend fun filmFiles(server: PlexServer, ratingKey: String): FilmFiles {
        val body = try {
            get("${server.baseUrl}/library/metadata/$ratingKey?checkFiles=1", server.token)
        } catch (e: PlexHttpException) {
            if (e.code == 404) return FilmFiles.NONE
            throw e
        }
        fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun JsonElement?.objects() = (this as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val container = json.parseToJsonElement(body).jsonObject["MediaContainer"] as? JsonObject ?: throw IOException("no answer about the file")
        val item = container["Metadata"].objects().firstOrNull() ?: return FilmFiles.NONE
        val parts = item["Media"].objects().flatMap { it["Part"].objects() }
        // A title in the trash has no file; else each part says whether its own is on the disk. One that does not say is asked for a byte.
        val there = item.text("deletedAt") == null && parts.any { p ->
            p.text("exists")?.let { it == "1" || it == "true" } ?: p.text("key")?.let { partAnswers(server, it) } ?: false
        }
        return FilmFiles(
            listed = true, there = there, paths = parts.mapNotNull { it.text("file") },
            section = item.text("librarySectionID") ?: container.text("librarySectionID"),
        )
    }

    private suspend fun partAnswers(server: PlexServer, key: String): Boolean {
        val req = Request.Builder().url(server.baseUrl + key).plexHeaders(server.token).header("Range", "bytes=0-0").get().build()
        val code = http.run(req) { it.code }
        if (code != 404 && code !in 200..299) throw PlexHttpException(code, key)
        return code != 404
    }

    override suspend fun lookAgain(server: PlexServer, was: FilmFiles) {
        val section = was.section ?: return
        for (folder in was.paths.map { it.substringBeforeLast('/') }.filter { it.isNotEmpty() }.distinct())
            send(server, "GET", "/library/sections/$section/refresh?path=" + uriEncode(folder))
    }

    override suspend fun markWatched(server: PlexServer, ratingKey: String) =
        send(server, "GET", "/:/scrobble?identifier=com.plexapp.plugins.library&key=$ratingKey")

    override suspend fun markUnwatched(server: PlexServer, ratingKey: String) =
        send(server, "GET", "/:/unscrobble?identifier=com.plexapp.plugins.library&key=$ratingKey")

    override suspend fun removeFromContinueWatching(server: PlexServer, ratingKey: String) =
        send(server, "PUT", "/actions/removeFromContinueWatching?ratingKey=$ratingKey")

    /** Reports playback position so Plex (and every other device) resumes from here. */
    override suspend fun timeline(server: PlexServer, item: PlexItem, state: String, timeMs: Long, durationMs: Long, stream: String?) =
        send(
            server, "GET",
            "/:/timeline?ratingKey=${item.ratingKey}&key=${Uri.encode("/library/metadata/" + item.ratingKey)}" +
                "&state=$state&time=$timeMs&duration=$durationMs&identifier=com.plexapp.plugins.library",
        )

    override fun directPlayUrl(server: PlexServer, part: PlexPart): String =
        server.baseUrl + part.key + "?X-Plex-Token=" + server.token

    /**
     * Server-side remux/transcode to HLS for files the TV can't play directly. [upTo4k] ("Conversion Quality"): a source above
     * 1080p is asked for up to 2160p at [TRANSCODE_4K_BITRATE_KBPS] with HEVC accepted next to H.264 (the server picks what it can
     * encode); any other request is the 1080p one ([TRANSCODE_1080P_BITRATE_KBPS]), unchanged.
     */
    fun transcodeUrl(server: PlexServer, item: PlexItem, offsetMs: Long, session: String, upTo4k: Boolean = false): String {
        val big = upTo4k && item.media.firstOrNull()?.above1080p == true
        return server.baseUrl + "/video/:/transcode/universal/start.m3u8" +
            "?path=" + uriEncode("/library/metadata/" + item.ratingKey) +
            "&mediaIndex=0&partIndex=0&protocol=hls&fastSeek=1&directPlay=0&directStream=1" +
            "&directStreamAudio=1&videoQuality=100&maxVideoBitrate=" + (if (big) TRANSCODE_4K_BITRATE_KBPS else TRANSCODE_1080P_BITRATE_KBPS) +
            (if (big) "&videoResolution=3840x2160" else "") + "&subtitles=auto" +
            "&offset=" + (offsetMs / 1000) + "&session=" + session +
            "&X-Plex-Session-Identifier=" + session +
            "&X-Plex-Client-Identifier=" + uriEncode(clientId) +
            "&X-Plex-Product=Shelf&X-Plex-Platform=Android&X-Plex-Version=1.0" +
            (if (big) "&X-Plex-Client-Profile-Extra=" + queryEncode(HLS_4K_PROFILE) else "") +
            "&X-Plex-Token=" + server.token
    }

    /**
     * Direct stream: the server copies the video as it is and converts only the audio (to E-AC3 up to 7.1, or AC3 5.1),
     * into one progressive MKV ([directStreamUrl] "start.mkv"). The Generic profile with [DIRECT_STREAM_PROFILE] lets it
     * keep HEVC/H.264 at any size; there is no videoQuality or maxVideoBitrate to cap it. Subtitles stay out of it
     * (subtitles=none) unless [subtitleStreamId] asks for one embedded stream: subtitles=embedded + subtitleStreamID, the codec
     * list in the profile ([directStreamProfile]) and advancedSubtitles=text (convert ASS/SSA markup rather than burn it).
     * A server that would burn it into a re-encoded video answers with a transcoded video: the caller then asks again without
     * it. The player adds the sidecar subtitles in both cases.
     * copyts=0: its timestamps count from 0 at [offsetMs] (whole seconds), as the HLS transcode's do; the player adds the
     * offset. (copyts=1 would start them at the offset, and the player at 0 would see minutes of buffer and stop loading.)
     *
     * The parameters in the order sent, without the token. [overrides] (`k=v&k=v`: the `debug.shelf.ds` test hook)
     * replaces or adds parameters; an empty value removes one. The pseudo-parameter [HOOK_SUBTITLE_CODEC] replaces the
     * subtitle codec list in the profile (it is not sent itself).
     */
    fun directStreamParams(
        item: PlexItem,
        offsetMs: Long,
        session: String,
        audioStreamId: Long?,
        overrides: String,
        subtitleStreamId: Long? = null,
        mediaIndex: Int = 0,
    ): List<Pair<String, String>> {
        val hook = parseParamOverrides(overrides)
        val p = linkedMapOf(
            "hasMDE" to "1",
            "path" to "/library/metadata/" + item.ratingKey,
            "mediaIndex" to mediaIndex.toString(),
            "partIndex" to "0",
            "protocol" to "http",
            "directPlay" to "0",
            "directStream" to "1",
            "directStreamAudio" to "0",
            "fastSeek" to "1",
            "copyts" to "0",
            "offset" to (offsetMs / 1000).toString(),
            "location" to "lan",
            "subtitles" to (if (subtitleStreamId != null) "embedded" else "none"),
        )
        audioStreamId?.let { id -> p["audioStreamID"] = id.toString() }
        if (subtitleStreamId != null) {
            p["subtitleStreamID"] = subtitleStreamId.toString()
            p["advancedSubtitles"] = "text"
        }
        p += listOf(
            "audioBoost" to "100",
            "autoAdjustQuality" to "0",
            "mediaBufferSize" to "102400",
            "session" to session,
            "X-Plex-Session-Identifier" to session,
            "X-Plex-Client-Identifier" to clientId,
            "X-Plex-Product" to "Shelf",
            "X-Plex-Version" to "1.0",
            "X-Plex-Platform" to "Generic",
            "X-Plex-Client-Profile-Name" to "Generic",
            // The subtitle codecs the MKV may carry join the profile only with a subtitle: a request without one stays as it was.
            "X-Plex-Client-Profile-Extra" to directStreamProfile(
                if (subtitleStreamId == null) null else hook.firstOrNull { (k, _) -> k == HOOK_SUBTITLE_CODEC }?.second ?: DIRECT_STREAM_SUBTITLE_CODECS,
            ),
        )
        for ((k, v) in hook) {
            if (k == HOOK_SUBTITLE_CODEC) continue
            if (v.isEmpty()) p.remove(k) else p[k] = v
        }
        return p.toList()
    }

    /** The universal transcoder's [endpoint] ("start.mkv", "decision") with [params] and the token, every value percent-encoded. */
    fun directStreamUrl(server: PlexServer, endpoint: String, params: List<Pair<String, String>>): String =
        server.baseUrl + "/video/:/transcode/universal/" + endpoint + "?" +
            (params + ("X-Plex-Token" to server.token)).joinToString("&") { (k, v) -> queryEncode(k) + "=" + queryEncode(v) }

    /**
     * The server's decision for a direct stream ([params], see [directStreamParams]), asked before it starts: the same
     * session and parameters. Only the query speaks for the client (no X-Plex headers that could differ from the start's).
     * An HTTP error is an answer too ([StreamDecision.status], [StreamDecision.body]); a network error throws.
     */
    suspend fun streamDecision(server: PlexServer, params: List<Pair<String, String>>): StreamDecision {
        val req = Request.Builder().url(directStreamUrl(server, "decision", params)).header("Accept", "application/json").get().build()
        return http.run(req) { res ->
            val body = res.body?.string() ?: ""
            if (!res.isSuccessful) StreamDecision(res.code, body) else parseDecision(res.code, body)
        }
    }

    internal fun parseDecision(status: Int, body: String): StreamDecision {
        fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.int(k: String) = str(k)?.toIntOrNull()
        fun JsonElement?.firstObject() = (this as? JsonArray)?.firstOrNull() as? JsonObject
        val mc = json.parseToJsonElement(body).jsonObject["MediaContainer"] as? JsonObject ?: return StreamDecision(status)
        val media = mc["Metadata"].firstObject()?.get("Media").firstObject()
        val streams = (media?.get("Part").firstObject()?.get("Stream") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        fun JsonObject.isSelected() = str("selected").let { v -> v == "true" || v == "1" }
        fun decided(type: Int, orFirst: Boolean = true) = streams.filter { s -> s.int("streamType") == type }
            .let { l -> l.firstOrNull { s -> s.isSelected() } ?: l.firstOrNull().takeIf { orFirst } }
            ?.let { s -> DecidedStream(s.str("decision"), s.str("codec"), s.int("width"), s.int("height"), s.int("channels"), s.str("id")) }
        return StreamDecision(
            status,
            code = mc.int("generalDecisionCode"), text = mc.str("generalDecisionText"),
            transcodeCode = mc.int("transcodeDecisionCode"), transcodeText = mc.str("transcodeDecisionText"),
            video = decided(1), audio = decided(2), subtitle = decided(3, orFirst = false), container = media?.str("container"),
        )
    }

    /** Keeps transcode [session] alive while its player reads nothing (paused): the server ends an idle one after a few minutes. */
    override suspend fun pingDirectStream(server: PlexServer, session: String) =
        send(server, "GET", "/video/:/transcode/universal/ping?session=" + Uri.encode(session))

    /**
     * [directStreamParams], then the server's decision for them ([streamDecision]): asked for every session, a seek's too. A
     * decision never answered (the network, a server in trouble) throws: only an answer is a refusal ([requestFailure]).
     */
    override suspend fun directStream(
        server: PlexServer, item: PlexItem, atMs: Long, session: String, audioStreamId: Long?, subtitleStreamId: Long?, hook: String,
    ): DirectStreamPlan = directStream(server, item, atMs, session, audioStreamId, subtitleStreamId, hook, mediaIndex = 0)

    /** [directStream] of the item's media [mediaIndex] (a title with several copies: the one that matches, see twinMediaIndex). */
    suspend fun directStream(
        server: PlexServer, item: PlexItem, atMs: Long, session: String, audioStreamId: Long?, subtitleStreamId: Long?, hook: String,
        mediaIndex: Int,
    ): DirectStreamPlan {
        val params = directStreamParams(item, atMs, session, audioStreamId, hook, subtitleStreamId, mediaIndex)
        fun param(k: String) = params.firstOrNull { (key, _) -> key == k }?.second
        val answer = runCatching { streamDecision(server, params) }
        answer.exceptionOrNull()?.let { e -> if (requestFailure(e) != RequestFailure.REFUSED) throw e }
        val d = answer.getOrNull()
        if (d != null && isNoAnswerStatus(d.status)) throw PlexHttpException(d.status, "decision")
        return DirectStreamPlan(
            url = directStreamUrl(server, "start.mkv", params),
            request = params.joinToString(" ") { (k, v) -> "$k=$v" } + " X-Plex-Token=redacted",
            decision = d?.takeIf { x -> x.status in 200..299 }?.summary(),
            // A decoder's message would quote what it read: the kind of failure only.
            refusal = if (d != null) d.refusal(subtitleAsked = subtitleStreamId != null)
            else answer.exceptionOrNull()?.let { e -> "decision failed ${dev.shelf.tv.server.safeError(e)}" } ?: "decision failed",
            // Carried unless the server says it left the subtitle out.
            carriesSubtitle = subtitleStreamId != null && d?.subtitle?.decision.let { x -> x == null || x == "copy" || x == "transcode" },
            // copyts=1 (only through the test hook) keeps the file's timestamps: positions are the stream's own then.
            keepsTimestamps = param("copyts") == "1",
            // The sidecar subtitles beside the stream's own (subtitles=none or embedded, unless the test hook says otherwise).
            sidecars = param("subtitles") == "none" || param("subtitles") == "embedded",
            audioStream = d?.audio?.id?.toLongOrNull(),
            subtitleStream = d?.subtitle?.id?.toLongOrNull(),
        )
    }

    /** Ends the transcode [session] a player has left: the server stops converting now instead of when it times out. */
    override suspend fun stopTranscode(server: PlexServer, session: String) =
        send(server, "GET", "/video/:/transcode/universal/stop?session=" + Uri.encode(session))

    /** Plex's pre-generated scrub thumbnails (BIF), if the server made them for this part. */
    override suspend fun scrubIndex(server: PlexServer, part: PlexPart): ScrubThumbs? {
        if (part.indexes.isNullOrBlank()) return null
        val req = Request.Builder()
            .url(server.baseUrl + "/library/parts/${part.id}/indexes/sd?interval=10000")
            .plexHeaders(server.token).get().build()
        return try {
            http.run(req) { res -> if (res.isSuccessful) res.body?.bytes()?.let { BifIndex.parse(it) } else null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Saves the chosen audio / subtitle stream on the server so every device (and the next episode) uses it. */
    override suspend fun setStreams(server: PlexServer, partId: Long, audioStreamId: Long?, subtitleStreamId: Long?) {
        val q = buildList {
            add("allParts=1")
            audioStreamId?.let { add("audioStreamID=$it") }
            subtitleStreamId?.let { add("subtitleStreamID=$it") }
        }.joinToString("&")
        send(server, "PUT", "/library/parts/$partId?$q")
    }

    override fun subtitleUrl(server: PlexServer, stream: PlexStream): String? =
        stream.key?.let { server.baseUrl + it + "?X-Plex-Token=" + server.token }

    /**
     * Server push events (playback started/stopped, library changes). [onEvent] is called with
     * the notification type; the socket reconnects are the caller's job via [onClosed], and [onOpen] tells when one is up.
     */
    fun notifications(server: PlexServer, onOpen: () -> Unit, onEvent: (type: String, raw: String) -> Unit, onClosed: () -> Unit): okhttp3.WebSocket {
        val wsUrl = server.baseUrl.replaceFirst("http", "ws") + "/:/websockets/notifications?X-Plex-Token=" + server.token
        val req = Request.Builder().url(wsUrl).plexHeaders(server.token).build()
        return wsHttp.newWebSocket(req, object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) = onOpen()
            override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                val type = Regex("\"type\"\\s*:\\s*\"([a-zA-Z]+)\"").find(text)?.groupValues?.get(1) ?: return
                onEvent(type, text)
            }
            override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) = onClosed()
            override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) = onClosed()
        })
    }
}

/** The service refuses large pages. */
private const val WATCHLIST_PAGE = 25
/** A stop for a service that never says it is done. */
private const val WATCHLIST_MOST = 5000
private const val GUIDS_PER_REQUEST = 40

class PlexHttpException(val code: Int, url: String) : IOException("HTTP $code for ${url.substringBefore('?')}")

/**
 * What the direct stream asks of the server (PlexClient.directStreamParams): video kept as HEVC or H.264 in MKV over
 * progressive HTTP, audio converted to E-AC3 or AC3. The two limits let converted audio keep up to 7.1 (E-AC3) or 5.1 (AC3):
 * a built-in profile may cap it at stereo. With [subtitleCodecs] the target may also carry a subtitle stream in those
 * codecs (`subtitles=embedded`): one it does not list is burned into a re-encoded video instead.
 */
internal fun directStreamProfile(subtitleCodecs: String?): String =
    "add-transcode-target(type=videoProfile&context=streaming&protocol=http&container=mkv&videoCodec=hevc,h264&audioCodec=eac3,ac3" +
        (if (subtitleCodecs.isNullOrEmpty()) "" else "&subtitleCodec=$subtitleCodecs") + "&replace=true)" +
        "+add-limitation(scope=videoAudioCodec&scopeName=eac3&type=upperBound&name=audio.channels&value=8&replace=true)" +
        "+add-limitation(scope=videoAudioCodec&scopeName=ac3&type=upperBound&name=audio.channels&value=6&replace=true)"

/** Subtitle formats an embedded stream may keep in the MKV: Media3 renders SRT, ASS/SSA, PGS and DVB from it. */
internal const val DIRECT_STREAM_SUBTITLE_CODECS = "srt,ass,pgs,dvbsub"

/** The `debug.shelf.ds` key that replaces [DIRECT_STREAM_SUBTITLE_CODECS] in the profile (the profile itself is too long for the hook); empty removes it. */
internal const val HOOK_SUBTITLE_CODEC = "subtitleCodec"

/** The `debug.shelf.ds` test hook's `k=v&k=v` as pairs, in order; X-Plex-Token is never taken from it. */
internal fun parseParamOverrides(overrides: String): List<Pair<String, String>> = overrides.split('&').mapNotNull { kv ->
    val k = kv.substringBefore('=').trim()
    if (k.isEmpty() || k == "X-Plex-Token") null else k to kv.substringAfter('=', "").trim()
}

/** The HLS transcode's bitrate cap in kbps: 40 Mbps for 1080p H.264, 80 Mbps for 4K (a remux peaks at 60-80). */
internal const val TRANSCODE_1080P_BITRATE_KBPS = 40000
internal const val TRANSCODE_4K_BITRATE_KBPS = 80000

/** The 4K HLS transcode may encode HEVC as well as H.264 (appended: H.264 stays the first choice of the profile's list). */
internal const val HLS_4K_PROFILE = "append-transcode-target-codec(type=videoProfile&context=streaming&protocol=hls&videoCodec=hevc)"

/** [s] as android.net.Uri.encode makes it (letters, digits and `_-!.~'()*` stay, the UTF-8 bytes of the rest become %XX), without the Android class. */
internal fun uriEncode(s: String): String = buildString {
    for (b in s.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt() and 0xff
        if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c.toChar() in "_-!.~'()*") append(c.toChar())
        else append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
    }
}

/** [s] percent-encoded for a query: everything but letters, digits and `-._*` (Uri.encode would leave `(` `)` as they are). */
private fun queryEncode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/** Plex photo-transcoder URL for [path] at [width]x[height]; absolute URLs pass through. Shared with the screensaver, which has no client. */
fun plexImageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean = false): String? {
    if (path.isNullOrBlank()) return null
    if (path.startsWith("http")) return path
    return server.baseUrl + "/photo/:/transcode?width=$width&height=$height&minSize=1&upscale=1" +
        (if (png) "&format=png" else "") +
        "&url=" + Uri.encode(path) + "&X-Plex-Token=" + server.token
}
