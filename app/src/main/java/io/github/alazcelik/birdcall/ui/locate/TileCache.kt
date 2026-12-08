package io.github.alazcelik.birdcall.ui.locate

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class TileLayer(
    val id: String,
    val minZoom: Int,
    val maxZoom: Int,
    val isOverlay: Boolean,
) {
    ESRI_IMAGERY("esri_img", 1, 18, false),
    ESRI_TRANSPORT("esri_tr", 1, 18, true),
    ESRI_LABELS("esri_lbl", 1, 18, true),
    OPEN_TOPO("opentopo", 1, 17, false),
    ESRI_TOPO("esri_topo", 1, 18, false),
    OSM_STANDARD("osm", 1, 19, false),
    ;

    fun tileUrl(z: Int, x: Int, y: Int): String = when (this) {
        ESRI_IMAGERY -> "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x"
        ESRI_TRANSPORT -> "https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Transportation/MapServer/tile/$z/$y/$x"
        ESRI_LABELS -> "https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/$z/$y/$x"
        OPEN_TOPO -> "https://tile.opentopomap.org/$z/$x/$y.png"
        ESRI_TOPO -> "https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/$z/$y/$x"
        OSM_STANDARD -> "https://tile.openstreetmap.org/$z/$x/$y.png"
    }
}

enum class TileMapStyle(
    val label: String,
    val attribution: String,
    val darkBackground: Boolean,
    val layers: List<TileLayer>,
) {
    HYBRID("Hybrid", "© Esri", true, listOf(TileLayer.ESRI_IMAGERY, TileLayer.ESRI_TRANSPORT, TileLayer.ESRI_LABELS)),
    TOPO("Topo", "© OpenTopoMap · OSM", false, listOf(TileLayer.OPEN_TOPO)),
    TERRAIN("Terrain", "© Esri", false, listOf(TileLayer.ESRI_TOPO)),
    STREET("Street", "© OpenStreetMap", false, listOf(TileLayer.OSM_STANDARD)),
    ;

    val maxTileZoom: Int get() = layers.first().maxZoom
}

data class TileKey(
    val layer: TileLayer,
    val z: Int,
    val x: Int,
    val y: Int,
)

data class ParentTileFallback(
    val bitmap: ImageBitmap,
    val srcX: Int,
    val srcY: Int,
    val srcW: Int,
    val srcH: Int,
)

class TileCache(private val cacheDir: File) {
    private val memoryCache = LruCache<TileKey, ImageBitmap>(MAX_MEMORY_TILES)
    private val inFlight: MutableSet<TileKey> = ConcurrentHashMap.newKeySet()
    private val failedCooldowns = ConcurrentHashMap<TileKey, Long>()
    private val writeCounter = AtomicInteger(0)
    private val trimRunning = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(4))

    fun getMemory(key: TileKey): ImageBitmap? = synchronized(memoryCache) {
        memoryCache.get(key)
    }

    private fun putMemory(key: TileKey, bitmap: ImageBitmap) {
        synchronized(memoryCache) {
            memoryCache.put(key, bitmap)
        }
    }

    fun findParentFallback(key: TileKey): ParentTileFallback? {
        for (dz in 1..4) {
            val pz = key.z - dz
            if (pz < key.layer.minZoom) break
            val px = key.x shr dz
            val py = key.y shr dz
            val bmp = getMemory(TileKey(key.layer, pz, px, py)) ?: continue
            val scale = 1 shl dz
            val cellW = bmp.width / scale
            val cellH = bmp.height / scale
            val localX = key.x and (scale - 1)
            val localY = key.y and (scale - 1)
            return ParentTileFallback(
                bitmap = bmp,
                srcX = localX * cellW,
                srcY = localY * cellH,
                srcW = cellW.coerceAtLeast(1),
                srcH = cellH.coerceAtLeast(1),
            )
        }
        return null
    }

    fun request(key: TileKey, onLoaded: () -> Unit) {
        if (getMemory(key) != null) return

        val now = System.currentTimeMillis()
        val failedAt = failedCooldowns[key]
        if (failedAt != null) {
            if (now - failedAt < FAILED_COOLDOWN_MS) return
            failedCooldowns.remove(key, failedAt)
        }

        if (!inFlight.add(key)) return

        scope.launch {
            try {
                val diskFile = diskFile(key)
                if (diskFile.isFile && diskFile.length() > 0L) {
                    val diskBmp = BitmapFactory.decodeFile(diskFile.path)
                    if (diskBmp != null) {
                        diskFile.setLastModified(System.currentTimeMillis())
                        putMemory(key, diskBmp.asImageBitmap())
                        notifyLoaded(onLoaded)
                        return@launch
                    } else {
                        diskFile.delete()
                    }
                }

                val bytes = downloadTile(key.layer.tileUrl(key.z, key.x, key.y))
                if (bytes == null || bytes.isEmpty()) {
                    failedCooldowns[key] = System.currentTimeMillis()
                    return@launch
                }

                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (decoded == null) {
                    failedCooldowns[key] = System.currentTimeMillis()
                    return@launch
                }

                writeDiskAtomically(diskFile, bytes)
                putMemory(key, decoded.asImageBitmap())
                failedCooldowns.remove(key)
                notifyLoaded(onLoaded)

                if (writeCounter.incrementAndGet() % TRIM_EVERY_N_WRITES == 0) {
                    scope.launch { trimDiskCacheIfNeeded() }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                failedCooldowns[key] = System.currentTimeMillis()
            } finally {
                inFlight.remove(key)
            }
        }
    }

    private fun notifyLoaded(onLoaded: () -> Unit) {
        try {
            onLoaded()
        } catch (_: Throwable) {
            // Keep tile worker safe from callback exceptions
        }
    }

    private fun diskFile(key: TileKey): File =
        File(cacheDir, "map_tiles/${key.layer.id}/${key.z}/${key.x}_${key.y}.tile")

    private fun downloadTile(urlString: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URI(urlString).toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                return null
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            bytes.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun writeDiskAtomically(diskFile: File, bytes: ByteArray) {
        try {
            diskFile.parentFile?.mkdirs()
            val tmp = File(diskFile.path + ".tmp")
            tmp.outputStream().use { it.write(bytes) }
            if (!tmp.renameTo(diskFile)) {
                if (diskFile.exists() && diskFile.delete() && tmp.renameTo(diskFile)) {
                    return
                }
                tmp.delete()
            }
        } catch (_: Throwable) {
            // Best-effort disk caching
        }
    }

    private fun trimDiskCacheIfNeeded() {
        if (!trimRunning.compareAndSet(false, true)) return
        try {
            val root = File(cacheDir, "map_tiles")
            if (!root.exists()) return
            val files = root.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".tile") }
                .toList()
            var totalBytes = files.sumOf { it.length() }
            if (totalBytes <= MAX_DISK_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (totalBytes <= TRIM_TARGET_BYTES) break
                val len = f.length()
                if (f.delete()) {
                    totalBytes -= len
                }
            }
        } catch (_: Throwable) {
            // Best-effort cache maintenance
        } finally {
            trimRunning.set(false)
        }
    }

    companion object {
        private const val MAX_MEMORY_TILES = 180
        private const val MAX_DISK_BYTES = 64L * 1024L * 1024L
        private const val TRIM_TARGET_BYTES = 48L * 1024L * 1024L
        private const val TRIM_EVERY_N_WRITES = 40
        private const val FAILED_COOLDOWN_MS = 30_000L
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val USER_AGENT = "BirdCallLocator/2.0 (Android; https://github.com/alazcelik/bird-call-analysis)"

        @Volatile
        private var instance: TileCache? = null

        fun shared(context: Context): TileCache =
            instance ?: synchronized(this) {
                instance ?: TileCache((context.applicationContext ?: context).cacheDir).also { instance = it }
            }
    }
}
