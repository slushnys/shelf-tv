package dev.shelf.tv.plex

import android.net.Uri
import android.os.Build
import dev.shelf.tv.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class PlexClient(private val clientId: String) {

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
                reachable?.let { PlexServer(res.clientIdentifier, res.name, it.uri.trimEnd('/'), token) }
            }
        }.awaitAll().filterNotNull()
    }

    // ---------- media server ----------

    private suspend fun container(server: PlexServer, path: String): MediaContainer {
        val body = get(server.baseUrl + path, server.token)
        // Off the main thread: a whole library is several MB of JSON.
        return withContext(Dispatchers.Default) { json.decodeFromString(MediaContainerEnvelope.serializer(), body).container }
    }

    suspend fun continueWatching(server: PlexServer): List<PlexItem> {
        val hub = runCatching {
            container(server, "/hubs/continueWatching/items?X-Plex-Container-Size=30").metadata
        }.getOrNull()
        if (!hub.isNullOrEmpty()) return hub
        return container(server, "/library/onDeck?X-Plex-Container-Size=30").metadata
    }

    suspend fun sections(server: PlexServer): List<PlexSection> =
        container(server, "/library/sections").directories.filter { it.type == "movie" || it.type == "show" }

    suspend fun recentlyAdded(server: PlexServer, section: PlexSection, count: Int = 24): List<PlexItem> =
        container(
            server,
            "/library/sections/${section.key}/all?sort=addedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=$count",
        ).metadata

    suspend fun all(server: PlexServer, section: PlexSection, sort: String): List<PlexItem> =
        container(
            server,
            "/library/sections/${section.key}/all?sort=$sort&X-Plex-Container-Start=0&X-Plex-Container-Size=5000",
        ).metadata

    suspend fun allPage(server: PlexServer, section: PlexSection, sort: String, start: Int, size: Int): LibraryPage {
        val c = container(
            server,
            "/library/sections/${section.key}/all?sort=$sort&X-Plex-Container-Start=$start&X-Plex-Container-Size=$size",
        )
        return LibraryPage(c.metadata, c.totalSize ?: (start + c.metadata.size))
    }

    suspend fun metadata(server: PlexServer, ratingKey: String): PlexItem? =
        container(server, "/library/metadata/$ratingKey?includeOnDeck=1").metadata.firstOrNull()

    /** Full metadata of several items in one request: Plex takes a comma-separated list of ratingKeys. */
    suspend fun metadataBatch(server: PlexServer, ratingKeys: List<String>): List<PlexItem> =
        container(server, "/library/metadata/${ratingKeys.joinToString(",")}").metadata

    suspend fun children(server: PlexServer, ratingKey: String): List<PlexItem> =
        container(server, "/library/metadata/$ratingKey/children").metadata

    fun imageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean = false): String? =
        plexImageUrl(server, path, width, height, png)

    /** Full metadata incl. media parts/streams and intro/credit markers, for playback. */
    suspend fun playable(server: PlexServer, ratingKey: String): PlexItem? =
        container(server, "/library/metadata/$ratingKey?includeMarkers=1&includeChapters=0").metadata.firstOrNull()

    /**
     * Trailer from Plex's online metadata service (what the official apps play when the
     * library has no local extras). [guid] is the item's "plex://movie|show/<id>".
     */
    suspend fun onlineTrailer(accountToken: String, guid: String): String? {
        val id = guid.takeIf { it.startsWith("plex://") }?.substringAfterLast('/') ?: return null
        val body = get("https://metadata.provider.plex.tv/library/metadata/$id/extras", accountToken)
        val items = json.parseToJsonElement(body).jsonObject["MediaContainer"]?.jsonObject?.get("Metadata")?.jsonArray
            ?: return null
        fun field(o: kotlinx.serialization.json.JsonObject, k: String) = o[k]?.jsonPrimitive?.contentOrNull
        val objs = items.map { it.jsonObject }
        val trailer = objs.firstOrNull { field(it, "subtype") == "trailer" && field(it, "title")?.contains("Trailer", true) == true }
            ?: objs.firstOrNull { field(it, "subtype") == "trailer" }
            ?: return null
        return trailer["Media"]?.jsonArray?.firstOrNull()?.jsonObject?.let { field(it, "url") }
    }

    suspend fun extras(server: PlexServer, ratingKey: String): List<PlexItem> =
        container(server, "/library/metadata/$ratingKey/extras").metadata

    suspend fun search(server: PlexServer, query: String): List<PlexItem> {
        val hubs = container(server, "/hubs/search?query=${Uri.encode(query)}&limit=30&includeCollections=0").hubs
        return hubs.flatMap { it.metadata }.filter { it.isMovie || it.isShow || it.isEpisode }
    }

    private suspend fun send(server: PlexServer, method: String, path: String) {
        val req = Request.Builder().url(server.baseUrl + path).plexHeaders(server.token)
            .method(method, if (method == "GET") null else ByteArray(0).toRequestBody())
            .build()
        http.run(req) { res -> if (!res.isSuccessful) throw PlexHttpException(res.code, path) }
    }

    suspend fun markWatched(server: PlexServer, ratingKey: String) =
        send(server, "GET", "/:/scrobble?identifier=com.plexapp.plugins.library&key=$ratingKey")

    suspend fun markUnwatched(server: PlexServer, ratingKey: String) =
        send(server, "GET", "/:/unscrobble?identifier=com.plexapp.plugins.library&key=$ratingKey")

    suspend fun removeFromContinueWatching(server: PlexServer, ratingKey: String) =
        send(server, "PUT", "/actions/removeFromContinueWatching?ratingKey=$ratingKey")

    /** Reports playback position so Plex (and every other device) resumes from here. */
    suspend fun timeline(server: PlexServer, item: PlexItem, state: String, timeMs: Long, durationMs: Long) =
        send(
            server, "GET",
            "/:/timeline?ratingKey=${item.ratingKey}&key=${Uri.encode("/library/metadata/" + item.ratingKey)}" +
                "&state=$state&time=$timeMs&duration=$durationMs&identifier=com.plexapp.plugins.library",
        )

    fun directPlayUrl(server: PlexServer, part: PlexPart): String =
        server.baseUrl + part.key + "?X-Plex-Token=" + server.token

    /** Server-side remux/transcode to HLS for files the TV can't play directly. */
    fun transcodeUrl(server: PlexServer, item: PlexItem, offsetMs: Long, session: String): String =
        server.baseUrl + "/video/:/transcode/universal/start.m3u8" +
            "?path=" + Uri.encode("/library/metadata/" + item.ratingKey) +
            "&mediaIndex=0&partIndex=0&protocol=hls&fastSeek=1&directPlay=0&directStream=1" +
            "&directStreamAudio=1&videoQuality=100&maxVideoBitrate=40000&subtitles=auto" +
            "&offset=" + (offsetMs / 1000) + "&session=" + session +
            "&X-Plex-Session-Identifier=" + session +
            "&X-Plex-Client-Identifier=" + Uri.encode(clientId) +
            "&X-Plex-Product=Shelf&X-Plex-Platform=Android&X-Plex-Version=1.0" +
            "&X-Plex-Token=" + server.token

    /** Ends the transcode [session] a player has left: the server stops converting now instead of when it times out. */
    suspend fun stopTranscode(server: PlexServer, session: String) =
        send(server, "GET", "/video/:/transcode/universal/stop?session=" + Uri.encode(session))

    /** Plex's pre-generated scrub thumbnails (BIF), if the server made them for this part. */
    suspend fun scrubIndex(server: PlexServer, part: PlexPart): BifIndex? {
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
    suspend fun setStreams(server: PlexServer, partId: Long, audioStreamId: Long?, subtitleStreamId: Long?) {
        val q = buildList {
            add("allParts=1")
            audioStreamId?.let { add("audioStreamID=$it") }
            subtitleStreamId?.let { add("subtitleStreamID=$it") }
        }.joinToString("&")
        send(server, "PUT", "/library/parts/$partId?$q")
    }

    fun subtitleUrl(server: PlexServer, stream: PlexStream): String? =
        stream.key?.let { server.baseUrl + it + "?X-Plex-Token=" + server.token }

    /**
     * Server push events (playback started/stopped, library changes). [onEvent] is called with
     * the notification type; the socket reconnects are the caller's job via [onClosed].
     */
    fun notifications(server: PlexServer, onEvent: (type: String, raw: String) -> Unit, onClosed: () -> Unit): okhttp3.WebSocket {
        val wsUrl = server.baseUrl.replaceFirst("http", "ws") + "/:/websockets/notifications?X-Plex-Token=" + server.token
        val req = Request.Builder().url(wsUrl).plexHeaders(server.token).build()
        return wsHttp.newWebSocket(req, object : okhttp3.WebSocketListener() {
            override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                val type = Regex("\"type\"\\s*:\\s*\"([a-zA-Z]+)\"").find(text)?.groupValues?.get(1) ?: return
                onEvent(type, text)
            }
            override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) = onClosed()
            override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) = onClosed()
        })
    }
}

class PlexHttpException(val code: Int, url: String) : IOException("HTTP $code for ${url.substringBefore('?')}")

/** Plex photo-transcoder URL for [path] at [width]x[height]; absolute URLs pass through. Shared with the screensaver, which has no client. */
fun plexImageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean = false): String? {
    if (path.isNullOrBlank()) return null
    if (path.startsWith("http")) return path
    return server.baseUrl + "/photo/:/transcode?width=$width&height=$height&minSize=1&upscale=1" +
        (if (png) "&format=png" else "") +
        "&url=" + Uri.encode(path) + "&X-Plex-Token=" + server.token
}
