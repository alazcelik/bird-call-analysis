package io.github.alazcelik.birdcall.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

/**
 * Streaming band-limited resampler (windowed-sinc, Blackman window).
 * Converts whatever rate the microphone delivers to the model's 32 kHz.
 */
class Resampler(private val inRate: Int, private val outRate: Int, private val halfTaps: Int = 16) {
    private val step = inRate.toDouble() / outRate
    private val cutoff = min(1.0, outRate.toDouble() / inRate) * 0.95
    private var buf = FloatArray(halfTaps) // zero history on the left
    private var pos = halfTaps.toDouble()

    val isPassThrough: Boolean get() = inRate == outRate

    fun process(input: FloatArray): FloatArray {
        if (isPassThrough) return input
        val merged = FloatArray(buf.size + input.size)
        buf.copyInto(merged)
        input.copyInto(merged, buf.size)
        buf = merged
        val maxOut = ((buf.size - halfTaps - pos) / step).toInt() + 2
        val out = FloatArray(maxOut.coerceAtLeast(0))
        var n = 0
        while (pos + halfTaps < buf.size && n < out.size) {
            val center = floor(pos).toInt()
            val frac = pos - center
            var acc = 0.0
            for (k in -halfTaps + 1..halfTaps) {
                val x = k - frac
                acc += buf[center + k] * kernel(x)
            }
            out[n++] = acc.toFloat()
            pos += step
        }
        val drop = floor(pos).toInt() - halfTaps
        if (drop > 0) {
            buf = buf.copyOfRange(drop, buf.size)
            pos -= drop
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    private fun kernel(x: Double): Double {
        val u = x / halfTaps
        if (u <= -1.0 || u >= 1.0) return 0.0
        val window = 0.42 + 0.5 * cos(PI * u) + 0.08 * cos(2 * PI * u)
        val t = PI * cutoff * x
        val sinc = if (x == 0.0) 1.0 else sin(t) / t
        return cutoff * sinc * window
    }
}

/** Fixed-size ring buffer of the most recent audio. */
class AudioRing(capacity: Int) {
    private val data = FloatArray(capacity)
    private var write = 0
    @Volatile
    var total = 0L
        private set

    @Synchronized
    fun write(samples: FloatArray) {
        for (s in samples) {
            data[write] = s
            write = (write + 1) % data.size
        }
        total += samples.size
    }

    /** Copy of the newest [n] samples (zero-padded at the start if not enough yet). */
    @Synchronized
    fun latest(n: Int): FloatArray {
        val out = FloatArray(n)
        val available = min(n.toLong(), min(total, data.size.toLong())).toInt()
        var idx = (write - available + data.size) % data.size
        for (i in n - available until n) {
            out[i] = data[idx]
            idx = (idx + 1) % data.size
        }
        return out
    }
}

/** In-place radix-2 FFT. */
object Fft {
    fun transform(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/** Turns a 32 kHz stream into spectrogram columns (dB, 0–[maxHz]) for display. */
class SpectrogramBuilder(sampleRate: Int = 32_000, private val fftSize: Int = 512, maxHz: Int = 12_000) {
    val bins: Int = (maxHz * fftSize / sampleRate).coerceAtMost(fftSize / 2)
    private val window = DoubleArray(fftSize) { 0.5 - 0.5 * cos(2 * PI * it / (fftSize - 1)) }
    private val pending = FloatArray(fftSize)
    private var filled = 0
    private val re = DoubleArray(fftSize)
    private val im = DoubleArray(fftSize)

    /** Feeds samples; returns finished columns (hop = fftSize, i.e. ~62 columns/s at 32 kHz). */
    fun push(samples: FloatArray): List<FloatArray> {
        val cols = ArrayList<FloatArray>()
        var i = 0
        while (i < samples.size) {
            val n = min(fftSize - filled, samples.size - i)
            samples.copyInto(pending, filled, i, i + n)
            filled += n
            i += n
            if (filled == fftSize) {
                cols += column(pending)
                filled = 0
            }
        }
        return cols
    }

    fun column(frame: FloatArray): FloatArray {
        for (k in 0 until fftSize) { re[k] = frame[k] * window[k]; im[k] = 0.0 }
        Fft.transform(re, im)
        val scale = 4.0 / (fftSize.toDouble() * fftSize)
        return FloatArray(bins) { k ->
            val p = (re[k] * re[k] + im[k] * im[k]) * scale
            (10 * log10(p + 1e-12)).toFloat()
        }
    }
}

object Wav {
    fun write(file: File, samples: FloatArray, sampleRate: Int) {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { data.putShort(Math.round(it.coerceIn(-1f, 1f) * 32767f).toShort()) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples.size * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(sampleRate); putInt(sampleRate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples.size * 2)
        }
        file.outputStream().use { it.write(header.array()); it.write(data.array()) }
    }

    /** Reads a 16-bit mono PCM WAV written by [write]. Returns samples and sample rate. */
    fun read(file: File): Pair<FloatArray, Int> {
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(raf.length().toInt())
            raf.readFully(bytes)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val rate = bb.getInt(24)
            val n = (bytes.size - 44) / 2
            return FloatArray(n) { bb.getShort(44 + it * 2) / 32767f } to rate
        }
    }
}
