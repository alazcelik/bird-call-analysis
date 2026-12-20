package io.github.alazcelik.birdcall.box

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.alazcelik.birdcall.BirdCallApp
import io.github.alazcelik.birdcall.MainActivity
import io.github.alazcelik.birdcall.R
import io.github.alazcelik.birdcall.location.GpsFix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import kotlin.math.roundToInt

sealed interface BoxConn {
    /** Not connected and not trying to. */
    data object Offline : BoxConn
    data class Connecting(val step: String) : BoxConn
    data object Connected : BoxConn
    /** Could not connect. [wrongCode]: the box refused the pairing code. */
    data class Failed(val message: String, val wrongCode: Boolean = false) : BoxConn
    /** Was connected, then the link dropped. */
    data class Lost(val message: String) : BoxConn
}

data class BoxState(
    val remembered: RememberedBox? = null,
    val conn: BoxConn = BoxConn.Offline,
    /** "Bluetooth" or "Wi-Fi" while connected. */
    val link: String = "",
    val info: BoxInfo? = null,
    val status: BoxStatus? = null,
    /** All cached captures, newest first. */
    val events: List<BoxEvent> = emptyList(),
    /** Captures pushed live while connected (id → time received), to highlight them. */
    val fresh: Map<Long, Long> = emptyMap(),
    val syncing: Boolean = false,
    /** True once the phone's clock (and GPS position, when known) was sent this connection. */
    val timeSent: Boolean = false,
    val positionSent: Boolean = false,
) {
    val connected: Boolean get() = conn == BoxConn.Connected
    val busy: Boolean get() = conn is BoxConn.Connecting
}

/** Where to connect. */
data class BoxTarget(val link: BoxLink, val address: String, val name: String, val port: Int = TcpTransport.DEFAULT_PORT)

/**
 * Owns the connection to the box (one at a time), the per-box cache and the remembered box.
 * App-wide singleton, so moving between screens keeps the connection.
 */
class BoxRepository(
    context: Context,
    private val scope: CoroutineScope,
    /** Last known GPS position to give the box (it has no GPS), or null. */
    private val position: suspend () -> GpsFix?,
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("box", Context.MODE_PRIVATE)
    private val root = File(app.filesDir, "box")
    val discovery by lazy { BoxDiscovery(app) }

    private val _state = MutableStateFlow(BoxState())
    val state: StateFlow<BoxState> = _state.asStateFlow()

    private var client: BoxClient? = null
    private var cache: BoxCache? = null
    private var sessionJob: Job? = null
    private val connectLock = Mutex()
    private val saveLock = Mutex()
    private val fetch = Semaphore(3)
    private val thumbs = LruCache<Long, Bitmap>(48)
    private val notified = HashSet<Long>()

    init {
        val r = RememberedBox.read(prefs)
        _state.update { it.copy(remembered = r) }
        if (r != null) scope.launch(Dispatchers.IO) {
            val c = cacheFor(r.boxId)
            val events = BoxCache.merge(emptyList(), c.load())
            notified += events.map { it.id }
            _state.update { it.copy(events = events) }
        }
    }

    private fun cacheFor(boxId: String): BoxCache =
        cache?.takeIf { it.dir.name == BoxCache.safeName(boxId) } ?: BoxCache(File(root, BoxCache.safeName(boxId))).also { cache = it }

    fun reconnect() {
        val r = _state.value.remembered ?: return
        connect(BoxTarget(r.link, r.address, r.name, r.port), r.code)
    }

    /** Opens the link, says hello with [code], syncs clock + position, then captures. */
    fun connect(target: BoxTarget, code: String) {
        if (_state.value.busy) return
        scope.launch {
            connectLock.withLock {
                closeClient()
                _state.update { it.copy(conn = BoxConn.Connecting(if (target.link == BoxLink.BLUETOOTH) "Connecting over Bluetooth…" else "Connecting over Wi-Fi…")) }
                val transport = try {
                    when (target.link) {
                        BoxLink.WIFI -> TcpTransport.open(target.address, target.port)
                        BoxLink.BLUETOOTH -> {
                            val adapter = discovery.adapter ?: error("This phone has no Bluetooth")
                            if (!discovery.enabled) error("Bluetooth is off. Turn it on and try again.")
                            BluetoothTransport.open(adapter, target.address)
                        }
                    }
                } catch (e: SecurityException) {
                    fail("Bluetooth permission is needed to connect"); return@withLock
                } catch (e: Exception) {
                    fail(friendly(e, target)); return@withLock
                }
                val c = BoxClient(transport)
                try {
                    _state.update { it.copy(conn = BoxConn.Connecting("Checking the code…")) }
                    val hello = c.hello(code)
                    client = c
                    val remembered = RememberedBox(
                        target.link, target.address, hello.box.name, hello.box.id, code, target.port,
                        _state.value.remembered?.takeIf { it.boxId == hello.box.id }?.lastSyncMs ?: 0,
                    )
                    val sameBox = _state.value.remembered?.boxId == hello.box.id
                    RememberedBox.write(prefs, remembered)
                    val ca = cacheFor(hello.box.id)
                    val cached = if (sameBox && _state.value.events.isNotEmpty()) _state.value.events
                    else withContext(Dispatchers.IO) { BoxCache.merge(emptyList(), ca.load()) }
                    if (!sameBox) { thumbs.evictAll(); notified.clear(); notified += cached.map { it.id } }
                    _state.update {
                        it.copy(
                            remembered = remembered, conn = BoxConn.Connected, link = c.transportLabel, info = hello.box,
                            status = hello.status, events = cached, fresh = if (sameBox) it.fresh else emptyMap(),
                            timeSent = false, positionSent = false,
                        )
                    }
                    sessionJob = scope.launch { session(c, ca) }
                } catch (e: BoxException) {
                    c.close()
                    if (e.wrongCode) fail("Wrong code. Check the 4 digits on the box's screen.", wrongCode = true)
                    else fail(e.message ?: "The box did not answer")
                } catch (e: Exception) {
                    c.close()
                    fail(e.message ?: "Could not connect")
                }
            }
        }
    }

    private fun friendly(e: Exception, t: BoxTarget): String = when {
        e is java.net.SocketTimeoutException || e is java.net.ConnectException ->
            "No answer from ${t.address}. Is the phone on the same Wi-Fi as the box?"
        e is java.net.UnknownHostException -> "Unknown address ${t.address}"
        t.link == BoxLink.BLUETOOTH && e is java.io.IOException ->
            "Could not reach ${t.name}. Stay within about 10 m and check that the box is on."
        else -> e.message ?: "Could not connect"
    }

    private fun fail(message: String, wrongCode: Boolean = false) =
        _state.update { it.copy(conn = BoxConn.Failed(message, wrongCode)) }

    private suspend fun session(c: BoxClient, ca: BoxCache) = coroutineScope {
        // Pushes first, so nothing created during the sync is missed.
        val pushJob = launch {
            c.pushes.collect { p ->
                when (p) {
                    is BoxPush.Status -> _state.update { it.copy(status = p.status) }
                    is BoxPush.Event -> onEvent(p.event, ca, live = true)
                }
            }
        }
        launch {
            try {
                // The box has no real-time clock and no GPS: give it ours.
                val fix = runCatching { position() }.getOrNull()
                val args = JSONObject().put("time", System.currentTimeMillis() / 1000.0)
                if (fix != null) args.put("latitude", fix.lat).put("longitude", fix.lon)
                val st = c.set(args)
                _state.update { it.copy(status = st, timeSent = true, positionSent = fix != null) }
                sync(c, ca)
            } catch (e: BoxException) {
                // Not fatal; a dropped link is reported below.
            }
        }
        val reason = c.closed.first { it != null }
        pushJob.cancel()
        if (client === c) {
            client = null
            _state.update { it.copy(conn = BoxConn.Lost(reason?.message ?: "Connection lost"), link = "", syncing = false) }
        }
        coroutineContext.cancelChildren()
    }

    /** Fetches captures newer than the newest cached one. */
    fun syncNow() {
        val c = client ?: return
        val ca = cache ?: return
        scope.launch { runCatching { sync(c, ca) } }
    }

    private suspend fun sync(c: BoxClient, ca: BoxCache) {
        _state.update { it.copy(syncing = true) }
        try {
            val after = _state.value.events.maxOfOrNull { it.id } ?: 0L
            c.allEventsAfter(after) { page ->
                notified += page.map { it.id } // old captures don't alert
                _state.update { it.copy(events = BoxCache.merge(it.events, page)) }
            }
            persist(ca)
            val r = _state.value.remembered?.copy(lastSyncMs = System.currentTimeMillis())
            if (r != null) { RememberedBox.write(prefs, r); _state.update { it.copy(remembered = r) } }
        } finally {
            _state.update { it.copy(syncing = false) }
        }
    }

    private suspend fun onEvent(e: BoxEvent, ca: BoxCache, live: Boolean) {
        val old = _state.value.events.firstOrNull { it.id == e.id }
        if (old != null && (old.clip != e.clip || old.clipS != e.clipS)) {
            withContext(Dispatchers.IO) { ca.invalidate(e.id) }
            thumbs.remove(e.id)
        }
        _state.update {
            it.copy(
                events = BoxCache.merge(it.events, listOf(e)),
                fresh = if (live && old == null) it.fresh + (e.id to System.currentTimeMillis()) else it.fresh,
            )
        }
        persist(ca)
        if (live && e.alertWorthy && notified.add(e.id)) notify(e)
    }

    private suspend fun persist(ca: BoxCache) = saveLock.withLock {
        val events = _state.value.events
        withContext(Dispatchers.IO) { runCatching { ca.save(events) } }
    }

    fun disconnect() {
        scope.launch { connectLock.withLock { closeClient() } }
    }

    private fun closeClient() {
        sessionJob?.cancel()
        sessionJob = null
        val c = client
        client = null
        c?.close()
        _state.update { it.copy(conn = BoxConn.Offline, link = "", syncing = false) }
    }

    /** Disconnects, removes the remembered box and its cached captures. */
    fun forget() {
        scope.launch {
            connectLock.withLock {
                closeClient()
                val ca = cache
                cache = null
                withContext(Dispatchers.IO) { ca?.clear() }
                RememberedBox.write(prefs, null)
                thumbs.evictAll()
                notified.clear()
                _state.value = BoxState()
            }
        }
    }

    fun clearFailure() = _state.update { if (it.conn is BoxConn.Failed) it.copy(conn = BoxConn.Offline) else it }

    fun setPaused(paused: Boolean) = send(JSONObject().put("paused", paused))

    fun updateSettings(threshold: Float? = null, unknownSounds: Boolean? = null, watchList: List<String>? = null) = send(
        JSONObject().apply {
            threshold?.let { put("threshold", (it * 100).roundToInt() / 100.0) }
            unknownSounds?.let { put("unknown_sounds", it) }
            watchList?.let { put("watch_list", JSONArray(it)) }
        }
    )

    private fun send(args: JSONObject) {
        val c = client ?: return
        scope.launch {
            runCatching { c.set(args) }.onSuccess { st -> _state.update { it.copy(status = st) } }
        }
    }

    /** The capture's spectrogram: memory → disk cache → the box (if connected). */
    suspend fun thumbnail(id: Long): Bitmap? {
        thumbs.get(id)?.let { return it }
        val ca = cache ?: return null
        val f = ca.thumbFile(id)
        if (!f.exists()) {
            val c = client ?: return null
            val ev = _state.value.events.firstOrNull { it.id == id }
            if (ev != null && !ev.clip) return null
            val bytes = try { fetch.withPermit { c.thumb(id) } } catch (e: Exception) { return null }
            withContext(Dispatchers.IO) {
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".part")
                tmp.writeBytes(bytes)
                tmp.renameTo(f)
            }
        }
        return withContext(Dispatchers.IO) { BitmapFactory.decodeFile(f.path) }?.also { thumbs.put(id, it) }
    }

    fun cachedClip(id: Long): File? = cache?.clipFile(id)?.takeIf { it.exists() && it.length() > 0 }

    /** Downloads the clip if needed; [onProgress] gets 0..1. */
    suspend fun clip(id: Long, onProgress: (Float) -> Unit): File {
        cachedClip(id)?.let { return it }
        val ca = cache ?: throw BoxException(BoxException.DISCONNECTED, "No box")
        val c = client ?: throw BoxException(BoxException.DISCONNECTED, "Connect to the box to play this clip")
        val f = ca.clipFile(id)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".part")
        try {
            withContext(Dispatchers.IO) {
                tmp.outputStream().buffered().use { out ->
                    c.clip(id, out) { done, total -> onProgress(if (total > 0) done.toFloat() / total else 0f) }
                }
            }
            if (!tmp.renameTo(f)) throw BoxException(BoxException.PROTOCOL, "Could not store the clip")
        } finally {
            tmp.delete()
        }
        return f
    }

    /** Day report from the box when connected, else computed from cached captures. */
    suspend fun summary(day: LocalDate): Pair<DaySummary, Boolean> {
        val c = client
        if (c != null) {
            runCatching { c.summary(day.toString()) }.getOrNull()?.let { s ->
                val local = DaySummary.fromEvents(_state.value.events, day)
                return s.copy(threats = local.threats) to true
            }
        }
        return DaySummary.fromEvents(_state.value.events, day) to false
    }

    private fun notify(e: BoxEvent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val box = _state.value.info?.name ?: "BirdBox"
        val title = when {
            e.kind == CaptureKind.THREAT -> app.getString(R.string.box_alert_threat_title, e.displayName)
            e.threatened -> app.getString(R.string.box_alert_threatened_title, e.iucn.label, e.displayName)
            else -> app.getString(R.string.box_alert_watch_title, e.displayName)
        }
        val text = app.getString(R.string.box_alert_text, box, (e.confidence * 100).roundToInt())
        val open = Intent(app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_BOX_CAPTURE, e.id)
        }
        val pi = PendingIntent.getActivity(app, (NOTIFY_BASE + e.id).toInt(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(app, BirdCallApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_listen)
            .setContentTitle(title)
            .setContentText(text)
            .setColor(if (e.kind == CaptureKind.THREAT) 0xFFB3261E.toInt() else e.iucn.color.toInt())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify((NOTIFY_BASE + e.id).toInt(), n) }
    }

    /** Shows a prepared state without a real box (screen renders). */
    internal fun showForTest(s: BoxState) {
        s.remembered?.let { cacheFor(it.boxId) }
        _state.value = s
    }

    /** Folder that caches captures of [boxId] (for screen renders). */
    internal fun cacheDirFor(boxId: String): BoxCache = cacheFor(boxId)

    companion object {
        private const val NOTIFY_BASE = 500_000L
    }
}
