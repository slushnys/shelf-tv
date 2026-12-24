package dev.shelf.tv.plex

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import dev.shelf.tv.ui.isRefusalStatus
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Reads a big file over several HTTP range requests at once.
 *
 * On lossy, high-latency Wi-Fi (2.4 GHz, ~90 ms round trips) one TCP connection stalls far
 * below the link rate; keeping [parallel] chunks in flight multiplies real throughput. The
 * reader consumes chunks strictly in order, so ExoPlayer still sees a plain sequential stream.
 *
 * Chunks stream into pooled buffers and the reader takes bytes as they land, so the first bytes
 * of an open() don't wait for a whole chunk. After each open() the chunks start small and grow
 * to [chunkSize] ([firstChunk], x2, ...): the head of the line stays short and doesn't have to
 * share the link with big siblings, and a seek that only reads an index (MKV Cues, MP4 moov)
 * doesn't pull megabytes it then throws away.
 */
@UnstableApi
class ParallelHttpDataSource(
    private val client: OkHttpClient,
    private val chunkSize: Int = 4 shl 20,
    private val parallel: Int = 4,
    private val firstChunk: Int = 256 shl 10,
) : BaseDataSource(/* isNetwork = */ true) {

    /** One ranged GET, streamed into [buf]. Download side fills it, the reader side drains it. */
    private class Chunk(val start: Long, val size: Int, val buf: ByteArray, val attempt: Int) {
        val lock = ReentrantLock()
        val changed: Condition = lock.newCondition()
        @Volatile var call: Call? = null
        @Volatile var done = false   // the download thread is finished with [buf] for good

        // Guarded by [lock].
        var written = 0              // bytes of [buf] filled so far
        var expected = size          // bytes this chunk will deliver; shrinks when the server clamps at EOF
        var headers = false          // response headers are in ([total], [expected] are valid)
        var total = -1L              // full file length, if the headers said
        var error: IOException? = null
        var abandoned = false        // the reader let go of it
        var waiting = false          // the reader is blocked on [changed]
    }

    private var uri: Uri? = null
    private var dataSpec: DataSpec? = null
    private var total = C.LENGTH_UNSET.toLong() // full file length
    private var end = 0L                         // exclusive end of the range we must serve
    private var nextToFetch = 0L
    private var chunkIndex = 0                   // chunks scheduled since open(): drives the ramp-up
    private val inFlight = ArrayDeque<Chunk>()   // first = the chunk being read
    private var readPos = 0                      // bytes of the first chunk already handed out
    private var remaining = 0L
    private var opened = false

    // Full-size buffers, reused across chunks and opens: no 4 MB allocation per chunk.
    private val pool = ArrayDeque<ByteArray>()

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val start = dataSpec.position
        val unset = C.LENGTH_UNSET.toLong()
        val asked = if (dataSpec.length != unset) start + dataSpec.length else unset
        chunkIndex = 0
        readPos = 0
        nextToFetch = start
        try {
            if (total == unset && (asked == unset || asked > start)) {
                // First open: the first chunk's response headers carry the file length
                // (Content-Range), so there is no separate probe round trip before the data.
                schedule(if (asked != unset) asked else Long.MAX_VALUE)
                val first = inFlight.first
                awaitHeaders(first, dataSpec)
                first.lock.withLock { total = first.total; nextToFetch = start + first.expected }
                if (total < 0) {
                    total = unset
                    throw openFailed(dataSpec, IOException("unknown length"))
                }
            }
            // Still unknown here only for an empty bounded request, which needs no length.
            end = if (total == unset) asked else if (asked != unset) minOf(asked, total) else total
            if (start > end) throw HttpDataSource.HttpDataSourceException(
                dataSpec, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
            if (end <= start) releaseAll()
        } catch (e: Exception) {
            releaseAll()
            throw e
        }
        remaining = end - start
        topUp()
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        while (true) {
            topUp() // keep the pipeline full
            val head = inFlight.peekFirst() ?: return C.RESULT_END_OF_INPUT
            val avail = awaitData(head)
            when {
                avail == EXHAUSTED -> { inFlight.pollFirst(); abandon(head); readPos = 0 }
                avail == FAILED -> retry(head)
                else -> {
                    val n = minOf(length.toLong(), avail.toLong(), remaining).toInt()
                    System.arraycopy(head.buf, readPos, buffer, offset, n)
                    readPos += n
                    remaining -= n
                    bytesTransferred(n)
                    return n
                }
            }
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        releaseAll()
        if (opened) { opened = false; transferEnded() }
    }

    // ---- scheduling ----

    private fun releaseAll() {
        inFlight.forEach { abandon(it) }
        inFlight.clear()
        readPos = 0
    }

    /** Starts chunks while the window has room: [parallel] downloading at once, one more being read. */
    private fun topUp() {
        while (nextToFetch < end && inFlight.size <= parallel && inFlight.count { !it.done } < parallel) schedule(end)
    }

    private fun schedule(limit: Long) {
        val from = nextToFetch
        val ramp = if (chunkIndex >= 5) chunkSize.toLong() else minOf(chunkSize.toLong(), firstChunk.toLong() shl chunkIndex)
        val len = minOf(ramp, limit - from).toInt()
        if (len <= 0) return
        chunkIndex++
        nextToFetch = from + len
        val c = Chunk(from, len, acquire(), 0)
        inFlight.addLast(c)
        launch(c)
    }

    private fun acquire(): ByteArray = synchronized(pool) { pool.pollFirst() } ?: ByteArray(chunkSize)

    private fun recycle(b: ByteArray) = synchronized(pool) { if (pool.size < parallel + 2) pool.addLast(b) }

    /** The reader is done with [c]: stop its download and give the buffer back once nothing can write to it. */
    private fun abandon(c: Chunk) {
        c.call?.cancel()
        val free = c.lock.withLock { c.abandoned = true; c.done }
        if (free) recycle(c.buf)
    }

    // ---- download side (OkHttp dispatcher threads) ----

    private fun request(from: Long, to: Long): Request {
        val spec = dataSpec!!
        val b = Request.Builder().url(spec.uri.toString()).header("Range", "bytes=$from-$to")
        spec.httpRequestHeaders.forEach { (k, v) -> b.header(k, v) }
        return b.build()
    }

    private fun launch(c: Chunk) {
        val call = client.newCall(request(c.start, c.start + c.size - 1))
        c.call = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { finish(c, e) }
            override fun onResponse(call: Call, response: Response) {
                var failure: IOException? = null
                try {
                    response.use { download(c, it) }
                } catch (e: IOException) {
                    failure = e
                } catch (e: RuntimeException) {
                    failure = IOException(e)
                }
                finish(c, failure)
            }
        })
    }

    private fun download(c: Chunk, r: Response) {
        var want = c.size
        var total = -1L
        var skip = 0L
        when (r.code) {
            206 -> {
                // "bytes a-b/total": the server clamps b at the end of the file.
                val cr = r.header("Content-Range")
                total = cr?.substringAfter('/', "")?.toLongOrNull() ?: -1L
                val range = cr?.substringAfter(' ', "")?.substringBefore('/')
                val a = range?.substringBefore('-')?.toLongOrNull()
                val b = range?.substringAfter('-', "")?.toLongOrNull()
                if (a != null && a != c.start) throw IOException("Content-Range $cr for bytes from ${c.start}")
                if (b != null) want = minOf(c.size.toLong(), b - c.start + 1).toInt().coerceAtLeast(0)
            }
            200 -> {
                // The server ignored the range and sends the whole file: skip to our slice.
                total = r.body?.contentLength() ?: -1L
                skip = c.start
                if (total >= 0) want = minOf(c.size.toLong(), total - c.start).toInt().coerceAtLeast(0)
            }
            // Range starts at/after EOF: "Content-Range: bytes */total". Nothing to read.
            416 -> { total = r.header("Content-Range")?.substringAfter('/', "")?.toLongOrNull() ?: -1L; want = 0 }
            // The status itself, not a lost connection: the player tells a refusal (4xx) from a server worth asking again by it.
            else -> throw HttpDataSource.InvalidResponseCodeException(r.code, r.message, null, r.headers.toMultimap(), dataSpec!!, ByteArray(0))
        }
        c.lock.withLock { c.total = total; c.expected = want; c.headers = true; c.changed.signalAll() }
        if (want == 0) return
        val src = (r.body ?: throw IOException("empty body")).source()
        if (skip > 0) src.skip(skip)
        var got = 0
        while (got < want) {
            val n = src.read(c.buf, got, want - got)
            if (n < 0) throw EOFException("chunk ended at $got of $want bytes")
            got += n
            c.lock.withLock { c.written = got; if (c.waiting) c.changed.signalAll() }
        }
    }

    private fun finish(c: Chunk, failure: IOException?) {
        val free = c.lock.withLock {
            if (failure != null && c.error == null) c.error = failure
            c.done = true
            c.changed.signalAll()
            c.abandoned
        }
        if (free) recycle(c.buf)
    }

    // ---- reader side (the loader thread) ----

    /** Bytes of [c] ready to hand out, [EXHAUSTED] when all of it has been, [FAILED] when it needs a retry. */
    private fun awaitData(c: Chunk): Int {
        var nanos = TimeUnit.SECONDS.toNanos(30)
        try {
            c.lock.withLock {
                while (true) {
                    val avail = c.written - readPos
                    if (avail > 0) return avail
                    if (c.headers && readPos >= c.expected) return EXHAUSTED
                    if (c.error != null || c.done) return FAILED
                    if (nanos <= 0L) {
                        c.error = SocketTimeoutException("no data for 30 s")
                        c.call?.cancel()
                        return FAILED
                    }
                    c.waiting = true
                    try { nanos = c.changed.awaitNanos(nanos) } finally { c.waiting = false }
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    private fun awaitHeaders(c: Chunk, spec: DataSpec) {
        var nanos = TimeUnit.SECONDS.toNanos(30)
        try {
            c.lock.withLock {
                while (!c.headers) {
                    c.error?.let { throw it }
                    if (nanos <= 0L) { c.call?.cancel(); throw SocketTimeoutException("no response in 30 s") }
                    c.waiting = true
                    try { nanos = c.changed.awaitNanos(nanos) } finally { c.waiting = false }
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        } catch (e: IOException) {
            throw openFailed(spec, e)
        }
    }

    /** What open() throws for [cause]: a bad HTTP status as it is, anything else as a failed connection. */
    private fun openFailed(spec: DataSpec, cause: IOException): IOException = cause as? HttpDataSource.InvalidResponseCodeException
        ?: HttpDataSource.HttpDataSourceException(
            cause, spec, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )

    /**
     * Re-requests what is left of the head chunk (Wi-Fi hiccup); later chunks keep downloading
     * meanwhile. Bytes already handed to ExoPlayer are never re-sent: the retry starts after them.
     * A refusal ([isRefusalStatus]) is not asked again: the answer would be the same.
     */
    private fun retry(c: Chunk) {
        val (cause, upTo) = c.lock.withLock { c.error to (c.start + if (c.headers) c.expected else c.size) }
        // A chunk that got well on its way before failing earns a fresh set of attempts.
        val attempt = if (readPos >= 64 shl 10) 0 else c.attempt + 1
        val status = cause as? HttpDataSource.InvalidResponseCodeException
        if (status != null && (attempt > 3 || isRefusalStatus(status.responseCode))) throw status
        if (attempt > 3) {
            throw HttpDataSource.HttpDataSourceException(
                cause ?: IOException("chunk incomplete"), dataSpec!!, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
        val from = c.start + readPos
        inFlight.pollFirst()
        abandon(c)
        readPos = 0
        val next = Chunk(from, (upTo - from).toInt(), acquire(), attempt)
        inFlight.addFirst(next)
        launch(next)
    }

    class Factory(private val client: OkHttpClient, private val listener: androidx.media3.datasource.TransferListener?) :
        androidx.media3.datasource.DataSource.Factory {
        override fun createDataSource() = ParallelHttpDataSource(client).also { s -> listener?.let { s.addTransferListener(it) } }
    }

    private companion object {
        const val EXHAUSTED = 0
        const val FAILED = -1
    }
}
