package io.github.alazcelik.birdcall.render

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.alazcelik.birdcall.MainActivity
import io.github.alazcelik.birdcall.box.BoxConn
import io.github.alazcelik.birdcall.box.BoxEvent
import io.github.alazcelik.birdcall.box.BoxInfo
import io.github.alazcelik.birdcall.box.BoxLink
import io.github.alazcelik.birdcall.box.BoxSettings
import io.github.alazcelik.birdcall.box.BoxState
import io.github.alazcelik.birdcall.box.BoxStatus
import io.github.alazcelik.birdcall.box.CaptureKind
import io.github.alazcelik.birdcall.box.FoundDevice
import io.github.alazcelik.birdcall.box.RememberedBox
import io.github.alazcelik.birdcall.box.TodayCounts
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.ui.components.SpectrogramColors
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Renders the BirdBox screens with sample captures from a box at Ahlatlıbel, Ankara.
 * Needs no audio samples. Run with -Drender.out=/dir.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RenderBoxScreens {
    init {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
        )
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val out = File(System.getProperty("render.out") ?: "build/renders")
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now()

    private fun at(day: LocalDate, h: Int, m: Int, s: Int = 0) = day.atTime(h, m, s).atZone(zone).toEpochSecond().toDouble()

    // ---- procedural spectrograms (400 × 160, 0–12 kHz) ----
    private class Canvas2(seed: Int) {
        val w = 400
        val h = 160
        val r = Random(seed)
        val g = Array(h) { y -> FloatArray(w) { 0.08f + 0.10f * r.nextFloat() + 0.30f * (y.toFloat() / h).let { it * it * it * it } } }
        fun y(kHz: Double) = h - 1 - (kHz / 12.0 * h)
        fun dot(x: Double, kHz: Double, a: Float, sx: Double = 1.6, sy: Double = 1.6) {
            val cy = y(kHz)
            for (yy in (cy - 4 * sy).toInt()..(cy + 4 * sy).toInt()) for (xx in (x - 4 * sx).toInt()..(x + 4 * sx).toInt()) {
                if (yy !in 0 until h || xx !in 0 until w) continue
                val d = ((xx - x) / sx).let { it * it } + ((yy - cy) / sy).let { it * it }
                g[yy][xx] += (a * exp(-d / 2) * (0.85 + 0.3 * r.nextDouble())).toFloat()
            }
        }
        /** A tone following [f] (kHz) from x0 to x1, with [harm] harmonics. */
        fun tone(x0: Double, x1: Double, a: Float, harm: Int = 1, width: Double = 1.3, f: (Double) -> Double) {
            var x = x0
            while (x <= x1) {
                val t = (x - x0) / (x1 - x0).coerceAtLeast(1.0)
                for (k in 1..harm) dot(x, f(t) * k, a / k.toFloat().let { if (k == 1) 1f else it * 0.8f }, 1.2, width)
                x += 0.7
            }
        }
        fun noise(x0: Double, x1: Double, f0: Double, f1: Double, a: Float) {
            for (xx in x0.toInt()..x1.toInt()) for (yy in y(f1).toInt()..y(f0).toInt()) {
                if (yy in 0 until h && xx in 0 until w) g[yy][xx] += a * (0.4f + 0.6f * r.nextFloat())
            }
        }
        fun bitmap(): Bitmap {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            for (yy in 0 until h) for (xx in 0 until w) b.setPixel(xx, yy, SpectrogramColors.lut[(g[yy][xx].coerceIn(0f, 1f) * 255).toInt()])
            return b
        }
    }

    private fun spectro(kind: String, seed: Int): Bitmap = Canvas2(seed).apply {
        when (kind) {
            "tit" -> for (i in 0 until 6) {
                val x = 30.0 + i * 60
                tone(x, x + 12, 0.75f) { 7.2 - 1.4 * it }
                tone(x + 18, x + 30, 0.7f) { 4.3 + 0.1 * sin(it * PI) }
            }
            "chaffinch" -> {
                // Accelerating trill of down-slurred notes, then the terminal flourish.
                var x = 40.0
                var step = 22.0
                var top = 7.4
                while (x < 280) {
                    tone(x, x + 9, 0.72f, width = 1.5) { top - 2.6 * it }
                    x += step; step = (step * 0.9).coerceAtLeast(11.0); top -= 0.12
                }
                tone(292.0, 340.0, 0.8f, width = 1.6) { 6.2 - 3.4 * it + 0.9 * sin(it * PI * 2) }
            }
            "robin" -> repeat(9) { i ->
                val x = 30.0 + i * 38 + r.nextDouble() * 10
                val f0 = 3.5 + r.nextDouble() * 4
                tone(x, x + 14 + r.nextDouble() * 10, 0.6f) { f0 + 1.6 * sin(it * PI * (1 + i % 3)) }
            }
            "jay" -> listOf(60.0, 220.0).forEach { x0 ->
                // Harsh screech: noisy, harmonic-banded burst with a ragged envelope.
                for (k in 0 until 75) {
                    val t = k / 75.0
                    val env = (sin(t * PI) * (0.75 + 0.25 * r.nextDouble())).toFloat()
                    val xx = x0 + k
                    noise(xx, xx, 0.9, 1.8 + 5.2 * env, 0.20f * env)
                    for (hk in 1..4) dot(xx, 1.35 * hk + 0.2 * sin(t * 9), 0.32f * env / hk, 0.8, 1.4)
                }
            }
            "crow" -> listOf(40.0, 150.0, 260.0).forEach { x ->
                tone(x, x + 55, 0.62f, harm = 6, width = 2.0) { 0.75 + 0.15 * sin(it * PI) }
                noise(x, x + 55, 0.6, 4.0, 0.12f)
            }
            "ibis" -> listOf(60.0, 125.0, 190.0, 300.0).forEach { x ->
                tone(x, x + 28, 0.6f, harm = 4, width = 2.2) { 0.65 + 0.25 * it }
            }
            "eagle" -> repeat(5) { i ->
                val x = 40.0 + i * 70
                tone(x, x + 26, 0.65f, harm = 5, width = 1.8) { 1.05 + 0.35 * sin(it * PI) }
            }
            "gun" -> {
                for (xx in 120..250) {
                    val a = 0.95f * exp(-(xx - 120) / 22.0).toFloat()
                    noise(xx.toDouble(), xx.toDouble(), 0.05, 11.5 - (xx - 120) * 0.06, a)
                }
            }
            "jackal" -> {
                tone(30.0, 210.0, 0.7f, harm = 3, width = 1.6) { 0.9 + 0.9 * sin(it * PI) }
                tone(110.0, 330.0, 0.55f, harm = 3, width = 1.6) { 1.1 + 0.7 * sin(it * PI * 1.2) + 0.15 * sin(it * 40) }
                tone(250.0, 380.0, 0.45f, harm = 2, width = 1.4) { 1.4 - 0.5 * it + 0.2 * sin(it * 30) }
            }
            else -> { // unknown
                noise(140.0, 200.0, 1.8, 4.2, 0.28f)
                dot(170.0, 3.0, 0.5f, 14.0, 6.0)
            }
        }
    }.bitmap()

    private data class S(
        val id: Long, val kind: CaptureKind, val sci: String, val common: String, val group: String, val iucn: String,
        val t: Double, val dur: Int, val det: Int, val conf: Float, val verdict: String = "", val perch: String = "",
        val call: String = "", val callP: Float? = null, val unusual: Boolean = false, val watch: Boolean = false,
        val possible: Boolean = false, val look: String, val geo: Float? = 0.4f,
    )

    private fun samples(): List<S> {
        val y = today.minusDays(1)
        return listOf(
            S(1, CaptureKind.SPECIES, "Parus major", "Great Tit", "bird", "LC", at(y, 7, 4), 22, 9, 0.86f, "confirmed", "Great Tit 0.92", "song", 0.88f, look = "tit"),
            S(2, CaptureKind.SPECIES, "Erithacus rubecula", "European Robin", "bird", "LC", at(y, 16, 40), 14, 5, 0.79f, "confirmed", "European Robin 0.81", "song", 0.74f, look = "robin"),
            S(3, CaptureKind.SPECIES, "Canis aureus", "Golden Jackal", "mammal", "LC", at(y, 22, 18), 40, 11, 0.81f, "n/a", look = "jackal", geo = null),
            S(4, CaptureKind.SPECIES, "Canis aureus", "Golden Jackal", "mammal", "LC", at(today, 1, 24), 35, 9, 0.74f, "n/a", look = "jackal", geo = null),
            S(5, CaptureKind.SPECIES, "Erithacus rubecula", "European Robin", "bird", "LC", at(today, 5, 52), 18, 7, 0.81f, "confirmed", "European Robin 0.88, Common Nightingale 0.07", "song", 0.83f, look = "robin"),
            S(6, CaptureKind.SPECIES, "Parus major", "Great Tit", "bird", "LC", at(today, 6, 10), 48, 14, 0.88f, "confirmed", "Great Tit 0.94", "song", 0.91f, look = "tit"),
            S(7, CaptureKind.SPECIES, "Fringilla coelebs", "Common Chaffinch", "bird", "LC", at(today, 6, 24), 30, 12, 0.90f, "confirmed", "Common Chaffinch 0.89", "song", 0.95f, look = "chaffinch"),
            S(8, CaptureKind.SPECIES, "Garrulus glandarius", "Eurasian Jay", "bird", "LC", at(today, 6, 41), 9, 3, 0.77f, "likely", "Eurasian Jay 0.48, Common Magpie 0.22", "alarm", 0.69f, look = "jay"),
            S(9, CaptureKind.SPECIES, "Corvus cornix", "Hooded Crow", "bird", "LC", at(today, 7, 3), 26, 8, 0.93f, "confirmed", "Hooded Crow 0.90, Carrion Crow 0.31", "call", 0.86f, look = "crow"),
            S(10, CaptureKind.SPECIES, "Geronticus eremita", "Northern Bald Ibis", "bird", "EN", at(today, 7, 18, 10), 25, 6, 0.69f, "likely",
                "Mallard 0.41, Northern Bald Ibis 0.36, Common Raven 0.08", "flight", 0.81f, unusual = true, look = "ibis", geo = 0.004f),
            S(11, CaptureKind.THREAT, "Gun", "Gunshot", "noise", "", at(today, 7, 52), 2, 1, 0.79f, look = "gun", geo = null),
            S(12, CaptureKind.UNKNOWN, "", "Unknown sound", "unknown", "", at(today, 8, 30), 6, 2, 0f, look = "unknown", geo = null),
            S(13, CaptureKind.SPECIES, "Aquila heliaca", "Eastern Imperial Eagle", "bird", "VU", at(today, 9, 12), 14, 2, 0.41f, "",
                "", "call", 0.62f, watch = true, possible = true, look = "eagle", geo = 0.08f),
            S(14, CaptureKind.SPECIES, "Parus major", "Great Tit", "bird", "LC", at(today, 9, 40), 12, 4, 0.84f, "confirmed", "Great Tit 0.87", "call", 0.71f, look = "tit"),
            S(15, CaptureKind.SPECIES, "Garrulus glandarius", "Eurasian Jay", "bird", "LC", at(today, 10, 5), 6, 2, 0.71f, "", "", "call", 0.58f, look = "jay"),
            S(16, CaptureKind.SPECIES, "Fringilla coelebs", "Common Chaffinch", "bird", "LC", at(today, 10, 22), 20, 6, 0.86f, "confirmed", "Common Chaffinch 0.84", "song", 0.9f, look = "chaffinch"),
            S(17, CaptureKind.SPECIES, "Corvus cornix", "Hooded Crow", "bird", "LC", at(today, 10, 31), 15, 5, 0.89f, "", "", "call", 0.8f, look = "crow"),
        )
    }

    private fun seed() {
        val repo = rule.activity.container.box
        val boxId = "b8:27:eb:4a:91:0c"
        val cache = repo.cacheDirFor(boxId)
        cache.thumbsDir.mkdirs()
        val events = samples().map { s ->
            spectro(s.look, s.id.toInt()).let { b -> cache.thumbFile(s.id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
            BoxEvent(
                id = s.id, kind = s.kind, scientific = s.sci, common = s.common, group = s.group, iucnCode = s.iucn,
                firstTs = s.t, lastTs = s.t + s.dur, detections = s.det, confidence = s.conf, possible = s.possible,
                unusual = s.unusual, geoProb = s.geo, verdictRaw = s.verdict, perchTop = s.perch, callType = s.call,
                callTypeProb = s.callP, watch = s.watch, alerted = s.watch || s.iucn == "EN" || s.kind == CaptureKind.THREAT,
                clip = true, clipS = minOf(s.dur.toFloat(), 8f).coerceAtLeast(3f),
            )
        }.sortedByDescending { it.firstTs }
        val now = System.currentTimeMillis()
        val todays = events.filter { java.time.Instant.ofEpochMilli(it.firstMs).atZone(zone).toLocalDate() == today }
        val status = BoxStatus(
            time = now / 1000.0, timeOk = true, uptimeS = 3 * 86_400 + 4 * 3600 + 17 * 60, recording = true, paused = false,
            micOk = true, micName = "DJI MIC MINI", levelDb = -46f, latitude = 39.8186, longitude = 32.8086, locationSource = "phone",
            today = TodayCounts(
                captures = todays.size,
                species = todays.filter { it.kind == CaptureKind.SPECIES }.map { it.scientific }.distinct().size,
                threatened = todays.count { it.threatened },
                unknown = todays.count { it.kind == CaptureKind.UNKNOWN },
            ),
            totalCaptures = 1284, lastEvent = events.first(), diskFreeMb = 21_504, cpuTempC = 52.4f,
            powerOk = true, powerWarning = true, clients = 1,
            settings = BoxSettings(0.5f, listOf("Aquila heliaca", "Canis lupus"), unknownSounds = true, otherAnimals = true),
        )
        repo.showForTest(
            BoxState(
                remembered = RememberedBox(BoxLink.BLUETOOTH, "DC:A6:32:4A:91:0C", "BirdBox-Ahlatlibel", boxId, "4821", lastSyncMs = now - 60_000),
                conn = BoxConn.Connected, link = "Bluetooth",
                info = BoxInfo("BirdBox-Ahlatlibel", boxId, "1.0", 1),
                status = status, events = events,
                fresh = mapOf(17L to now - 40_000, 16L to now - 9 * 60_000),
                timeSent = true, positionSent = true,
            )
        )
    }

    private fun shot(name: String, settle: Long = 0) {
        rule.waitForIdle()
        if (settle > 0) { Thread.sleep(settle); rule.waitForIdle() }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        out.mkdirs()
        rule.onRoot().captureRoboImage(File(out, "$name.png").path)
    }

    private fun tap(text: String) {
        rule.onAllNodesWithText(text).onFirst().performClick()
        rule.waitForIdle()
    }

    private fun back() {
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun boxScreens() {
        val disc = rule.activity.container.box.discovery
        listOf(
            FoundDevice("BirdBox-Ahlatlibel", "DC:A6:32:4A:91:0C", -58),
            FoundDevice("BirdBox-Lab", "DC:A6:32:11:7E:02", -81),
            FoundDevice("JBL Flip 5", "F8:DF:15:3C:22:A1", -66),
            FoundDevice("Galaxy Buds2", "58:A6:39:0B:44:10", null, bonded = true),
        ).forEach { disc.add(it) }
        tap("Box")
        shot("6_box_connect")

        seed()
        shot("7_box_dashboard", settle = 1500)

        tap("All 17")
        shot("8_box_gallery", settle = 1500)

        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Northern Bald Ibis"))
        rule.waitForIdle()
        rule.onAllNodesWithText("Northern Bald Ibis").onFirst().performClick()
        shot("9_box_capture", settle = 1000)

        back(); back()
        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Day report"))
        tap("Day report")
        shot("10_box_report", settle = 800)
    }
}
