package io.github.alazcelik.birdcall.render

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.alazcelik.birdcall.MainActivity
import io.github.alazcelik.birdcall.audio.SpectrogramBuilder
import io.github.alazcelik.birdcall.audio.Wav
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.Bearing
import io.github.alazcelik.birdcall.data.LogEntry
import io.github.alazcelik.birdcall.data.ReviewStatus
import io.github.alazcelik.birdcall.data.Species
import io.github.alazcelik.birdcall.engine.LiveSpecies
import io.github.alazcelik.birdcall.engine.LiveState
import io.github.alazcelik.birdcall.location.Geo
import io.github.alazcelik.birdcall.location.GpsFix
import io.github.alazcelik.birdcall.location.Heading
import io.github.alazcelik.birdcall.location.LatLon
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Renders the real screens with sample data. Run with -Drender.out=/dir. Not part of the normal suite. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RenderScreens {
    init {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val out = File(System.getProperty("render.out") ?: "build/renders")
    private val here = LatLon(40.6075, 31.2905) // near Gölcük, Bolu
    private val now = System.currentTimeMillis()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setFlow(owner: Any, field: String, v: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(owner) as MutableStateFlow<T>).value = v
    }

    private fun sample(name: String): FloatArray {
        val bytes = File(System.getProperty("samplesDir"), name).readBytes()
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    private fun waitCatalog() = rule.waitUntil(20_000) { rule.activity.container.catalog.value != null }

    private fun seed(): Map<String, Species> {
        val c = rule.activity.container
        waitCatalog()
        val cat = c.catalog.value!!
        setFlow(c.location, "_fix", GpsFix(here.lat, here.lon, 6f, 1230.0, now))
        setFlow(c.compass, "_heading", Heading(48.0, upright = true, needsCalibration = false, declinationApplied = true))
        val names = listOf(
            "Fringilla coelebs", "Geronticus eremita", "Neophron percnopterus", "Streptopelia turtur",
            "Parus major", "Turdus merula", "Cuculus canorus", "Dendrocopos leucotos", "Erithacus rubecula",
            "Aquila heliaca", "Luscinia megarhynchos", "Sitta europaea",
        )
        val sp = names.associateWith { cat.byScientificName(it)!! }
        val gun = cat.all.first { it.commonEn == "Gun" }
        val chaff = sample("chaffinch.f32")
        val ibis = sample("ibis.f32")
        fun clip(n: String, a: FloatArray): String =
            c.log.newClipFile(n).also { Wav.write(it, a.copyOfRange(0, minOf(a.size, 96_000)), 32_000) }.path
        data class R(val s: Species, val minAgo: Int, val calls: Int, val conf: Float, val possible: Boolean = false,
                     val unusual: Boolean = false, val clip: String? = null, val status: ReviewStatus = ReviewStatus.UNREVIEWED, val note: String = "")
        val recs = listOf(
            R(sp["Erithacus rubecula"]!!, 260, 14, 0.81f),
            R(sp["Turdus merula"]!!, 230, 22, 0.88f, status = ReviewStatus.CONFIRMED),
            R(sp["Cuculus canorus"]!!, 190, 9, 0.93f),
            R(sp["Dendrocopos leucotos"]!!, 150, 3, 0.62f),
            R(sp["Streptopelia turtur"]!!, 120, 5, 0.71f, status = ReviewStatus.CONFIRMED, note = "Pair on the power line by the lake road."),
            R(gun, 95, 2, 0.77f),
            R(sp["Aquila heliaca"]!!, 80, 1, 0.34f, possible = true),
            R(sp["Sitta europaea"]!!, 60, 7, 0.66f),
            R(sp["Luscinia megarhynchos"]!!, 41, 31, 0.91f),
            R(sp["Parus major"]!!, 25, 18, 0.84f),
            R(sp["Neophron percnopterus"]!!, 12, 2, 0.58f, unusual = false),
            R(sp["Geronticus eremita"]!!, 6, 4, 0.43f, unusual = true, clip = clip("ibis", ibis)),
            R(sp["Fringilla coelebs"]!!, 2, 26, 0.90f, clip = clip("chaffinch", chaff)),
        )
        recs.forEachIndexed { i, r ->
            val p = Geo.fromLocal(here, io.github.alazcelik.birdcall.location.Xy((i % 4) * 140.0 - 200, (i / 4) * 120.0 - 150))
            c.log.insert(LogEntry(
                speciesIx = r.s.ix, scientific = r.s.scientific, commonName = r.s.commonEn, group = r.s.group, iucn = r.s.iucn,
                firstMs = now - r.minAgo * 60_000L - r.calls * 20_000L, lastMs = now - r.minAgo * 60_000L, calls = r.calls,
                confidence = r.conf, possible = r.possible, geoProb = if (r.unusual) 0.004f else 0.41f, unusual = r.unusual,
                lat = p.lat, lon = p.lon, accuracyM = 6f, clipPath = r.clip, status = r.status, note = r.note,
            ))
        }
        // Live session: running, with a few species and a spectrogram of the chaffinch.
        val heard = listOf(
            Triple(sp["Fringilla coelebs"]!!, 0.90f, 26), Triple(sp["Geronticus eremita"]!!, 0.43f, 4),
            Triple(sp["Parus major"]!!, 0.84f, 18), Triple(sp["Neophron percnopterus"]!!, 0.58f, 2),
            Triple(sp["Luscinia megarhynchos"]!!, 0.91f, 31),
        )
        c.live.update {
            LiveState(
                running = true, startedMs = now - 47 * 60_000L, micRate = 48_000, micSource = "Unprocessed",
                windowsAnalysed = 2_812, lastInferenceMs = 31, records = 13,
                heard = heard.mapIndexed { i, (s, conf, n) ->
                    LiveSpecies(s, conf, now - (i * 3 + 1) * 60_000L, n, i.toLong() + 1, possible = false, unusual = s.scientific == "Geronticus eremita")
                },
            )
        }
        // Bearings toward the bald ibis from three spots.
        val ibisSp = sp["Geronticus eremita"]!!
        val bird = Geo.fromLocal(here, io.github.alazcelik.birdcall.location.Xy(260.0, 310.0))
        listOf(io.github.alazcelik.birdcall.location.Xy(0.0, 0.0), io.github.alazcelik.birdcall.location.Xy(90.0, -30.0), io.github.alazcelik.birdcall.location.Xy(200.0, -60.0))
            .forEachIndexed { i, xy ->
                val p = Geo.fromLocal(here, xy)
                val b = Geo.bearingDeg(p, bird) + listOf(2.0, -3.0, 1.5)[i]
                c.log.addBearing(Bearing(0, ibisSp.ix, null, now - (20 - i * 5) * 60_000L, p.lat, p.lon, 5f, b, false))
            }
        return sp
    }

    private fun feedSpectrogram() {
        val spec = SpectrogramBuilder()
        val a = sample("chaffinch.f32")
        val cols = spec.push(a.copyOfRange(0, minOf(a.size, 32_000 * 6)))
        cols.forEach { rule.activity.container.live.emitColumn(it) }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        out.mkdirs()
        rule.onRoot().captureRoboImage(File(out, "$name.png").path)
    }

    private fun tap(text: String) {
        rule.onAllNodesWithText(text).onFirst().performClick()
        rule.waitForIdle()
    }

    @Test
    fun screens() {
        seed()
        rule.waitForIdle()
        feedSpectrogram()
        shot("1_listen")
        tap("Field log"); shot("2_field_log")
        tap("Northern Bald Ibis")
        Thread.sleep(3000) // clip spectrogram is computed off the main thread
        shot("3_record_detail")
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        tap("Species"); shot("4_species")
        tap("Locate"); shot("5_locate")
    }
}
