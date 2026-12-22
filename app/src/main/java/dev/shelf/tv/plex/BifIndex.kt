package dev.shelf.tv.plex

import dev.shelf.tv.server.ScrubThumbs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Roku BIF container, which Plex uses for scrub thumbnails:
 * 64-byte header, then (timestamp, offset) pairs, then concatenated JPEGs.
 */
class BifIndex private constructor(
    private val data: ByteArray,
    private val stampsMs: LongArray,
    private val offsets: IntArray,
) : ScrubThumbs {
    override val size: Int get() = stampsMs.size

    /** Index of the thumbnail at or just before [positionMs]. */
    override fun indexAt(positionMs: Long): Int {
        if (stampsMs.isEmpty()) return -1
        var lo = 0; var hi = stampsMs.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (stampsMs[mid] <= positionMs) lo = mid else hi = mid - 1
        }
        return lo
    }

    override suspend fun image(i: Int): android.graphics.Bitmap? =
        withContext(Dispatchers.Default) { decode(i) { b, off, len -> android.graphics.BitmapFactory.decodeByteArray(b, off, len) } }

    fun jpeg(i: Int): ByteArray? = decode(i) { b, off, len -> b.copyOfRange(off, off + len) }

    /** Hands thumbnail [i]'s bytes (array, offset, length) to [block] without copying them out. */
    fun <T : Any> decode(i: Int, block: (ByteArray, Int, Int) -> T?): T? {
        if (i !in 0 until size) return null
        val start = offsets[i]; val end = offsets[i + 1]
        if (start < 0 || end > data.size || end <= start) return null
        return block(data, start, end - start)
    }

    companion object {
        private val MAGIC = byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0d, 0x0a, 0x1a, 0x0a)

        fun parse(bytes: ByteArray): BifIndex? {
            if (bytes.size < 64 || !bytes.copyOfRange(0, 8).contentEquals(MAGIC)) return null
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = buf.getInt(12)
            val multiplier = buf.getInt(16).let { if (it == 0) 1000 else it }
            if (count <= 0 || 64 + (count + 1) * 8 > bytes.size) return null
            val stamps = LongArray(count)
            val offs = IntArray(count + 1)
            for (i in 0..count) {
                val ts = buf.getInt(64 + i * 8).toLong() and 0xffffffffL
                val off = buf.getInt(64 + i * 8 + 4)
                if (i < count) stamps[i] = ts * multiplier
                offs[i] = off
            }
            return BifIndex(bytes, stamps, offs)
        }
    }
}
