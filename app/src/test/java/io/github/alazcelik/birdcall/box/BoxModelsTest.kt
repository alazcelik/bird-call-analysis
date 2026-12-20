package io.github.alazcelik.birdcall.box

import io.github.alazcelik.birdcall.data.Iucn
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneOffset

class BoxModelsTest {
    // The example from box/PROTOCOL.md.
    private val ibis = """{
      "id": 12, "kind": "species",
      "scientific": "Geronticus eremita", "common": "Northern Bald Ibis",
      "group": "bird", "iucn": "EN",
      "first_ts": 1797453815.0, "last_ts": 1797453840.0,
      "detections": 6, "confidence": 0.69, "possible": false, "unusual": true, "geo_prob": 0.0,
      "verdict": "likely", "perch_top": "Mallard 0.71, Northern Bald Ibis 0.36",
      "call_type": "flight", "call_type_prob": 0.81,
      "watch": false, "alerted": true, "clip": true, "clip_s": 8.0
    }"""

    @Test
    fun parsesProtocolExampleEvent() {
        val e = BoxEvent.parse(JSONObject(ibis))
        assertEquals(12L, e.id)
        assertEquals(CaptureKind.SPECIES, e.kind)
        assertEquals(Iucn.EN, e.iucn)
        assertTrue(e.threatened)
        assertTrue(e.alertWorthy)
        assertTrue(e.isBird)
        assertEquals(1797453815000L, e.firstMs)
        assertEquals(0.69f, e.confidence, 1e-6f)
        assertEquals(0f, e.geoProb!!, 0f)
        assertEquals(Verdict.LIKELY, e.verdict)
        assertEquals("flight", e.callType)
        assertEquals(0.81f, e.callTypeProb!!, 1e-6f)
        assertEquals(listOf("Mallard" to 0.71f, "Northern Bald Ibis" to 0.36f), e.perchGuesses)
        assertEquals(8f, e.clipS, 0f)
    }

    @Test
    fun nullsAndMissingFieldsFallBack() {
        val e = BoxEvent.parse(JSONObject("""{"id": 3, "kind": "unknown", "first_ts": 100.5, "iucn": "", "call_type": null, "call_type_prob": null, "geo_prob": null}"""))
        assertEquals(CaptureKind.UNKNOWN, e.kind)
        assertEquals("", e.callType)
        assertNull(e.callTypeProb)
        assertNull(e.geoProb)
        assertEquals(Iucn.NE, e.iucn)
        assertFalse(e.threatened)
        assertEquals("Unknown sound", e.displayName)
        assertEquals(Verdict.PENDING, e.verdict)
        assertEquals(100.5, e.lastTs, 0.0)
    }

    @Test
    fun threatSoundsAndWatchListAlert() {
        val gun = BoxEvent.parse(JSONObject("""{"id": 4, "kind": "threat", "common": "Gun", "group": "noise", "first_ts": 1}"""))
        assertTrue(gun.alertWorthy)
        assertFalse(gun.threatened)
        val wolf = BoxEvent.parse(JSONObject("""{"id": 5, "kind": "species", "common": "Gray Wolf", "group": "mammal", "iucn": "LC", "watch": true, "first_ts": 1}"""))
        assertTrue(wolf.alertWorthy)
        assertFalse(wolf.isBird)
        assertEquals(Verdict.NOT_CHECKABLE, Verdict.parse("n/a"))
        assertEquals(Verdict.CONFIRMED, Verdict.parse("confirmed"))
        assertEquals(Verdict.DISPUTED, Verdict.parse("disputed"))
    }

    @Test
    fun eventJsonRoundTrip() {
        val e = BoxEvent.parse(JSONObject(ibis))
        assertEquals(e, BoxEvent.parse(e.toJson()))
        val bare = BoxEvent.parse(JSONObject("""{"id": 9, "kind": "unknown", "first_ts": 5}"""))
        assertEquals(bare, BoxEvent.parse(bare.toJson()))
    }

    @Test
    fun parsesStatus() {
        val s = BoxStatus.parse(JSONObject("""{
          "time": 1797453793.2, "time_ok": false, "uptime_s": 5321, "recording": true, "paused": false,
          "mic": {"ok": true, "name": "DJI MIC MINI"}, "level_db": -48.5,
          "latitude": 39.93, "longitude": 32.85, "location_source": "phone",
          "today": {"captures": 41, "species": 12, "threatened": 1, "unknown": 3},
          "total_captures": 230, "last_event": null, "disk_free_mb": 20480, "cpu_temp_c": 51.2,
          "power_ok": false, "power_warning": true, "clients": 1,
          "settings": {"threshold": 0.5, "watch_list": ["Canis lupus"], "unknown_sounds": true, "other_animals": true}
        }"""))
        assertFalse(s.timeOk)
        assertEquals(5321L, s.uptimeS)
        assertTrue(s.micOk)
        assertEquals(-48.5f, s.levelDb!!, 0f)
        assertEquals(39.93, s.latitude!!, 0.0)
        assertEquals(TodayCounts(41, 12, 1, 3), s.today)
        assertNull(s.lastEvent)
        assertEquals(20480L, s.diskFreeMb)
        assertFalse(s.powerOk)
        assertTrue(s.powerWarning)
        assertEquals(listOf("Canis lupus"), s.settings.watchList)
        assertEquals(0.5f, s.settings.threshold, 0f)
    }

    @Test
    fun parsesSummary() {
        val hours = (0 until 24).map { if (it == 7) 5 else if (it == 8) 2 else 0 }
        val s = DaySummary.parse(JSONObject().put("day", "2026-12-20").put("unknown", 3)
            .put("call_types", JSONObject().put("song", 3).put("call", 4))
            .put("species", org.json.JSONArray().put(JSONObject().put("scientific", "Parus major").put("common", "Great Tit")
                .put("group", "bird").put("iucn", "LC").put("captures", 7).put("best", 0.91).put("hours", org.json.JSONArray(hours)))))
        assertEquals(1, s.species.size)
        assertEquals(5, s.species[0].hours[7])
        assertEquals(7, s.captures)
        assertEquals(mapOf("song" to 3, "call" to 4), s.callTypes)
        assertEquals(7, s.hourTotals.sum())
    }

    @Test
    fun summaryFromCachedEvents() {
        val day = LocalDate.of(2026, 12, 20)
        val t0 = day.atTime(7, 15).toEpochSecond(ZoneOffset.UTC).toDouble()
        fun ev(id: Long, kind: String, sci: String, at: Double, ct: String = "") = BoxEvent.parse(JSONObject()
            .put("id", id).put("kind", kind).put("scientific", sci).put("common", sci).put("group", "bird")
            .put("first_ts", at).put("confidence", 0.5 + id / 100.0).put("call_type", ct))
        val events = listOf(
            ev(1, "species", "Parus major", t0, "song"),
            ev(2, "species", "Parus major", t0 + 3600, "song"),
            ev(3, "species", "Garrulus glandarius", t0, "call"),
            ev(4, "unknown", "", t0),
            ev(5, "threat", "Gun", t0),
            ev(6, "species", "Parus major", t0 - 86_400), // previous day
        )
        val s = DaySummary.fromEvents(events, day, ZoneOffset.UTC)
        assertEquals(listOf("Parus major", "Garrulus glandarius"), s.species.map { it.scientific })
        assertEquals(1, s.species[0].hours[7])
        assertEquals(1, s.species[0].hours[8])
        assertEquals(0.52f, s.species[0].best, 1e-6f)
        assertEquals(mapOf("song" to 2, "call" to 1), s.callTypes)
        assertEquals(1, s.unknown)
        assertEquals(1, s.threats)
    }

    @Test
    fun cacheMergesAndPersists() {
        val dir = Files.createTempDirectory("box").toFile()
        try {
            val cache = BoxCache(dir)
            assertTrue(cache.load().isEmpty())
            val a = BoxEvent.parse(JSONObject(ibis))
            val b = a.copy(id = 13, firstTs = a.firstTs + 60, verdictRaw = "")
            var all = BoxCache.merge(emptyList(), listOf(a, b))
            assertEquals(listOf(13L, 12L), all.map { it.id }) // newest first
            all = BoxCache.merge(all, listOf(b.copy(verdictRaw = "confirmed")))
            assertEquals(2, all.size)
            assertEquals(Verdict.CONFIRMED, all.first { it.id == 13L }.verdict)
            cache.save(all)
            assertEquals(all.toSet(), BoxCache(dir).load().toSet())
            assertTrue(cache.thumbFile(13).path.endsWith("thumbs/13.jpg"))
            assertTrue(cache.clipFile(13).path.endsWith("clips/13.webm"))
            assertEquals("b8_27_eb_01", BoxCache.safeName("b8:27:eb:01"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun devicesSortBoxesFirst() {
        val list = listOf(
            FoundDevice("JBL Flip", "A", -40),
            FoundDevice("BirdBox-Okul", "B", -85),
            FoundDevice("BirdBox-Lab", "C", -55, bonded = true),
            FoundDevice("Headset", "D", null, bonded = true),
        ).sortedForBoxes()
        assertEquals(listOf("C", "B", "A", "D"), list.map { it.address })
        assertEquals(4, list[0].bars)
        assertEquals(1, list[1].bars)
        assertNull(list[3].bars)
    }
}
