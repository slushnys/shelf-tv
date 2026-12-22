package dev.shelf.tv.server

import android.util.Log
import dev.shelf.tv.net.Http
import dev.shelf.tv.net.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * A media server found on the LAN: [kind] is ServerKind, [id] the server's own (Jellyfin's Id, Plex's machineIdentifier),
 * [address] its base URL. [reached]: the address answered the TCP probe (a UDP reply's address is what the server says of itself).
 */
data class FoundServer(val kind: String, val id: String, val name: String, val address: String, val reached: Boolean = false)

/** True when base URLs [a] and [b] are one address: the same text, whatever the case or a trailing slash. */
fun sameAddress(a: String, b: String): Boolean = a.trim().trimEnd('/').equals(b.trim().trimEnd('/'), ignoreCase = true)

/** What the first run does with what the scan found. */
sealed interface DiscoveryChoice {
    /** Nothing found: the user types an address or signs in to a Plex account. */
    data object None : DiscoveryChoice
    /** Exactly one server: it is the default (it still needs a sign-in). */
    data class Only(val server: FoundServer) : DiscoveryChoice
    /** Several: the user picks one. */
    data class Pick(val servers: List<FoundServer>) : DiscoveryChoice
}

fun discoveryChoice(found: List<FoundServer>): DiscoveryChoice = when (found.size) {
    0 -> DiscoveryChoice.None
    1 -> DiscoveryChoice.Only(found.single())
    else -> DiscoveryChoice.Pick(found)
}

/**
 * One entry per server (kind and id), in the order first found, Jellyfin before Plex when both are there. Its address is one
 * the TCP probe reached when there is one (a Jellyfin UDP reply names the address the server thinks it has, which may not
 * be reachable from here); its name the first that is not a placeholder (a Plex server's HTTP probe has no name, its GDM answer has).
 */
fun dedupeServers(found: List<FoundServer>): List<FoundServer> =
    found.groupBy { f -> f.kind to f.id }.values
        .map { same ->
            val at = same.firstOrNull { f -> f.reached } ?: same.first()
            val named = same.firstOrNull { f -> !f.name.startsWith(PLACEHOLDER_PREFIX) } ?: at
            at.copy(name = named.name)
        }
        .sortedBy { f -> if (f.kind == ServerKind.JELLYFIN) 0 else 1 }

/** The name a Plex server found by its HTTP probe gets ("Plex on 192.168.1.50"): no name is in /identity. */
private const val PLACEHOLDER_PREFIX = "Plex on "

private val json = Json { ignoreUnknownKeys = true }

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content

/** Jellyfin's /System/Info/Public at [address]: a Jellyfin server, or null for anything else. */
fun parseJellyfinPublicInfo(body: String, address: String): FoundServer? = runCatching {
    val o = json.parseToJsonElement(body).jsonObject
    val id = o.str("Id")?.takeIf { s -> s.isNotBlank() } ?: return null
    if (o.str("ProductName")?.contains("Jellyfin", ignoreCase = true) == false) return null
    FoundServer(ServerKind.JELLYFIN, id, o.str("ServerName") ?: "Jellyfin", address)
}.getOrNull()

/** The answer to Jellyfin's UDP "Who is JellyfinServer?": `{"Address":"http://…:8096","Id":"…","Name":"…"}`. */
fun parseJellyfinDiscoveryReply(body: String): FoundServer? = runCatching {
    val o = json.parseToJsonElement(body).jsonObject
    val id = o.str("Id")?.takeIf { s -> s.isNotBlank() } ?: return null
    val address = o.str("Address")?.trimEnd('/') ?: return null
    FoundServer(ServerKind.JELLYFIN, id, o.str("Name") ?: "Jellyfin", address)
}.getOrNull()

/** Plex's /identity (XML, or JSON when asked for it): its machineIdentifier. */
fun parsePlexIdentity(body: String, address: String): FoundServer? {
    val id = Regex("machineIdentifier\"?\\s*[=:]\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)?.takeIf { s -> s.isNotBlank() } ?: return null
    return FoundServer(ServerKind.PLEX, id, PLACEHOLDER_PREFIX + address.substringAfter("://").substringBefore(':'), address)
}

/** An answer to Plex's GDM search (UDP 32414): HTTP-style headers with Resource-Identifier, Name and Port; [fromIp] sent it. */
fun parseGdmReply(text: String, fromIp: String): FoundServer? {
    val headers = text.lines().mapNotNull { l -> l.indexOf(':').takeIf { i -> i > 0 }?.let { i -> l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim() } }.toMap()
    if (headers["content-type"]?.contains("plex/media-server") == false) return null
    val id = headers["resource-identifier"]?.takeIf { s -> s.isNotBlank() } ?: return null
    val port = headers["port"]?.toIntOrNull() ?: 32400
    return FoundServer(ServerKind.PLEX, id, headers["name"]?.takeIf { s -> s.isNotBlank() } ?: (PLACEHOLDER_PREFIX + fromIp), "http://$fromIp:$port")
}

/**
 * The probes worth a second, slower try after the scan: every host where one kind of server was found ([found], by the
 * TCP probe or a UDP answer) and the other was not, on the other kind's port. A server's probe can miss under load (one
 * 300 ms connect, one identity request), and both servers often share a host.
 */
fun reprobeTargets(found: List<FoundServer>): List<Pair<String, Int>> {
    fun host(f: FoundServer) = f.address.substringAfter("://").substringBefore('/').substringBeforeLast(':')
    val kinds = found.groupBy(::host).mapValues { (_, l) -> l.map { f -> f.kind }.toSet() }
    return kinds.flatMap { (h, k) ->
        listOfNotNull(
            (h to 32400).takeIf { ServerKind.PLEX !in k },
            (h to 8096).takeIf { ServerKind.JELLYFIN !in k },
        )
    }.filter { (h, _) -> h.isNotBlank() }
}

/** The other hosts of [own]'s /24 (a.b.c.1 to .254): the scan stays this small whatever the real prefix is. */
fun scanTargets(own: String): List<String> {
    val parts = own.split('.')
    if (parts.size != 4 || parts.any { p -> p.toIntOrNull() !in 0..255 }) return emptyList()
    val head = parts.take(3).joinToString(".")
    return (1..254).map { i -> "$head.$i" }.filter { ip -> ip != own }
}

/**
 * Finds Jellyfin and Plex servers on the LAN without multicast alone (a Jellyfin server bound to one address does not answer
 * its broadcast): a TCP probe of ports 8096 and 32400 on every host of the TV's /24 (300 ms connect, [PARALLEL] at a time),
 * then the server's own unauthenticated identity on each open port, together with Jellyfin's UDP broadcast and Plex's GDM.
 * Takes a few seconds; never on the main thread.
 */
object Discovery {
    private const val TAG = "Shelf"
    private const val PARALLEL = 64
    private const val CONNECT_MS = 300
    private const val REPROBE_CONNECT_MS = 1500
    private const val UDP_WAIT_MS = 1500
    /** The UDP question goes out a second time this long after the first (a datagram can be lost). */
    private const val UDP_RESEND_MS = 500

    private val probeHttp = Http.client.newBuilder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    /** An identity answer is a few hundred bytes: anything longer is cut there (some other service on the port). */
    private const val MAX_BODY = 64L * 1024

    suspend fun scan(): List<FoundServer> = withContext(Dispatchers.IO) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val own = ownIpv4()
        if (own == null) {
            Log.w(TAG, "discovery: no IPv4 address")
            return@withContext emptyList()
        }
        val io = Dispatchers.IO.limitedParallelism(PARALLEL)
        val found = coroutineScope {
            val udp = listOf(async { jellyfinBroadcast(own) }, async { plexGdm() })
            val tcp = scanTargets(own).flatMap { ip -> listOf(ip to 8096, ip to 32400) }.map { (ip, port) ->
                async(io) { if (portOpen(ip, port)) identify(ip, port) else null }
            }
            udp.awaitAll().flatten() + tcp.awaitAll().filterNotNull()
        }
        // A probe that missed on a host where the other server answered: once more, with time to spare.
        val again = coroutineScope {
            reprobeTargets(found).map { (ip, port) -> async(io) { if (portOpen(ip, port, REPROBE_CONNECT_MS)) identify(ip, port) else null } }
                .awaitAll().filterNotNull()
        }
        if (again.isNotEmpty()) Log.i(TAG, "discovery: found again on a second probe: " + again.joinToString { f -> "${f.kind} ${f.address}" })
        dedupeServers(found + again).also { r ->
            Log.i(TAG, "discovery: ${r.size} server(s) in ${android.os.SystemClock.elapsedRealtime() - t0} ms from $own: " +
                r.joinToString { f -> "${f.kind} ${f.name} ${f.address}" })
        }
    }

    /** The TV's own site-local IPv4 address (Wi-Fi or Ethernet). */
    private fun ownIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { n -> n.isUp && !n.isLoopback }
            .flatMap { n -> n.inetAddresses.toList() }
            .firstOrNull { a -> a is Inet4Address && a.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun portOpen(ip: String, port: Int, timeoutMs: Int = CONNECT_MS): Boolean = try {
        Socket().use { s -> s.connect(InetSocketAddress(ip, port), timeoutMs); true }
    } catch (e: Exception) {
        false
    }

    private suspend fun identify(ip: String, port: Int): FoundServer? {
        val address = "http://$ip:$port"
        val url = if (port == 32400) "$address/identity" else "$address/System/Info/Public"
        return try {
            val body = probeHttp.await(Request.Builder().url(url).header("Accept", "application/json").build()) { res ->
                if (res.isSuccessful) res.peekBody(MAX_BODY).string() else null
            } ?: return null
            (if (port == 32400) parsePlexIdentity(body, address) else parseJellyfinPublicInfo(body, address))?.copy(reached = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Jellyfin's discovery on UDP 7359, to the subnet's and the general broadcast address. */
    private fun jellyfinBroadcast(own: String): List<FoundServer> = udpAsk(
        "Who is JellyfinServer?".toByteArray(),
        listOf(own.substringBeforeLast('.') + ".255", "255.255.255.255"), 7359,
    ) { text, _ -> parseJellyfinDiscoveryReply(text) }

    /** Plex's GDM search on UDP 32414: multicast and broadcast. */
    private fun plexGdm(): List<FoundServer> = udpAsk(
        "M-SEARCH * HTTP/1.1\r\n\r\n".toByteArray(), listOf("239.0.0.250", "255.255.255.255"), 32414,
    ) { text, from -> parseGdmReply(text, from) }

    private fun udpAsk(message: ByteArray, to: List<String>, port: Int, parse: (String, String) -> FoundServer?): List<FoundServer> {
        val out = ArrayList<FoundServer>()
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                fun ask() { for (host in to) { val _ = runCatching { socket.send(DatagramPacket(message, message.size, InetAddress.getByName(host), port)) } } }
                ask()
                val start = System.currentTimeMillis()
                val end = start + UDP_WAIT_MS
                var resendAt = start + UDP_RESEND_MS // asked twice: the answers are deduped
                val buf = ByteArray(4096)
                while (true) {
                    val now = System.currentTimeMillis()
                    if (now >= end) break
                    if (resendAt in 1..now) { ask(); resendAt = 0L }
                    socket.soTimeout = ((if (resendAt > 0) minOf(end, resendAt) else end) - now).toInt().coerceAtLeast(1)
                    val p = DatagramPacket(buf, buf.size)
                    try { socket.receive(p) } catch (e: SocketTimeoutException) { continue }
                    parse(String(p.data, 0, p.length), p.address.hostAddress ?: continue)?.let(out::add)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "discovery: udp $port: ${safeError(e)}")
        }
        return out
    }
}
