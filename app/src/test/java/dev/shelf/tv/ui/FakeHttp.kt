package dev.shelf.tv.ui

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A request as the pretend server got it. */
class Asked(val method: String, val path: String, val headers: Map<String, String>, val body: String)

class Reply(val code: Int = 200, val body: String = "", val headers: List<Pair<String, String>> = emptyList())

/**
 * Answers for [FakeHttp] by what the path contains (the first route that fits), each route's played in order and the last one
 * repeated: one section that fails, a 503 that turns into a 200, a second page that never comes. Anything else is a 404.
 */
class Script(vararg routes: Pair<String, List<Reply>>) : (Asked) -> Reply {
    private val routes = routes.map { (part, replies) -> part to ArrayDeque(replies) }
    @Synchronized override fun invoke(r: Asked): Reply {
        val replies = routes.firstOrNull { it.first in r.path }?.second ?: return Reply(404)
        return if (replies.size > 1) replies.removeFirst() else replies.first()
    }
}

/** The smallest HTTP server that can play Plex's online service, a media server and Seerr for the store's tests. */
class FakeHttp(private val handle: (Asked) -> Reply) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${socket.localPort}"
    val asked = CopyOnWriteArrayList<Asked>()

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        client.use { c ->
                            val input = BufferedInputStream(c.getInputStream())
                            val (method, path) = input.line().split(' ').let { it[0] to it[1] }
                            val headers = HashMap<String, String>()
                            while (true) {
                                val line = input.line()
                                if (line.isEmpty()) break
                                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                            }
                            val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
                            var read = 0
                            while (read < body.size) read += input.read(body, read, body.size - read).also { if (it < 0) error("cut short") }
                            val request = Asked(method, path, headers, String(body))
                            asked += request
                            val reply = handle(request)
                            val bytes = if (reply.code == 304) ByteArray(0) else reply.body.toByteArray()
                            val head = "HTTP/1.1 ${reply.code} X\r\n" + reply.headers.joinToString("") { "${it.first}: ${it.second}\r\n" } +
                                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                            c.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
                        }
                    }
                }
            }
        }
    }

    private fun InputStream.line(): String = buildString {
        while (true) {
            val c = read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) append(c.toChar())
        }
    }

    override fun close() = socket.close()
}
