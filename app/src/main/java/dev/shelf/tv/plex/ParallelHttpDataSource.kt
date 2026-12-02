package dev.shelf.tv.plex

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Reads a big file over several HTTP range requests at once.
 *
 * On lossy, high-latency Wi-Fi (2.4 GHz, ~90 ms round trips) one TCP connection stalls far
 * below the link rate; keeping [parallel] chunks in flight multiplies real throughput. The
 * reader consumes chunks strictly in order, so ExoPlayer still sees a plain sequential stream.
 */
@UnstableApi
class ParallelHttpDataSource(
    private val client: OkHttpClient,
    private val chunkSize: Int = 4 shl 20,
    private val parallel: Int = 4,
) : BaseDataSource(/* isNetwork = */ true) {

    private class Chunk(val start: Long, val call: Call, val future: CompletableFuture<ByteArray>)

    private var uri: Uri? = null
    private var dataSpec: DataSpec? = null
    private var total = C.LENGTH_UNSET.toLong() // full file length
    private var end = 0L                         // exclusive end of the range we must serve
    private var nextToFetch = 0L
    private val inFlight = ArrayDeque<Chunk>()
    private var current: ByteArray? = null
    private var currentPos = 0
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val start = dataSpec.position
        if (total == C.LENGTH_UNSET.toLong()) total = probeLength(dataSpec)
        end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) start + dataSpec.length else total
        if (start > end) throw HttpDataSource.HttpDataSourceException(
            dataSpec, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
        nextToFetch = start
        remaining = end - start
        repeat(parallel) { schedule() }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        var cur = current
        if (cur == null || currentPos >= cur.size) {
            val chunk = inFlight.pollFirst() ?: return C.RESULT_END_OF_INPUT
            cur = await(chunk)
            current = cur
            currentPos = 0
            schedule() // keep the pipeline full
        }
        val n = minOf(length.toLong(), (cur.size - currentPos).toLong(), remaining).toInt()
        System.arraycopy(cur, currentPos, buffer, offset, n)
        currentPos += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        inFlight.forEach { it.call.cancel(); it.future.cancel(true) }
        inFlight.clear()
        current = null
        if (opened) { opened = false; transferEnded() }
    }

    private fun schedule() {
        if (nextToFetch >= end) return
        val from = nextToFetch
        val to = minOf(from + chunkSize, end) - 1
        nextToFetch = to + 1
        inFlight.addLast(fetch(from, to))
    }

    private fun request(from: Long, to: Long): Request {
        val spec = dataSpec!!
        val b = Request.Builder().url(spec.uri.toString()).header("Range", "bytes=$from-$to")
        spec.httpRequestHeaders.forEach { (k, v) -> b.header(k, v) }
        return b.build()
    }

    private fun fetch(from: Long, to: Long, attempt: Int = 0): Chunk {
        val call = client.newCall(request(from, to))
        val future = CompletableFuture<ByteArray>()
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: Call, e: IOException) { future.completeExceptionally(e) }
            override fun onResponse(call: Call, response: okhttp3.Response) {
                response.use { r ->
                    try {
                        if (r.code != 206 && r.code != 200) throw IOException("HTTP ${r.code}")
                        val bytes = r.body!!.bytes()
                        // A 200 means the server ignored the range: cut out our slice.
                        future.complete(if (r.code == 200) bytes.copyOfRange(from.toInt(), (to + 1).toInt().coerceAtMost(bytes.size)) else bytes)
                    } catch (e: Exception) {
                        future.completeExceptionally(e)
                    }
                }
            }
        })
        return Chunk(from, call, future)
    }

    private fun await(chunk: Chunk, attempt: Int = 0): ByteArray = try {
        chunk.future.get(30, TimeUnit.SECONDS)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException()
    } catch (e: Exception) {
        chunk.call.cancel()
        if (attempt < 3) {
            // Retry just this chunk (Wi-Fi hiccup); later chunks keep downloading meanwhile.
            val to = minOf(chunk.start + chunkSize, end) - 1
            await(fetch(chunk.start, to), attempt + 1)
        } else {
            val cause = (e as? ExecutionException)?.cause ?: e
            throw HttpDataSource.HttpDataSourceException(
                IOException(cause), dataSpec!!, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
    }

    /** Total size from a one-byte range request ("Content-Range: bytes 0-0/12345"). */
    private fun probeLength(spec: DataSpec): Long {
        try {
            client.newCall(request(0, 0).newBuilder().build()).execute().use { r ->
                val cr = r.header("Content-Range")
                val len = cr?.substringAfter('/')?.toLongOrNull()
                    ?: r.header("Content-Length")?.toLongOrNull()
                    ?: throw IOException("unknown length (HTTP ${r.code})")
                return len
            }
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException(
                e, spec, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
    }

    class Factory(private val client: OkHttpClient, private val listener: androidx.media3.datasource.TransferListener?) :
        androidx.media3.datasource.DataSource.Factory {
        override fun createDataSource() = ParallelHttpDataSource(client).also { s -> listener?.let { s.addTransferListener(it) } }
    }
}
