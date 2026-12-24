package dev.shelf.tv.plex

import android.net.FakeUri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import dev.shelf.tv.ui.FakeHttp
import dev.shelf.tv.ui.Reply
import dev.shelf.tv.ui.isRetryableNetworkError
import dev.shelf.tv.ui.isRefusedFile
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The direct play reader against a real HTTP server: which failure the player is told of. */
class ParallelHttpDataSourceTest {
    /** The error reading a file ends in, and how many requests it took; [replies] gets each request's place. */
    private fun failure(replies: (Int) -> Reply): Pair<IOException, Int> {
        val asked = AtomicInteger()
        return FakeHttp { replies(asked.getAndIncrement()) }.use { server ->
            val source = ParallelHttpDataSource(OkHttpClient())
            try {
                source.open(DataSpec.Builder().setUri(FakeUri(server.base + "/library/parts/1/file.mkv")).build())
                val buf = ByteArray(1024)
                while (source.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) Unit
                throw AssertionError("no failure")
            } catch (e: IOException) {
                e to asked.get()
            } finally {
                source.close()
            }
        }
    }

    @Test fun aRefusalReachesThePlayerAsItsStatusAtOnce() {
        for (code in listOf(401, 403, 404)) {
            val (e, asked) = failure { Reply(code) }
            assertEquals(code, (e as HttpDataSource.InvalidResponseCodeException).responseCode)
            assertEquals(1, asked)
            assertFalse(isRetryableNetworkError(e.reason, e.responseCode))
            assertTrue(isRefusedFile(e)) // Media3's loader does not ask again either
        }
    }

    @Test fun aBusyOrBrokenServerStaysWorthAnotherTry() {
        for (code in listOf(429, 500, 503)) {
            val e = failure { Reply(code) }.first as HttpDataSource.InvalidResponseCodeException
            assertEquals(code, e.responseCode)
            assertEquals(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, e.reason)
            assertTrue(isRetryableNetworkError(e.reason, e.responseCode))
            assertFalse(isRefusedFile(e))
        }
    }

    @Test fun aRefusalInTheMiddleOfTheFileIsNotAskedAgain() {
        // The first 256 KB arrive, then the server refuses the rest.
        val total = 300_000
        val chunk = "x".repeat(256 shl 10)
        val (e, asked) = failure { n -> if (n == 0) Reply(206, chunk, listOf("Content-Range" to "bytes 0-${chunk.length - 1}/$total")) else Reply(403) }
        assertEquals(403, (e as HttpDataSource.InvalidResponseCodeException).responseCode)
        assertEquals(2, asked)
    }
}
