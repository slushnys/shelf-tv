package dev.shelf.tv.seerr

import dev.shelf.tv.net.Http
import dev.shelf.tv.net.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A sign-in at one Seerr: the cookie goes to [base] and nowhere else, as every call takes its address from here. */
data class SeerrSession(val base: String, val cookie: String, val userId: Int, val userName: String)

/** An answer that is no success. [words] is what Seerr itself said, if it said anything. */
class SeerrException(val code: Int, val words: String?) : IOException("HTTP $code" + (words?.let { " ${it.take(80)}" } ?: ""))

/** The answer to a request: its HTTP [code], the made request's [status] (1 pending, 2 approved) and Seerr's [message]. */
class SeerrRequestAnswer(val code: Int, val status: Int?, val message: String?)

/** Seerr's API (Overseerr/Jellyseerr's successor) at a base address like `http://host:5055`. */
class SeerrClient {
    // No redirects: the cookie, and at sign-in the Plex token, go to the address the user saw and no further.
    private val http = Http.client.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
        .build()

    /** The probe of an address that may hold nothing. */
    private val probeHttp = http.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).callTimeout(3, TimeUnit.SECONDS)
        .build()

    /** Radarr deletes a film while Seerr's answer waits for it. */
    private val slowHttp = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
    private val jsonType = "application/json".toMediaType()

    private class Answer(val code: Int, val body: String, val cookies: List<String>)

    private suspend fun call(
        base: String, path: String, cookie: String?, method: String = "GET", body: String? = null, client: okhttp3.OkHttpClient = http,
    ): Answer {
        val req = Request.Builder().url("$base/api/v1$path").header("Accept", "application/json")
            .apply { if (cookie != null) header("Cookie", cookie) }
            .method(method, body?.toRequestBody(jsonType))
            .build()
        return client.await(req) { res -> Answer(res.code, res.body?.string() ?: "", res.headers("Set-Cookie")) }
    }

    private fun words(body: String): String? = runCatching {
        ((json.parseToJsonElement(body) as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull
    }.getOrNull()?.takeIf { it.isNotBlank() }?.take(200)

    private fun Answer.ok(): Answer = if (code in 200..299) this else throw SeerrException(code, words(body))

    private suspend fun <T> decode(serializer: KSerializer<T>, body: String): T =
        withContext(Dispatchers.Default) { json.decodeFromString(serializer, body) }

    private suspend fun <T> get(s: SeerrSession, path: String, serializer: KSerializer<T>): T =
        decode(serializer, call(s.base, path, s.cookie).ok().body)

    // ---------- without a sign-in ----------

    /** The version of the Seerr at [base]; throws when none answers there. */
    suspend fun version(base: String): String =
        decode(SeerrStatus.serializer(), call(base, "/status", null, client = probeHttp).ok().body).version
            ?: throw IOException("not a Seerr")

    suspend fun publicSettings(base: String): SeerrPublic =
        decode(SeerrPublic.serializer(), call(base, "/settings/public", null, client = probeHttp).ok().body)

    // ---------- sign-in ----------

    /** Signs in with the Plex account: Seerr keeps [plexToken] for that user. */
    suspend fun signIn(base: String, plexToken: String): SeerrSession {
        val body = buildJsonObject { put("authToken", plexToken) }.toString()
        val answer = call(base, "/auth/plex", null, "POST", body).ok()
        val user = decode(SeerrUser.serializer(), answer.body)
        val cookie = parseSessionCookie(answer.cookies) ?: throw IOException("no session cookie")
        return SeerrSession(base, cookie, user.id, user.displayName)
    }

    // ---------- with one ----------

    suspend fun movie(s: SeerrSession, tmdb: Int): SeerrTitle = get(s, "/movie/$tmdb", SeerrTitle.serializer())

    suspend fun tv(s: SeerrSession, tmdb: Int): SeerrTitle = get(s, "/tv/$tmdb", SeerrTitle.serializer())

    /** Everything Seerr has in [filter] ("processing", "pending"), most recently changed first. */
    suspend fun media(s: SeerrSession, filter: String): List<SeerrMediaInfo> =
        get(s, "/media?filter=$filter&take=100&sort=modified", SeerrMediaList.serializer()).results

    /**
     * Asks for a title in the default quality (no 4K or profile is named: that is the owner's choice). [serverId] only where
     * Seerr has no default server ([requestServer]). A 403 throws (signed out, not permitted, quota, blocklist: [SeerrException.words]).
     */
    suspend fun request(s: SeerrSession, show: Boolean, tmdb: Int, seasons: List<Int>?, tvdb: Int?, serverId: Int? = null): SeerrRequestAnswer {
        val answer = call(s.base, "/request", s.cookie, "POST", requestBody(show, tmdb, seasons, tvdb, serverId))
        if (answer.code != 409 && answer.code !in 200..299) throw SeerrException(answer.code, words(answer.body))
        val status = runCatching {
            ((json.parseToJsonElement(answer.body) as? JsonObject)?.get("status") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        }.getOrNull()
        return SeerrRequestAnswer(answer.code, status, words(answer.body))
    }

    /**
     * Has Radarr remove the film of Seerr's row [mediaId], its file and folder with it. The one call of Shelf that deletes
     * anything: only FilmDeletion makes it.
     */
    suspend fun deleteFilmFile(s: SeerrSession, mediaId: Int) {
        call(s.base, "/media/$mediaId/file?is4k=false", s.cookie, "DELETE", client = slowHttp).ok()
    }

    /**
     * Sets Seerr's row [mediaId] back to "unknown" and returns it as it is then. Radarr is not told and no file is touched; a
     * request for the title goes to Radarr again after it. Only a press on Download makes this call (WatchlistStore).
     */
    suspend fun forgetRow(s: SeerrSession, mediaId: Int): SeerrMediaInfo =
        decode(SeerrMediaInfo.serializer(), call(s.base, "/media/$mediaId/unknown", s.cookie, "POST", """{"is4k":false}""").ok().body)

    suspend fun userSettings(s: SeerrSession): JsonObject =
        json.parseToJsonElement(call(s.base, "/user/${s.userId}/settings/main", s.cookie).ok().body) as? JsonObject
            ?: throw IOException("no settings")

    suspend fun saveUserSettings(s: SeerrSession, settings: JsonObject) {
        call(s.base, "/user/${s.userId}/settings/main", s.cookie, "POST", settings.toString()).ok()
    }

    /** [kind]: "radarr" or "sonarr". */
    suspend fun services(s: SeerrSession, kind: String): List<SeerrService> =
        get(s, "/service/$kind", ListSerializer(SeerrService.serializer()))

    suspend fun service(s: SeerrSession, kind: String, id: Int): SeerrServiceDetail =
        get(s, "/service/$kind/$id", SeerrServiceDetail.serializer())
}

fun requestBody(show: Boolean, tmdb: Int, seasons: List<Int>?, tvdb: Int?, serverId: Int? = null): String = buildJsonObject {
    put("mediaType", if (show) "tv" else "movie")
    put("mediaId", tmdb)
    if (show) {
        if (seasons != null) put("seasons", JsonArray(seasons.map { JsonPrimitive(it) })) else put("seasons", "all")
        if (tvdb != null) put("tvdbId", tvdb)
    }
    if (serverId != null) {
        put("is4k", false)
        put("serverId", serverId)
    }
}.toString()

/** Seerr's session cookie ("connect.sid=...") of the answer's Set-Cookie headers, without its attributes. */
fun parseSessionCookie(setCookie: List<String>): String? =
    setCookie.map { it.substringBefore(';').trim() }.firstOrNull { it.startsWith("connect.sid=") && it.length > "connect.sid=".length }

/**
 * The host to look for Seerr on: the media server's own at [baseUrl], when it is on the home network. A plex.direct name
 * carries the address ("192-168-1-50.<hash>.plex.direct"). Anything else is null: nothing is probed out there.
 */
fun lanHost(baseUrl: String): String? {
    var host = baseUrl.substringAfter("://").substringBefore('/').substringAfterLast('@')
    if (host.startsWith("[")) return null // IPv6
    host = host.substringBefore(':').lowercase()
    if (host.endsWith(".plex.direct")) host = host.substringBefore('.').replace('-', '.')
    if (host.isEmpty()) return null
    val octets = host.split('.').map { it.toIntOrNull() }
    if (octets.all { it != null }) {
        if (octets.size != 4 || octets.any { it!! !in 0..255 }) return null
        val (a, b) = octets[0]!! to octets[1]!!
        return host.takeIf { a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) }
    }
    return host.takeIf { '.' !in it || it.endsWith(".local") || it.endsWith(".lan") }
}

/** A typed address as Seerr's base: http unless a scheme was typed, port 5055 unless one was (or a scheme was). */
fun normalizeSeerrAddress(input: String): String? {
    var s = input.trim().substringBefore('#').substringBefore('?').trimEnd('/')
    if (s.isEmpty()) return null
    val schemeTyped = s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)
    if (!schemeTyped) s = "http://$s"
    s = s.replace(Regex("/(api/v1|login)$", RegexOption.IGNORE_CASE), "").trimEnd('/')
    val hostPort = s.substringAfter("://").substringBefore('/')
    if (hostPort.isEmpty() || hostPort.any { it.isWhitespace() }) return null
    if (!schemeTyped && !Regex(":\\d+$").containsMatchIn(hostPort)) {
        val path = s.substringAfter("://").substringAfter('/', "")
        s = "http://$hostPort:5055" + (if (path.isEmpty()) "" else "/$path")
    }
    return s
}

/** The host of a base address, as the screen names it. */
fun hostOf(base: String): String = base.substringAfter("://").substringBefore('/').substringBefore(':')
