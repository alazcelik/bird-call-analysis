package io.github.alazcelik.birdcall.ml

import io.github.alazcelik.birdcall.data.NameStyle
import io.github.alazcelik.birdcall.data.SoundGroup
import io.github.alazcelik.birdcall.data.SpeciesCatalog
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.util.Locale

/**
 * Integration tests against the real BirdNET+ V3.0 ONNX models (JVM onnxruntime).
 * Skipped unless -DmodelDir points at a folder with audio.onnx, geo.onnx and labels.csv
 * (the Gradle test task sets it to the fetched model assets).
 */
class ModelTest {
    companion object {
        private var models: SpeciesModels? = null
        private var catalog: SpeciesCatalog? = null

        private fun modelDir(): File? = System.getProperty("modelDir")?.let { File(it) }?.takeIf { dir ->
            listOf("audio.onnx", "geo.onnx", "labels.csv").all { File(dir, it).isFile }
        }

        @BeforeClass
        @JvmStatic
        fun load() {
            val dir = modelDir() ?: return
            models = SpeciesModels(File(dir, "audio.onnx"), File(dir, "geo.onnx"), threads = 2)
            catalog = FileInputStream(File(dir, "labels.csv")).use {
                SpeciesCatalog.load(it, null, Locale.ENGLISH, NameStyle.ENGLISH)
            }
        }

        @AfterClass
        @JvmStatic
        fun close() {
            models?.close()
            models = null
        }

        /** Raw little-endian float32 mono samples. */
        private fun readF32(file: File): FloatArray {
            val fb = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(fb.remaining()).also { fb.get(it) }
        }
    }

    private fun requireModels(): SpeciesModels {
        assumeTrue("modelDir not set or model files missing", models != null)
        return models!!
    }

    private fun requireCatalog(): SpeciesCatalog {
        requireModels()
        return catalog!!
    }

    private fun sample(name: String): FloatArray {
        val dir = System.getProperty("samplesDir")
        assumeTrue("samplesDir not set", dir != null)
        val f = File(dir!!, name)
        assumeTrue("$f missing", f.isFile)
        return readF32(f)
    }

    /** Per-class maximum over 3 s windows with 1.5 s hop (short clips are zero-padded). */
    private fun maxScores(m: SpeciesModels, audio: FloatArray): FloatArray {
        val w = SpeciesModels.WINDOW
        val hop = w / 2
        var best: FloatArray? = null
        var start = 0
        do {
            val window = FloatArray(w)
            audio.copyInto(window, 0, start, minOf(audio.size, start + w))
            val s = m.classify(window)
            best = best?.also { b -> for (i in b.indices) if (s[i] > b[i]) b[i] = s[i] } ?: s.copyOf()
            start += hop
        } while (start + w <= audio.size)
        return best!!
    }

    @Test
    fun labelsMatchModelOutputSize() {
        val c = requireCatalog()
        assertEquals(10_064, c.size)
        assertTrue(c.humanIx >= 0)
        assertEquals(SoundGroup.HUMAN, c[c.humanIx].group)
        assertNotNull(c.byScientificName("Fringilla coelebs"))
    }

    @Test
    fun silenceGivesLowScoresForEveryClass() {
        val m = requireModels()
        val scores = m.classify(FloatArray(SpeciesModels.WINDOW))
        assertEquals(10_064, scores.size)
        val max = scores.indices.maxBy { scores[it] }
        // Digital silence is out of distribution; the service skips it (isSilent), but it must
        // still stay below the default threshold.
        assertTrue("class $max scored ${scores[max]} on silence", scores.all { it < 0.5f })
        assertTrue(SpeciesModels.isSilent(FloatArray(SpeciesModels.WINDOW)))
        assertFalse(SpeciesModels.isSilent(FloatArray(SpeciesModels.WINDOW) { if (it == 500) 0.01f else 0f }))
    }

    @Test(expected = IllegalArgumentException::class)
    fun classifyRejectsWrongWindowSize() {
        requireModels().classify(FloatArray(1000))
    }

    @Test
    fun geoModelReturnsProbabilitiesForAnkara() {
        val m = requireModels()
        val p = m.expected(40.7, 31.6, 20)
        assertEquals(10_048, p.size)
        assertTrue(p.all { it in 0f..1f })
        val expectedCount = p.count { it >= SpeciesModels.EXPECTED_MIN }
        assertTrue("only $expectedCount species expected", expectedCount >= 100)
    }

    @Test
    fun geoIndicesFitGeoModelOutput() {
        val c = requireCatalog()
        val p = requireModels().expected(40.7, 31.6, 20)
        assertTrue(c.all.all { it.geoIx < p.size })
        val chaffinch = c.byScientificName("Fringilla coelebs")!!
        assertTrue(chaffinch.geoIx >= 0)
        assertTrue("chaffinch expected in Turkey in May", p[chaffinch.geoIx] >= SpeciesModels.EXPECTED_MIN)
    }

    @Test
    fun birdnetWeek() {
        assertEquals(19, SpeciesModels.week(LocalDate.of(2026, 5, 20)))
        assertEquals(1, SpeciesModels.week(LocalDate.of(2026, 1, 1)))
        assertEquals(1, SpeciesModels.week(LocalDate.of(2026, 1, 7)))
        assertEquals(2, SpeciesModels.week(LocalDate.of(2026, 1, 8)))
        assertEquals(4, SpeciesModels.week(LocalDate.of(2026, 1, 31)))
        assertEquals(48, SpeciesModels.week(LocalDate.of(2026, 12, 31)))
    }

    @Test
    fun recognisesChaffinchRecording() {
        val audio = sample("chaffinch.f32")
        val m = requireModels()
        val c = requireCatalog()
        val scores = maxScores(m, audio)
        val chaffinch = c.byScientificName("Fringilla coelebs")!!
        val top = scores.indices.maxBy { scores[it] }
        assertEquals(
            "top class was ${c[top].scientific} (${scores[top]})",
            chaffinch.ix,
            top,
        )
        assertTrue("chaffinch score ${scores[chaffinch.ix]}", scores[chaffinch.ix] > 0.6f)
    }

    @Test
    fun recognisesNorthernBaldIbisRecording() {
        val audio = sample("ibis.f32")
        val m = requireModels()
        val c = requireCatalog()
        val scores = maxScores(m, audio)
        val ibis = c.byScientificName("Geronticus eremita")!!
        assertTrue("bald ibis score ${scores[ibis.ix]}", scores[ibis.ix] > 0.3f)
    }
}
