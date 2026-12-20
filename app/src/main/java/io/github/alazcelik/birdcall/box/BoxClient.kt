package io.github.alazcelik.birdcall.box

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A failed request. [code] is the box's error code, or [DISCONNECTED] / [TIMEOUT] / [PROTOCOL]. */
class BoxException(val code: String, message: String) : IOException(message) {
    val wrongCode: Boolean get() = code == BAD_CODE

    companion object {
        const val BAD_CODE = "bad_code"
        const val NOT_FOUND = "not_found"
        const val DISCONNECTED = "disconnected"
        const val TIMEOUT = "timeout"
        const val PROTOCOL = "protocol"
    }
}

data class Hello(val box: BoxInfo, val status: BoxStatus)
data class EventsPage(val events: List<BoxEvent>, val more: Boolean)

/**
 * Client side of the BirdBox protocol over any [BoxTransport]. Requests can run concurrently:
 * each gets a fresh id and its reply is matched by id, while pushes (events and status, which
 * carry no id) go to [pushes].
 */
class BoxClient(
    private val transport: BoxTransport,
    private val timeoutMs: Long = 12_000,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ids = AtomicLong(0)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JSONObject>>()
    private val writeLock = Mutex()
    private val out = transport.output.buffered()

    private val _pushes = MutableSharedFlow<BoxPush>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val pushes: SharedFlow<BoxPush> = _pushes.asSharedFlow()

    private val _closed = MutableStateFlow<Throwable?>(null)
    /** Non-null once the connection is gone (the reason). */
    val closed: StateFlow<Throwable?> = _closed.asStateFlow()
    val isOpen: Boolean get() = _closed.value == null
    val transportLabel: String get() = transport.label

    init {
        scope.launch { readLoop() }
    }

    private fun readLoop() {
        val reason: Throwable = try {
            val reader = transport.input.bufferedReader(Charsets.UTF_8)
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val msg = try { JSONObject(line) } catch (e: Exception) { continue }
                dispatch(msg)
            }
            BoxException(BoxException.DISCONNECTED, "The box closed the connection")
        } catch (e: IOException) {
            BoxException(BoxException.DISCONNECTED, e.message ?: "Connection lost")
        }
        shutdown(reason)
    }

    private fun dispatch(msg: JSONObject) {
        if (msg.has("id") && !msg.isNull("id")) {
            pending.remove(msg.optLong("id"))?.complete(msg)
            return
        }
        when (msg.str("push")) {
            "event" -> msg.obj("event")?.let { _pushes.tryEmit(BoxPush.Event(BoxEvent.parse(it))) }
            "status" -> msg.obj("status")?.let { _pushes.tryEmit(BoxPush.Status(BoxStatus.parse(it))) }
        }
    }

    private fun shutdown(reason: Throwable) {
        if (_closed.value == null) _closed.value = reason
        val err = reason as? BoxException ?: BoxException(BoxException.DISCONNECTED, reason.message ?: "Disconnected")
        pending.values.forEach { it.completeExceptionally(err) }
        pending.clear()
        transport.close()
    }

    fun close() {
        shutdown(BoxException(BoxException.DISCONNECTED, "Disconnected"))
        scope.cancel()
    }

    /** Sends one request and waits for its reply; throws [BoxException] on an error reply. */
    suspend fun request(cmd: String, args: JSONObject = JSONObject(), timeout: Long = timeoutMs): JSONObject {
        _closed.value?.let { throw it as? BoxException ?: BoxException(BoxException.DISCONNECTED, "Not connected") }
        val id = ids.incrementAndGet()
        val reply = CompletableDeferred<JSONObject>()
        pending[id] = reply
        // "id" is always the request id; commands name a capture with "capture".
        val msg = JSONObject(args.toString()).put("id", id).put("cmd", cmd)
        try {
            withContext(Dispatchers.IO) {
                writeLock.withLock {
                    out.write((msg.toString() + "\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        } catch (e: IOException) {
            pending.remove(id)
            shutdown(BoxException(BoxException.DISCONNECTED, e.message ?: "Connection lost"))
            throw BoxException(BoxException.DISCONNECTED, e.message ?: "Connection lost")
        }
        val r = try {
            withTimeout(timeout) { reply.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw BoxException(BoxException.TIMEOUT, "The box did not answer ($cmd)")
        }
        if (!r.optBoolean("ok", false)) {
            throw BoxException(r.str("error").ifBlank { "internal" }, r.str("message").ifBlank { r.str("error") })
        }
        return r
    }

    suspend fun hello(code: String, client: String = "Bird Call Locator (Android)"): Hello {
        val r = request("hello", JSONObject().put("code", code).put("client", client).put("version", 1))
        return Hello(BoxInfo.parse(r.obj("box")), r.obj("status")?.let { BoxStatus.parse(it) } ?: BoxStatus())
    }

    suspend fun status(): BoxStatus = BoxStatus.parse(request("status").obj("status") ?: JSONObject())

    suspend fun events(afterId: Long, limit: Int = 200): EventsPage {
        val r = request("events", JSONObject().put("after_id", afterId).put("limit", limit))
        val arr = r.optJSONArray("events") ?: JSONArray()
        val events = (0 until arr.length()).map { BoxEvent.parse(arr.getJSONObject(it)) }
        return EventsPage(events, r.optBoolean("more", false))
    }

    /** Every event after [afterId], following pages until the box says there are no more. */
    suspend fun allEventsAfter(afterId: Long, pageSize: Int = 200, onPage: (List<BoxEvent>) -> Unit = {}): List<BoxEvent> {
        val all = ArrayList<BoxEvent>()
        var after = afterId
        while (true) {
            val page = events(after, pageSize)
            all += page.events
            if (page.events.isNotEmpty()) onPage(page.events)
            val last = page.events.maxOfOrNull { it.id } ?: break
            if (!page.more || last <= after) break
            after = last
        }
        return all
    }

    /** Image bytes (JPEG; PNG from early boxes) of the capture's 400×160 spectrogram. */
    suspend fun thumb(id: Long): ByteArray {
        val r = request("thumb", JSONObject().put("capture", id))
        val b64 = r.str("image").ifBlank { r.str("png") }
        if (b64.isBlank()) throw BoxException(BoxException.PROTOCOL, "Empty thumbnail")
        return Base64.getMimeDecoder().decode(b64)
    }

    /**
     * Downloads a capture's clip (WebM/Opus) into [out] in chunks.
     * @return the total size in bytes.
     */
    suspend fun clip(id: Long, out: OutputStream, chunk: Int = 49_152, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }): Long {
        var offset = 0L
        while (true) {
            val r = request("clip", JSONObject().put("capture", id).put("offset", offset).put("size", chunk))
            val total = r.lng("total")
            val data = Base64.getMimeDecoder().decode(r.str("data"))
            withContext(Dispatchers.IO) { out.write(data) }
            offset += data.size
            onProgress(offset.coerceAtMost(total), total)
            if (offset >= total) return total
            if (data.isEmpty()) throw BoxException(BoxException.PROTOCOL, "Clip download stalled at $offset of $total bytes")
        }
    }

    suspend fun set(args: JSONObject): BoxStatus = BoxStatus.parse(request("set", args).obj("status") ?: JSONObject())

    suspend fun summary(day: String? = null): DaySummary =
        DaySummary.parse(request("summary", JSONObject().apply { if (day != null) put("day", day) }))
}
