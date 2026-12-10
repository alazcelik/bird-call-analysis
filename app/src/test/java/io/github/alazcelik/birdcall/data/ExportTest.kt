package io.github.alazcelik.birdcall.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class ExportTest {
    private val header = listOf(
        "id", "common_name", "scientific_name", "group", "iucn", "threatened", "first_heard", "last_heard",
        "calls", "max_confidence", "possible", "expected_here", "unusual_here", "lat", "lon", "accuracy_m",
        "status", "note", "clip_file",
    )

    private fun entry(
        id: Long,
        name: String = "Common Chaffinch",
        lat: Double? = 39.9876543,
        lon: Double? = 32.1234567,
        iucn: Iucn = Iucn.LC,
        note: String = "",
    ) = LogEntry(
        id = id,
        speciesIx = 0,
        scientific = "Fringilla coelebs",
        commonName = name,
        group = SoundGroup.BIRD,
        iucn = iucn,
        firstMs = 1_780_000_000_000,
        lastMs = 1_780_000_060_000,
        calls = 7,
        confidence = 0.8764f,
        possible = false,
        geoProb = 0.25f,
        unusual = false,
        lat = lat,
        lon = lon,
        accuracyM = 4.6f,
        clipPath = "/data/user/0/app/files/clips/clip_1.wav",
        status = ReviewStatus.CONFIRMED,
        note = note,
    )

    @Test
    fun csvHasHeaderAndOneLinePerEntry() {
        val text = Export.csv(listOf(entry(1), entry(2, lat = null, lon = null)))
        val rows = Csv.read(StringReader(text))
        assertEquals(3, rows.size)
        assertEquals(header, rows[0])
        rows.forEach { assertEquals(header.size, it.size) }
    }

    @Test
    fun csvValuesAreFormatted() {
        val rows = Csv.read(StringReader(Export.csv(listOf(entry(5, iucn = Iucn.EN)))))
        val r = header.zip(rows[1]).toMap()
        assertEquals("5", r["id"])
        assertEquals("Fringilla coelebs", r["scientific_name"])
        assertEquals("Bird", r["group"])
        assertEquals("EN", r["iucn"])
        assertEquals("true", r["threatened"])
        assertEquals("7", r["calls"])
        assertEquals("0.876", r["max_confidence"])
        assertEquals("false", r["possible"])
        assertEquals("0.250", r["expected_here"])
        assertEquals("39.987654", r["lat"])
        assertEquals("32.123457", r["lon"])
        assertEquals("5", r["accuracy_m"])
        assertEquals("confirmed", r["status"])
        assertEquals("clip_1.wav", r["clip_file"])
        assertTrue(r.getValue("first_heard").matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d.*""")))
    }

    @Test
    fun csvMissingValuesAreEmpty() {
        val e = entry(1, lat = null, lon = null).copy(geoProb = null, accuracyM = null, clipPath = null)
        val r = header.zip(Csv.read(StringReader(Export.csv(listOf(e))))[1]).toMap()
        assertEquals("", r["lat"])
        assertEquals("", r["lon"])
        assertEquals("", r["expected_here"])
        assertEquals("", r["accuracy_m"])
        assertEquals("", r["clip_file"])
    }

    @Test
    fun csvEscapesCommasQuotesAndNewlines() {
        val name = "Chaffinch, the \"common\" one"
        val note = "two\nlines"
        val text = Export.csv(listOf(entry(1, name = name, note = note)))
        assertTrue(text.contains("\"Chaffinch, the \"\"common\"\" one\""))
        val r = header.zip(Csv.read(StringReader(text))[1]).toMap()
        assertEquals(name, r["common_name"])
        assertEquals(note, r["note"])
    }

    @Test
    fun emptyCsvIsJustHeader() {
        assertEquals(header.joinToString(",") + "\n", Export.csv(emptyList()))
    }

    private fun assertBalanced(json: String) {
        var braces = 0
        var brackets = 0
        var inString = false
        var i = 0
        while (i < json.length) {
            val c = json[i]
            if (inString) {
                assertFalse("raw control char in string at $i", c < ' ')
                if (c == '\\') i++ else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{' -> braces++
                '}' -> braces--
                '[' -> brackets++
                ']' -> brackets--
            }
            assertTrue(braces >= 0 && brackets >= 0)
            i++
        }
        assertFalse("unterminated string", inString)
        assertEquals(0, braces)
        assertEquals(0, brackets)
    }

    @Test
    fun geoJsonSkipsEntriesWithoutLocation() {
        val json = Export.geoJson(listOf(entry(1), entry(2, lat = null, lon = null), entry(3, lat = 1.0, lon = null)))
        assertBalanced(json)
        assertTrue(json.startsWith("{\"type\":\"FeatureCollection\",\"features\":["))
        assertEquals(1, Regex("\"type\":\"Feature\"").findAll(json).count())
        assertTrue(json.contains("\"id\":1"))
        assertFalse(json.contains("\"id\":2"))
        assertFalse(json.contains("\"id\":3"))
    }

    @Test
    fun geoJsonCoordinatesAreLonLat() {
        val json = Export.geoJson(listOf(entry(1, lat = 39.9876543, lon = 32.1234567)))
        assertTrue(json, json.contains("\"coordinates\":[32.123457,39.987654]"))
    }

    @Test
    fun geoJsonPropertiesHaveProperTypes() {
        val json = Export.geoJson(listOf(entry(1)))
        assertTrue(json.contains("\"threatened\":false"))
        assertTrue(json.contains("\"calls\":7"))
        assertTrue(json.contains("\"accuracy_m\":5"))
        assertTrue(json.contains("\"max_confidence\":\"0.876\""))
        assertTrue(json.contains("\"common_name\":\"Common Chaffinch\""))
    }

    @Test
    fun geoJsonEscapesStrings() {
        val json = Export.geoJson(listOf(entry(1, name = "Say \"hi\" \\ there", note = "a\nb\tc")))
        assertBalanced(json)
        assertTrue(json, json.contains("\"common_name\":\"Say \\\"hi\\\" \\\\ there\""))
        assertTrue(json, json.contains("\"note\":\"a\\nb\\u0009c\""))
    }

    @Test
    fun geoJsonMultipleFeaturesAreCommaSeparated() {
        val json = Export.geoJson(listOf(entry(1), entry(2, lat = null, lon = null), entry(3)))
        assertBalanced(json)
        assertEquals(2, Regex("\"type\":\"Feature\"").findAll(json).count())
        assertTrue(json.contains("}},{\"type\":\"Feature\""))
        assertTrue(json.endsWith("}}]}"))
    }

    @Test
    fun emptyGeoJson() {
        assertEquals("{\"type\":\"FeatureCollection\",\"features\":[]}", Export.geoJson(emptyList()))
    }
}
