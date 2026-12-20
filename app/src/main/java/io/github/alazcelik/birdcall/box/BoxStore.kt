package io.github.alazcelik.birdcall.box

import android.content.SharedPreferences
import org.json.JSONArray
import java.io.File

/**
 * Captures copied from one box: filesDir/box/<boxId>/ with events.json, thumbs/<id>.jpg and
 * clips/<id>.webm. Kept apart from the phone's own field log.
 */
class BoxCache(val dir: File) {
    private val eventsFile = File(dir, "events.json")
    val thumbsDir = File(dir, "thumbs")
    val clipsDir = File(dir, "clips")

    fun thumbFile(id: Long) = File(thumbsDir, "$id.jpg")
    fun clipFile(id: Long) = File(clipsDir, "$id.webm")

    @Synchronized
    fun load(): List<BoxEvent> {
        if (!eventsFile.exists()) return emptyList()
        return runCatching {
            val a = JSONArray(eventsFile.readText())
            (0 until a.length()).map { BoxEvent.parse(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    /** Writes all events atomically (newest last). */
    @Synchronized
    fun save(events: Collection<BoxEvent>) {
        dir.mkdirs()
        val a = JSONArray()
        events.sortedBy { it.id }.forEach { a.put(it.toJson()) }
        val tmp = File(dir, "events.json.tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(eventsFile)) { eventsFile.delete(); tmp.renameTo(eventsFile) }
    }

    /** Forgets a stale clip/thumb when a capture changes (e.g. its clip was saved later). */
    fun invalidate(id: Long) {
        thumbFile(id).delete()
        clipFile(id).delete()
    }

    fun clear() { dir.deleteRecursively() }

    companion object {
        /** Merges [updates] into [current] by id (updates win); result sorted newest first. */
        fun merge(current: List<BoxEvent>, updates: List<BoxEvent>): List<BoxEvent> {
            if (updates.isEmpty()) return current
            val byId = LinkedHashMap<Long, BoxEvent>(current.size + updates.size)
            current.forEach { byId[it.id] = it }
            updates.forEach { byId[it.id] = it }
            return byId.values.sortedWith(compareByDescending<BoxEvent> { it.firstTs }.thenByDescending { it.id })
        }

        /** Keeps a box id usable as a folder name. */
        fun safeName(boxId: String) = boxId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "box" }
    }
}

enum class BoxLink { BLUETOOTH, WIFI }

/** The last box the phone talked to, so reconnecting is one tap. */
data class RememberedBox(
    val link: BoxLink,
    /** Bluetooth MAC address, or IP / host name for Wi-Fi. */
    val address: String,
    val name: String,
    val boxId: String,
    val code: String,
    val port: Int = TcpTransport.DEFAULT_PORT,
    val lastSyncMs: Long = 0,
) {
    companion object {
        fun read(p: SharedPreferences): RememberedBox? {
            val address = p.getString("address", null) ?: return null
            return RememberedBox(
                link = runCatching { BoxLink.valueOf(p.getString("link", "")!!) }.getOrDefault(BoxLink.BLUETOOTH),
                address = address,
                name = p.getString("name", null) ?: "BirdBox",
                boxId = p.getString("boxId", null) ?: "box",
                code = p.getString("code", null) ?: "",
                port = p.getInt("port", TcpTransport.DEFAULT_PORT),
                lastSyncMs = p.getLong("lastSyncMs", 0),
            )
        }

        fun write(p: SharedPreferences, b: RememberedBox?) {
            val e = p.edit().clear()
            if (b != null) {
                e.putString("link", b.link.name).putString("address", b.address).putString("name", b.name)
                    .putString("boxId", b.boxId).putString("code", b.code).putInt("port", b.port)
                    .putLong("lastSyncMs", b.lastSyncMs)
            }
            e.apply()
        }
    }
}
