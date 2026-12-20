package io.github.alazcelik.birdcall.box

import io.github.alazcelik.birdcall.data.Iucn
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// Data exchanged with a BirdBox (see box/PROTOCOL.md). Parsing is lenient: missing or null
// fields fall back to defaults so a newer box never crashes an older app.

internal fun JSONObject.str(name: String): String = if (isNull(name)) "" else optString(name, "")
internal fun JSONObject.dbl(name: String): Double? = if (isNull(name)) null else optDouble(name).takeIf { !it.isNaN() }
internal fun JSONObject.bool(name: String, d: Boolean = false): Boolean = if (isNull(name)) d else optBoolean(name, d)
internal fun JSONObject.int(name: String, d: Int = 0): Int = if (isNull(name)) d else optInt(name, d)
internal fun JSONObject.lng(name: String, d: Long = 0): Long = if (isNull(name)) d else optLong(name, d)
internal fun JSONObject.obj(name: String): JSONObject? = if (isNull(name)) null else optJSONObject(name)

enum class CaptureKind { SPECIES, THREAT, UNKNOWN;
    companion object {
        fun parse(s: String) = when (s.lowercase()) { "threat" -> THREAT; "unknown" -> UNKNOWN; else -> SPECIES }
    }
}

/** Second-model (Perch) check of a capture. */
enum class Verdict(val label: String) {
    CONFIRMED("Confirmed"), LIKELY("Likely"), DISPUTED("Disputed"), NOT_CHECKABLE("Not checkable"), PENDING("Checking");
    companion object {
        fun parse(s: String) = when (s.lowercase()) {
            "confirmed" -> CONFIRMED
            "likely" -> LIKELY
            "disputed" -> DISPUTED
            "n/a", "na" -> NOT_CHECKABLE
            else -> PENDING
        }
    }
}

/** One capture: an animal (or threat sound) heard continuously, with an optional short clip. */
data class BoxEvent(
    val id: Long,
    val kind: CaptureKind,
    val scientific: String,
    val common: String,
    val group: String,
    val iucnCode: String,
    val firstTs: Double,
    val lastTs: Double,
    val detections: Int,
    val confidence: Float,
    val possible: Boolean = false,
    val unusual: Boolean = false,
    val geoProb: Float? = null,
    val verdictRaw: String = "",
    val perchTop: String = "",
    val callType: String = "",
    val callTypeProb: Float? = null,
    val watch: Boolean = false,
    val alerted: Boolean = false,
    val clip: Boolean = false,
    val clipS: Float = 0f,
) {
    val iucn: Iucn get() = Iucn.parse(iucnCode)
    val threatened: Boolean get() = kind == CaptureKind.SPECIES && iucn.isThreatened
    val verdict: Verdict get() = Verdict.parse(verdictRaw)
    val firstMs: Long get() = (firstTs * 1000).toLong()
    val lastMs: Long get() = (lastTs * 1000).toLong()
    val isBird: Boolean get() = kind == CaptureKind.SPECIES && group == "bird"
    /** Worth an alert on the phone: threatened species, watch-list species or a threat sound. */
    val alertWorthy: Boolean get() = threatened || watch || kind == CaptureKind.THREAT

    val displayName: String get() = when {
        kind == CaptureKind.UNKNOWN -> common.ifBlank { "Unknown sound" }
        else -> common.ifBlank { scientific.ifBlank { "Unknown" } }
    }

    /** "Mallard 0.71, Northern Bald Ibis 0.36" → [(Mallard, 0.71), (Northern Bald Ibis, 0.36)]. */
    val perchGuesses: List<Pair<String, Float>> get() = perchTop.split(',').mapNotNull { part ->
        val t = part.trim()
        val sp = t.lastIndexOf(' ')
        if (sp <= 0) return@mapNotNull null
        val p = t.substring(sp + 1).toFloatOrNull() ?: return@mapNotNull null
        t.substring(0, sp).trim() to p
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("kind", kind.name.lowercase()).put("scientific", scientific).put("common", common)
        .put("group", group).put("iucn", iucnCode).put("first_ts", firstTs).put("last_ts", lastTs)
        .put("detections", detections).put("confidence", confidence.toDouble()).put("possible", possible)
        .put("unusual", unusual).put("geo_prob", geoProb?.toDouble() ?: JSONObject.NULL).put("verdict", verdictRaw)
        .put("perch_top", perchTop).put("call_type", callType)
        .put("call_type_prob", callTypeProb?.toDouble() ?: JSONObject.NULL).put("watch", watch)
        .put("alerted", alerted).put("clip", clip).put("clip_s", clipS.toDouble())

    companion object {
        fun parse(o: JSONObject) = BoxEvent(
            id = o.lng("id"),
            kind = CaptureKind.parse(o.str("kind")),
            scientific = o.str("scientific"),
            common = o.str("common"),
            group = o.str("group").lowercase(),
            iucnCode = o.str("iucn"),
            firstTs = o.dbl("first_ts") ?: 0.0,
            lastTs = o.dbl("last_ts") ?: o.dbl("first_ts") ?: 0.0,
            detections = o.int("detections", 1),
            confidence = (o.dbl("confidence") ?: 0.0).toFloat(),
            possible = o.bool("possible"),
            unusual = o.bool("unusual"),
            geoProb = o.dbl("geo_prob")?.toFloat(),
            verdictRaw = o.str("verdict"),
            perchTop = o.str("perch_top"),
            callType = o.str("call_type"),
            callTypeProb = o.dbl("call_type_prob")?.toFloat(),
            watch = o.bool("watch"),
            alerted = o.bool("alerted"),
            clip = o.bool("clip"),
            clipS = (o.dbl("clip_s") ?: 0.0).toFloat(),
        )
    }
}

data class BoxSettings(
    val threshold: Float = 0.5f,
    val watchList: List<String> = emptyList(),
    val unknownSounds: Boolean = true,
    val otherAnimals: Boolean = true,
) {
    companion object {
        fun parse(o: JSONObject?) = if (o == null) BoxSettings() else BoxSettings(
            threshold = (o.dbl("threshold") ?: 0.5).toFloat(),
            watchList = o.optJSONArray("watch_list")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            unknownSounds = o.bool("unknown_sounds", true),
            otherAnimals = o.bool("other_animals", true),
        )
    }
}

data class TodayCounts(val captures: Int = 0, val species: Int = 0, val threatened: Int = 0, val unknown: Int = 0)

data class BoxStatus(
    val time: Double = 0.0,
    val timeOk: Boolean = false,
    val uptimeS: Long = 0,
    val recording: Boolean = false,
    val paused: Boolean = false,
    val micOk: Boolean = false,
    val micName: String = "",
    val levelDb: Float? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationSource: String = "",
    val today: TodayCounts = TodayCounts(),
    val totalCaptures: Int = 0,
    val lastEvent: BoxEvent? = null,
    val diskFreeMb: Long? = null,
    val cpuTempC: Float? = null,
    val powerOk: Boolean = true,
    val powerWarning: Boolean = false,
    val clients: Int = 1,
    val settings: BoxSettings = BoxSettings(),
) {
    companion object {
        fun parse(o: JSONObject): BoxStatus {
            val mic = o.obj("mic")
            val t = o.obj("today")
            return BoxStatus(
                time = o.dbl("time") ?: 0.0,
                timeOk = o.bool("time_ok"),
                uptimeS = o.lng("uptime_s"),
                recording = o.bool("recording"),
                paused = o.bool("paused"),
                micOk = mic?.bool("ok") ?: false,
                micName = mic?.str("name") ?: "",
                levelDb = o.dbl("level_db")?.toFloat(),
                latitude = o.dbl("latitude"),
                longitude = o.dbl("longitude"),
                locationSource = o.str("location_source"),
                today = if (t == null) TodayCounts() else TodayCounts(t.int("captures"), t.int("species"), t.int("threatened"), t.int("unknown")),
                totalCaptures = o.int("total_captures"),
                lastEvent = o.obj("last_event")?.let { BoxEvent.parse(it) },
                diskFreeMb = if (o.has("disk_free_mb") && !o.isNull("disk_free_mb")) o.optLong("disk_free_mb") else null,
                cpuTempC = o.dbl("cpu_temp_c")?.toFloat(),
                powerOk = o.bool("power_ok", true),
                powerWarning = o.bool("power_warning"),
                clients = o.int("clients", 1),
                settings = BoxSettings.parse(o.obj("settings")),
            )
        }
    }
}

data class BoxInfo(val name: String, val id: String, val version: String, val protocol: Int) {
    companion object {
        fun parse(o: JSONObject?) = BoxInfo(
            name = o?.str("name")?.ifBlank { null } ?: "BirdBox",
            id = o?.str("id")?.ifBlank { null } ?: "box",
            version = o?.str("version") ?: "",
            protocol = o?.int("protocol", 1) ?: 1,
        )
    }
}

data class SpeciesDay(
    val scientific: String,
    val common: String,
    val group: String,
    val iucnCode: String,
    val captures: Int,
    val best: Float,
    val hours: IntArray,
) {
    val iucn: Iucn get() = Iucn.parse(iucnCode)
    override fun equals(other: Any?) = other is SpeciesDay && other.scientific == scientific && other.captures == captures &&
        other.best == best && other.hours.contentEquals(hours) && other.common == common
    override fun hashCode() = scientific.hashCode() * 31 + hours.contentHashCode()
}

data class DaySummary(
    val day: String,
    val species: List<SpeciesDay>,
    val callTypes: Map<String, Int>,
    val unknown: Int,
    /** Threat sounds (gunshot, chainsaw...) heard that day. Only known when computed from the cache. */
    val threats: Int = 0,
) {
    val captures: Int get() = species.sumOf { it.captures }
    val hourTotals: IntArray get() = IntArray(24) { h -> species.sumOf { it.hours[h] } }

    companion object {
        fun parse(o: JSONObject): DaySummary {
            val arr = o.optJSONArray("species") ?: JSONArray()
            val species = (0 until arr.length()).map { i ->
                val s = arr.getJSONObject(i)
                val h = s.optJSONArray("hours")
                SpeciesDay(
                    scientific = s.str("scientific"), common = s.str("common"), group = s.str("group").lowercase(),
                    iucnCode = s.str("iucn"), captures = s.int("captures"), best = (s.dbl("best") ?: 0.0).toFloat(),
                    hours = IntArray(24) { k -> h?.optInt(k, 0) ?: 0 },
                )
            }
            val ct = o.optJSONObject("call_types")
            val callTypes = buildMap { ct?.keys()?.forEach { k -> put(k, ct.optInt(k)) } }
            return DaySummary(o.str("day"), species, callTypes, o.int("unknown"))
        }

        /** The same summary computed from cached captures, for browsing while the box is out of reach. */
        fun fromEvents(events: List<BoxEvent>, day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): DaySummary {
            val ofDay = events.filter { Instant.ofEpochMilli(it.firstMs).atZone(zone).toLocalDate() == day }
            val species = ofDay.filter { it.kind == CaptureKind.SPECIES }.groupBy { it.scientific }.map { (sci, list) ->
                val hours = IntArray(24)
                list.forEach { hours[Instant.ofEpochMilli(it.firstMs).atZone(zone).hour]++ }
                val f = list.first()
                SpeciesDay(sci, f.common, f.group, f.iucnCode, list.size, list.maxOf { it.confidence }, hours)
            }.sortedByDescending { it.captures }
            val callTypes = ofDay.filter { it.callType.isNotBlank() }.groupingBy { it.callType }.eachCount()
            return DaySummary(
                day.toString(), species, callTypes,
                unknown = ofDay.count { it.kind == CaptureKind.UNKNOWN },
                threats = ofDay.count { it.kind == CaptureKind.THREAT },
            )
        }
    }
}

sealed interface BoxPush {
    data class Event(val event: BoxEvent) : BoxPush
    data class Status(val status: BoxStatus) : BoxPush
}
