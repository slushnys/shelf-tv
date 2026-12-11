package dev.shelf.tv.ui

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StereoDownmixTest {
    private val m = 0.70710677f

    /** Runs [frames] (each one value per input channel) through the processor; returns left/right pairs. */
    private fun mix(channels: Int, vararg frames: IntArray, on: Boolean = true): List<Pair<Int, Int>> {
        val p = StereoDownmix { on }
        val out = p.configure(AudioProcessor.AudioFormat(48_000, channels, C.ENCODING_PCM_16BIT))
        if (!on) {
            assertEquals(AudioProcessor.AudioFormat.NOT_SET, out)
            return emptyList()
        }
        assertEquals(2, out.channelCount)
        p.flush()
        assertTrue(p.isActive)
        val buf = ByteBuffer.allocate(frames.size * channels * 2).order(ByteOrder.nativeOrder())
        frames.forEach { f -> require(f.size == channels); f.forEach { s -> buf.putShort(s.toShort()) } }
        buf.flip()
        p.queueInput(buf)
        val o = p.output.order(ByteOrder.nativeOrder())
        return List(frames.size) { Pair(o.short.toInt(), o.short.toInt()) }
    }

    private fun near(expected: Double, actual: Int) = assertEquals(expected, actual.toDouble(), 1.0)

    // 5.1: FL FR FC LFE BL BR. Each side's weights are scaled to sum to 1.
    private val sum51 = 1.0 + m + m

    @Test fun frontLeftGoesLeftOnly() {
        val (l, r) = mix(6, intArrayOf(10_000, 0, 0, 0, 0, 0)).single()
        near(10_000 / sum51, l)
        assertEquals(0, r)
    }

    @Test fun frontRightGoesRightOnly() {
        val (l, r) = mix(6, intArrayOf(0, 10_000, 0, 0, 0, 0)).single()
        assertEquals(0, l)
        near(10_000 / sum51, r)
    }

    @Test fun centreAndSurroundsAreMinus3dBBelowTheFronts() {
        val (cl, cr) = mix(6, intArrayOf(0, 0, 10_000, 0, 0, 0)).single()
        near(10_000 * m / sum51, cl); near(10_000 * m / sum51, cr)
        val (bl, br) = mix(6, intArrayOf(0, 0, 0, 0, 10_000, 0)).single()
        near(10_000 * m / sum51, bl)
        assertEquals(0, br)
        val (sl, sr) = mix(6, intArrayOf(0, 0, 0, 0, 0, 10_000)).single()
        assertEquals(0, sl)
        near(10_000 * m / sum51, sr)
    }

    @Test fun theLfeIsLeftOut() {
        val (l, r) = mix(6, intArrayOf(0, 0, 0, 30_000, 0, 0)).single()
        assertEquals(0, l); assertEquals(0, r)
    }

    @Test fun fullScaleOnEveryChannelDoesNotClipAndStaysLoud() {
        val (pl, pr) = mix(6, IntArray(6) { 32_767 }).single()
        assertTrue("$pl $pr", pl in 32_766..32_767 && pr in 32_766..32_767) // each side's weights sum to 1
        val (nl, nr) = mix(6, IntArray(6) { -32_768 }).single()
        assertTrue("$nl $nr", nl in -32_768..-32_767 && nr in -32_768..-32_767)
    }

    @Test fun sevenOneAddsTheSideChannels() {
        val sum71 = 1.0 + 3 * m
        // FL FR FC LFE BL BR SL SR
        val (l, r) = mix(8, intArrayOf(0, 0, 0, 0, 0, 0, 10_000, 0)).single()
        near(10_000 * m / sum71, l)
        assertEquals(0, r)
        val (fl, _) = mix(8, intArrayOf(10_000, 0, 0, 0, 0, 0, 0, 0)).single()
        near(10_000 / sum71, fl)
        val full = mix(8, IntArray(8) { 32_767 }).single()
        assertTrue(full.first in 32_766..32_767 && full.second in 32_766..32_767)
    }

    @Test fun silenceStaysSilent() {
        assertEquals(listOf(0 to 0, 0 to 0), mix(6, IntArray(6), IntArray(6)))
    }

    @Test fun isOffWhileTheFlagIsOffAndForStereo() {
        mix(6, IntArray(6), on = false)
        val p = StereoDownmix { true }
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, p.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, p.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_FLOAT)))
    }

    @Test fun downmixesNamesMultichannelPcmOnly() {
        fun f(mime: String, ch: Int) = Format.Builder().setSampleMimeType(mime).setChannelCount(ch).build()
        assertTrue(downmixes(f(MimeTypes.AUDIO_RAW, 6)))
        assertTrue(downmixes(f(MimeTypes.AUDIO_RAW, 8)))
        assertFalse(downmixes(f(MimeTypes.AUDIO_RAW, 2)))
        assertFalse(downmixes(f(MimeTypes.AUDIO_RAW, 4)))
        assertFalse(downmixes(f(MimeTypes.AUDIO_E_AC3, 6)))
    }
}
