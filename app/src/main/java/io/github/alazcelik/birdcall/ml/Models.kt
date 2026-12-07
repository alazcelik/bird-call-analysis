package io.github.alazcelik.birdcall.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.time.LocalDate

/**
 * The two on-device models (BirdNET+ V3.0, Apache-2.0):
 *  - audio classifier: 3 s of 32 kHz mono audio -> probability per class (10,064 classes)
 *  - geo-model: (lat, lon, week) -> probability that each species occurs there
 */
class SpeciesModels(audioModel: File, geoModel: File, threads: Int = 2) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val audio: OrtSession = env.createSession(audioModel.path, options)
    private val geo: OrtSession = env.createSession(geoModel.path, options)

    @Synchronized
    fun classify(window: FloatArray): FloatArray {
        require(window.size == WINDOW) { "expected $WINDOW samples" }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(window), longArrayOf(1, WINDOW.toLong())).use { input ->
            audio.run(mapOf("input" to input), setOf("predictions")).use { result ->
                @Suppress("UNCHECKED_CAST")
                return (result.get(0).value as Array<FloatArray>)[0]
            }
        }
    }

    /** Occurrence probability per geo index for a place and BirdNET week (1–48). */
    @Synchronized
    fun expected(lat: Double, lon: Double, week: Int): FloatArray {
        val input = floatArrayOf(lat.toFloat(), lon.toFloat(), week.toFloat())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3)).use { t ->
            geo.run(mapOf("input" to t), setOf("probabilities")).use { result ->
                @Suppress("UNCHECKED_CAST")
                return (result.get(0).value as Array<FloatArray>)[0]
            }
        }
    }

    override fun close() {
        audio.close()
        geo.close()
        options.close()
    }

    companion object {
        const val SAMPLE_RATE = 32_000
        const val WINDOW = 96_000 // 3 seconds
        /** BirdNET Live treats a species as expected at a place when geo probability >= 0.03. */
        /**
         * True when a window is digital silence (muted mic, privacy toggle, another app holding it).
         * The model is not trained on that and gives some classes ~0.25, so such windows are skipped.
         */
        fun isSilent(window: FloatArray, peak: Float = 1e-4f): Boolean = window.all { it < peak && it > -peak }

        const val EXPECTED_MIN = 0.03f

        /** BirdNET week: four "weeks" per month, 1..48. */
        fun week(date: LocalDate = LocalDate.now()): Int =
            (date.monthValue - 1) * 4 + minOf(4, (date.dayOfMonth - 1) / 7 + 1)
    }
}
