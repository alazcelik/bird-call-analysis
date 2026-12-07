package io.github.alazcelik.birdcall.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** CSV and GeoJSON export of the field log (for spreadsheets, QGIS, eBird import prep, reports). */
object Export {
    private val iso = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneId.systemDefault())

    private val columns = listOf(
        "id", "common_name", "scientific_name", "group", "iucn", "threatened", "first_heard", "last_heard",
        "calls", "max_confidence", "possible", "expected_here", "unusual_here", "lat", "lon", "accuracy_m",
        "status", "note", "clip_file",
    )

    private fun row(e: LogEntry): List<Any?> = listOf(
        e.id, e.commonName, e.scientific, e.group.label, e.iucn.code, e.threatened,
        iso.format(Instant.ofEpochMilli(e.firstMs)), iso.format(Instant.ofEpochMilli(e.lastMs)),
        e.calls, "%.3f".format(Locale.ROOT, e.confidence), e.possible,
        e.geoProb?.let { "%.3f".format(Locale.ROOT, it) }, e.unusual,
        e.lat?.let { "%.6f".format(Locale.ROOT, it) }, e.lon?.let { "%.6f".format(Locale.ROOT, it) },
        e.accuracyM?.let { Math.round(it) }, e.status.name.lowercase(), e.note,
        e.clipPath?.substringAfterLast('/'),
    )

    fun csv(entries: List<LogEntry>): String = buildString {
        append(Csv.line(columns)).append('\n')
        entries.forEach { append(Csv.line(row(it))).append('\n') }
    }

    fun geoJson(entries: List<LogEntry>): String = buildString {
        append("{\"type\":\"FeatureCollection\",\"features\":[")
        entries.filter { it.hasLocation }.forEachIndexed { i, e ->
            if (i > 0) append(',')
            append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
            append("%.6f,%.6f".format(Locale.ROOT, e.lon, e.lat))
            append("]},\"properties\":{")
            columns.zip(row(e)).forEachIndexed { j, (k, v) ->
                if (j > 0) append(',')
                append(json(k)).append(':')
                when (v) {
                    null -> append("null")
                    is Boolean, is Number -> append(v.toString())
                    else -> append(json(v.toString()))
                }
            }
            append("}}")
        }
        append("]}")
    }

    private fun json(s: String): String = buildString {
        append('"')
        s.forEach { c ->
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c < ' ' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }
}
