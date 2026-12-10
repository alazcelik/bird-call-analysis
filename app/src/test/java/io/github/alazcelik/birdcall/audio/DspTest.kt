package io.github.alazcelik.birdcall.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

private fun sine(freq: Double, rate: Int, n: Int, amp: Double = 0.8) =
    FloatArray(n) { (amp * sin(2 * PI * freq * it / rate)).toFloat() }

private fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Double {
    var s = 0.0
    for (i in from until to) s += x[i].toDouble() * x[i]
    return sqrt(s / (to - from))
}

/** Index of the largest FFT magnitude bin (excluding DC) of [x][from, from+n). */
private fun peakBin(x: FloatArray, from: Int, n: Int): Int {
    val re = DoubleArray(n) { x[from + it].toDouble() }
    val im = DoubleArray(n)
    Fft.transform(re, im)
    var best = 1
    for (k in 1 until n / 2) if (hypot(re[k], im[k]) > hypot(re[best], im[best])) best = k
    return best
}

class ResamplerTest {
    private val chunks = listOf(4800, 1000) + List(10) { 333 } + listOf(4800)

    private fun resampleInChunks(input: FloatArray, r: Resampler): FloatArray {
        val out = ArrayList<Float>()
        var i = 0
        for (c in chunks) {
            r.process(input.copyOfRange(i, i + c)).forEach { out += it }
            i += c
        }
        return out.toFloatArray()
    }

    @Test
    fun outputLengthIsTwoThirdsOfInput() {
        val n = chunks.sum()
        val out = resampleInChunks(sine(1000.0, 48_000, n), Resampler(48_000, 32_000))
        // The filter holds back halfTaps (16) input samples of latency.
        assertEquals(n * 2.0 / 3.0, out.size.toDouble(), 16.0)
    }

    @Test
    fun oneKilohertzToneStaysAtOneKilohertz() {
        val n = chunks.sum()
        val input = sine(1000.0, 48_000, n)
        val out = resampleInChunks(input, Resampler(48_000, 32_000))
        // 4096-point FFT at 32 kHz: 7.8125 Hz per bin, 1 kHz = bin 128.
        val bin = peakBin(out, 100, 4096)
        assertTrue("peak bin $bin", abs(bin - 128) <= 1)
        // Pass-band gain is ~1.
        assertEquals(rms(input), rms(out, 100, out.size - 50), 0.05 * rms(input))
    }

    @Test
    fun chunkingDoesNotChangeTheResult() {
        val n = chunks.sum()
        val input = sine(1000.0, 48_000, n)
        val chunked = resampleInChunks(input, Resampler(48_000, 32_000))
        val whole = Resampler(48_000, 32_000).process(input)
        assertEquals(whole.size, chunked.size)
        for (i in whole.indices) assertEquals("sample $i", whole[i], chunked[i], 1e-5f)
    }

    @Test
    fun toneAboveNewNyquistIsAttenuated() {
        val n = chunks.sum()
        val input = sine(20_000.0, 48_000, n)
        val out = resampleInChunks(input, Resampler(48_000, 32_000))
        val ratio = rms(out, 100, out.size - 50) / rms(input)
        assertTrue("20 kHz leaked through at ${ratio * 100} %", ratio < 0.05)
    }

    @Test
    fun equalRatesPassThrough() {
        val r = Resampler(32_000, 32_000)
        assertTrue(r.isPassThrough)
        val input = sine(440.0, 32_000, 1234)
        assertSame(input, r.process(input))
        assertTrue(!Resampler(48_000, 32_000).isPassThrough)
    }

    @Test
    fun upsamplingProducesMoreSamples() {
        val n = 16_000
        val out = Resampler(16_000, 32_000).process(sine(1000.0, 16_000, n))
        assertEquals(n * 2.0, out.size.toDouble(), 40.0)
        val bin = peakBin(out, 100, 4096)
        assertTrue("peak bin $bin", abs(bin - 128) <= 1)
    }

    @Test
    fun emptyInputGivesEmptyOutput() {
        assertEquals(0, Resampler(48_000, 32_000).process(FloatArray(0)).size)
    }
}

class AudioRingTest {
    @Test
    fun zeroPadsBeforeFull() {
        val ring = AudioRing(5)
        ring.write(floatArrayOf(1f, 2f))
        assertArrayEquals(floatArrayOf(0f, 1f, 2f), ring.latest(3), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 1f, 2f), ring.latest(5), 0f)
        assertArrayEquals(floatArrayOf(2f), ring.latest(1), 0f)
        assertEquals(2L, ring.total)
    }

    @Test
    fun emptyRingReturnsZeros() {
        assertArrayEquals(FloatArray(4), AudioRing(5).latest(4), 0f)
    }

    @Test
    fun wrapsAroundKeepingNewestInOrder() {
        val ring = AudioRing(5)
        ring.write(floatArrayOf(1f, 2f, 3f))
        ring.write(floatArrayOf(4f, 5f, 6f, 7f))
        assertEquals(7L, ring.total)
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f, 7f), ring.latest(5), 0f)
        assertArrayEquals(floatArrayOf(6f, 7f), ring.latest(2), 0f)
        // Asking for more than capacity zero-pads the oldest part.
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 3f, 4f, 5f, 6f, 7f), ring.latest(8), 0f)
    }

    @Test
    fun singleWriteLargerThanCapacityKeepsTail() {
        val ring = AudioRing(4)
        ring.write(FloatArray(11) { it.toFloat() })
        assertArrayEquals(floatArrayOf(7f, 8f, 9f, 10f), ring.latest(4), 0f)
    }
}

class FftTest {
    @Test
    fun pureToneLandsInItsBin() {
        val n = 64
        val re = DoubleArray(n) { sin(2 * PI * 5 * it / n) }
        val im = DoubleArray(n)
        Fft.transform(re, im)
        for (k in 0 until n) {
            val mag = hypot(re[k], im[k])
            if (k == 5 || k == n - 5) assertEquals(n / 2.0, mag, 1e-9) else assertEquals(0.0, mag, 1e-9)
        }
    }
}

class SpectrogramBuilderTest {
    @Test
    fun defaultParamsGive192Bins() {
        assertEquals(192, SpectrogramBuilder().bins)
    }

    @Test
    fun threeKilohertzTonePeaksAtBin48() {
        val sb = SpectrogramBuilder()
        val col = sb.column(sine(3000.0, 32_000, 512))
        assertEquals(sb.bins, col.size)
        val peak = col.indices.maxBy { col[it] }
        assertEquals(3000 * 512 / 32000, peak)
    }

    @Test
    fun pushEmitsOneColumnPerFullFrame() {
        val sb = SpectrogramBuilder()
        assertEquals(0, sb.push(FloatArray(300)).size)
        assertEquals(1, sb.push(FloatArray(300)).size) // 600 >= 512
        assertEquals(2, sb.push(FloatArray(1024)).size) // 88 left over + 1024 = 1112
        assertEquals(1, sb.push(FloatArray(512 - 88)).size)
    }

    @Test
    fun silenceIsVeryQuiet() {
        val col = SpectrogramBuilder().column(FloatArray(512))
        assertTrue(col.all { it < -100f })
    }
}

class WavTest {
    @Test
    fun writeThenReadRoundTrip() {
        val file = File.createTempFile("birdcall", ".wav")
        try {
            val samples = FloatArray(1000) { (0.9 * sin(2 * PI * 440 * it / 32_000)).toFloat() } +
                floatArrayOf(1f, -1f, 0f, 0.5f, -0.5f)
            Wav.write(file, samples, 32_000)
            assertEquals(44L + samples.size * 2, file.length())
            val (back, rate) = Wav.read(file)
            assertEquals(32_000, rate)
            assertEquals(samples.size, back.size)
            // 16-bit quantisation (write scales by 32767 and truncates, read divides by 32768).
            for (i in samples.indices) assertEquals("sample $i", samples[i], back[i], 2f / 32768f)
        } finally {
            file.delete()
        }
    }

    @Test
    fun outOfRangeSamplesAreClipped() {
        val file = File.createTempFile("birdcall", ".wav")
        try {
            Wav.write(file, floatArrayOf(2f, -3f), 48_000)
            val (back, rate) = Wav.read(file)
            assertEquals(48_000, rate)
            assertEquals(1f, back[0], 2f / 32768f)
            assertEquals(-1f, back[1], 2f / 32768f)
        } finally {
            file.delete()
        }
    }
}
