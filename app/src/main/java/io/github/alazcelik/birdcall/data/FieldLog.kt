package io.github.alazcelik.birdcall.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File

enum class ReviewStatus { UNREVIEWED, CONFIRMED, REJECTED }

/** One encounter: a species heard continuously (gaps < ~30 s) at one place. */
data class LogEntry(
    val id: Long = 0,
    val speciesIx: Int,
    val scientific: String,
    val commonName: String,
    val group: SoundGroup,
    val iucn: Iucn,
    val firstMs: Long,
    val lastMs: Long,
    val calls: Int,
    val confidence: Float,
    /** True when only the lowered "threatened species" threshold was met. */
    val possible: Boolean,
    /** Geo-model probability of the species at this place and week (null without GPS). */
    val geoProb: Float?,
    val unusual: Boolean,
    val lat: Double?,
    val lon: Double?,
    val accuracyM: Float?,
    val clipPath: String?,
    val status: ReviewStatus = ReviewStatus.UNREVIEWED,
    val note: String = "",
) {
    val threatened: Boolean get() = iucn.isThreatened
    val hasLocation: Boolean get() = lat != null && lon != null
}

data class Bearing(
    val id: Long = 0,
    val speciesIx: Int,
    val entryId: Long?,
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val bearingDeg: Double,
    val manual: Boolean,
)

/** SQLite-backed field log. Everything stays on the phone. */
class FieldLog(context: Context) {
    private val helper = Helper(context.applicationContext)
    private val clipsDir = File(context.filesDir, "clips").apply { mkdirs() }
    private val version = MutableStateFlow(0L)

    private fun changed() { version.update { it + 1 } }

    fun newClipFile(prefix: String): File = File(clipsDir, "${prefix}_${System.currentTimeMillis()}.wav")

    fun entries(): Flow<List<LogEntry>> = version.map { queryEntries(null, null) }.flowOn(Dispatchers.IO)

    fun entry(id: Long): Flow<LogEntry?> = version.map { queryEntries("id = ?", arrayOf(id.toString())).firstOrNull() }.flowOn(Dispatchers.IO)

    fun bearings(speciesIx: Int): Flow<List<Bearing>> = version.map { queryBearings(speciesIx) }.flowOn(Dispatchers.IO)

    fun allEntries(): List<LogEntry> = queryEntries(null, null)

    fun insert(e: LogEntry): Long = helper.writableDatabase.insert(T_ENTRIES, null, e.toValues()).also { changed() }

    fun update(e: LogEntry) {
        helper.writableDatabase.update(T_ENTRIES, e.toValues(), "id = ?", arrayOf(e.id.toString()))
        changed()
    }

    /** Column-only updates, so the UI never overwrites counts the service is updating. */
    fun setStatus(id: Long, status: ReviewStatus) = setColumn(id, "status", status.name)

    fun setNote(id: Long, note: String) = setColumn(id, "note", note)

    private fun setColumn(id: Long, column: String, value: String) {
        helper.writableDatabase.update(T_ENTRIES, ContentValues().apply { put(column, value) }, "id = ?", arrayOf(id.toString()))
        changed()
    }

    fun getEntry(id: Long): LogEntry? = queryEntries("id = ?", arrayOf(id.toString())).firstOrNull()

    fun delete(id: Long) {
        getEntry(id)?.clipPath?.let { File(it).delete() }
        helper.writableDatabase.delete(T_ENTRIES, "id = ?", arrayOf(id.toString()))
        changed()
    }

    fun deleteAll() {
        helper.writableDatabase.delete(T_ENTRIES, null, null)
        helper.writableDatabase.delete(T_BEARINGS, null, null)
        clipsDir.listFiles()?.forEach { it.delete() }
        changed()
    }

    fun addBearing(b: Bearing): Long = helper.writableDatabase.insert(T_BEARINGS, null, ContentValues().apply {
        put("species_ix", b.speciesIx)
        put("entry_id", b.entryId)
        put("time_ms", b.timeMs)
        put("lat", b.lat)
        put("lon", b.lon)
        put("accuracy", b.accuracyM)
        put("bearing", b.bearingDeg)
        put("manual", if (b.manual) 1 else 0)
    }).also { changed() }

    fun deleteBearing(id: Long) {
        helper.writableDatabase.delete(T_BEARINGS, "id = ?", arrayOf(id.toString()))
        changed()
    }

    fun storageBytes(): Long = (clipsDir.listFiles()?.sumOf { it.length() } ?: 0L) + helper.databaseSize()

    private fun queryEntries(where: String?, args: Array<String>?): List<LogEntry> =
        helper.readableDatabase.query(T_ENTRIES, null, where, args, null, null, "first_ms DESC").use { c ->
            buildList { while (c.moveToNext()) add(c.toEntry()) }
        }

    private fun queryBearings(speciesIx: Int): List<Bearing> =
        helper.readableDatabase.query(T_BEARINGS, null, "species_ix = ?", arrayOf(speciesIx.toString()), null, null, "time_ms ASC").use { c ->
            buildList {
                while (c.moveToNext()) add(
                    Bearing(
                        id = c.long("id"), speciesIx = c.int("species_ix"),
                        entryId = c.longOrNull("entry_id"), timeMs = c.long("time_ms"),
                        lat = c.double("lat"), lon = c.double("lon"), accuracyM = c.float("accuracy"),
                        bearingDeg = c.double("bearing"), manual = c.int("manual") == 1,
                    )
                )
            }
        }

    private fun LogEntry.toValues() = ContentValues().apply {
        put("species_ix", speciesIx)
        put("scientific", scientific)
        put("common", commonName)
        put("grp", group.name)
        put("iucn", iucn.code)
        put("first_ms", firstMs)
        put("last_ms", lastMs)
        put("calls", calls)
        put("confidence", confidence)
        put("possible", if (possible) 1 else 0)
        put("geo_prob", geoProb)
        put("unusual", if (unusual) 1 else 0)
        put("lat", lat)
        put("lon", lon)
        put("accuracy", accuracyM)
        put("clip", clipPath)
        put("status", status.name)
        put("note", note)
    }

    private fun Cursor.toEntry() = LogEntry(
        id = long("id"),
        speciesIx = int("species_ix"),
        scientific = string("scientific"),
        commonName = string("common"),
        group = runCatching { SoundGroup.valueOf(string("grp")) }.getOrDefault(SoundGroup.BIRD),
        iucn = Iucn.parse(string("iucn")),
        firstMs = long("first_ms"),
        lastMs = long("last_ms"),
        calls = int("calls"),
        confidence = float("confidence"),
        possible = int("possible") == 1,
        geoProb = floatOrNull("geo_prob"),
        unusual = int("unusual") == 1,
        lat = doubleOrNull("lat"),
        lon = doubleOrNull("lon"),
        accuracyM = floatOrNull("accuracy"),
        clipPath = stringOrNull("clip"),
        status = runCatching { ReviewStatus.valueOf(string("status")) }.getOrDefault(ReviewStatus.UNREVIEWED),
        note = stringOrNull("note") ?: "",
    )

    private class Helper(private val ctx: Context) : SQLiteOpenHelper(ctx, "fieldlog.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE $T_ENTRIES (
                id INTEGER PRIMARY KEY AUTOINCREMENT, species_ix INTEGER NOT NULL, scientific TEXT NOT NULL,
                common TEXT NOT NULL, grp TEXT NOT NULL, iucn TEXT NOT NULL, first_ms INTEGER NOT NULL,
                last_ms INTEGER NOT NULL, calls INTEGER NOT NULL, confidence REAL NOT NULL, possible INTEGER NOT NULL,
                geo_prob REAL, unusual INTEGER NOT NULL, lat REAL, lon REAL, accuracy REAL, clip TEXT,
                status TEXT NOT NULL, note TEXT)"""
            )
            db.execSQL("CREATE INDEX idx_entries_time ON $T_ENTRIES(first_ms)")
            db.execSQL(
                """CREATE TABLE $T_BEARINGS (
                id INTEGER PRIMARY KEY AUTOINCREMENT, species_ix INTEGER NOT NULL, entry_id INTEGER,
                time_ms INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, accuracy REAL NOT NULL,
                bearing REAL NOT NULL, manual INTEGER NOT NULL)"""
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

        fun databaseSize(): Long = ctx.getDatabasePath("fieldlog.db").length()
    }

    private companion object {
        const val T_ENTRIES = "entries"
        const val T_BEARINGS = "bearings"
    }
}

private fun Cursor.col(n: String) = getColumnIndexOrThrow(n)
private fun Cursor.long(n: String) = getLong(col(n))
private fun Cursor.int(n: String) = getInt(col(n))
private fun Cursor.float(n: String) = getFloat(col(n))
private fun Cursor.double(n: String) = getDouble(col(n))
private fun Cursor.string(n: String) = getString(col(n))
private fun Cursor.stringOrNull(n: String) = if (isNull(col(n))) null else getString(col(n))
private fun Cursor.longOrNull(n: String) = if (isNull(col(n))) null else getLong(col(n))
private fun Cursor.floatOrNull(n: String) = if (isNull(col(n))) null else getFloat(col(n))
private fun Cursor.doubleOrNull(n: String) = if (isNull(col(n))) null else getDouble(col(n))
