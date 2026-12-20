package io.github.alazcelik.birdcall.box

import org.json.JSONObject
import java.io.BufferedReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A tiny in-process box speaking the line protocol on a local TCP port. [handler] gets each request
 * and a `send` function; it may send pushes, reply out of order, or not reply at all.
 */
class FakeBox(private val handler: FakeBox.(req: JSONObject, send: (JSONObject) -> Unit) -> Unit) : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val requests = CopyOnWriteArrayList<JSONObject>()
    @Volatile private var socket: Socket? = null

    private val thread = Thread {
        try {
            val s = server.accept()
            socket = s
            val out = s.getOutputStream()
            val send: (JSONObject) -> Unit = { msg ->
                synchronized(out) { out.write((msg.toString() + "\n").toByteArray()); out.flush() }
            }
            val reader: BufferedReader = s.getInputStream().bufferedReader()
            while (true) {
                val line = reader.readLine() ?: break
                val req = JSONObject(line)
                requests += req
                handler(req, send)
            }
        } catch (_: Exception) {
        }
    }.apply { isDaemon = true; start() }

    /** Drops the connection, like a box walking out of Bluetooth range. */
    fun hangUp() { runCatching { socket?.close() } }

    override fun close() {
        hangUp()
        runCatching { server.close() }
    }

    companion object {
        fun ok(req: JSONObject) = JSONObject().put("id", req.getLong("id")).put("ok", true)
        fun err(req: JSONObject, code: String) = JSONObject().put("id", req.getLong("id")).put("ok", false).put("error", code).put("message", code)
    }
}
