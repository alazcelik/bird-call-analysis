package io.github.alazcelik.birdcall.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt

object Fmt {
    private val zone get() = ZoneId.systemDefault()
    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private val clockSec = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val day = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
    private val full = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)

    fun time(ms: Long): String = clock.format(Instant.ofEpochMilli(ms).atZone(zone))
    fun timeSec(ms: Long): String = clockSec.format(Instant.ofEpochMilli(ms).atZone(zone))
    fun dateTime(ms: Long): String = full.format(Instant.ofEpochMilli(ms).atZone(zone))
    fun localDate(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun dayLabel(date: LocalDate): String {
        val today = LocalDate.now()
        return when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> day.format(date)
        }
    }

    fun elapsed(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
    }

    fun ago(ms: Long, now: Long): String {
        val s = ((now - ms) / 1000).coerceAtLeast(0)
        return when {
            s < 5 -> "now"
            s < 60 -> "${s}s ago"
            s < 3600 -> "${s / 60} min ago"
            else -> "${s / 3600} h ago"
        }
    }

    fun percent(v: Float): String = "${(v * 100).roundToInt()}%"

    fun distance(m: Double): String = if (m < 1000) "${m.roundToInt()} m" else "%.1f km".format(m / 1000)

    fun coords(lat: Double, lon: Double): String = "%.5f, %.5f".format(Locale.ROOT, lat, lon)

    private val compassPoints = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
    fun cardinal(deg: Double): String = compassPoints[(((deg % 360) + 360) % 360 / 22.5).roundToInt() % 16]
}
