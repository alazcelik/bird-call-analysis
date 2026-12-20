package io.github.alazcelik.birdcall.box

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/** A byte pipe to a box: newline-delimited JSON goes over it (see box/PROTOCOL.md). */
interface BoxTransport {
    val input: InputStream
    val output: OutputStream
    /** "Bluetooth" or "Wi-Fi", for the UI. */
    val label: String
    fun close()
}

class TcpTransport private constructor(private val socket: Socket) : BoxTransport {
    override val input: InputStream = socket.getInputStream()
    override val output: OutputStream = socket.getOutputStream()
    override val label = "Wi-Fi"
    override fun close() { runCatching { socket.close() } }

    companion object {
        const val DEFAULT_PORT = 8765

        suspend fun open(host: String, port: Int = DEFAULT_PORT, timeoutMs: Int = 6_000): TcpTransport = withContext(Dispatchers.IO) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), timeoutMs)
                TcpTransport(s)
            } catch (e: IOException) {
                runCatching { s.close() }
                throw e
            }
        }
    }
}

class BluetoothTransport private constructor(private val socket: BluetoothSocket) : BoxTransport {
    override val input: InputStream = socket.inputStream
    override val output: OutputStream = socket.outputStream
    override val label = "Bluetooth"
    override fun close() { runCatching { socket.close() } }

    companion object {
        /** SDP service UUID the box registers for its RFCOMM server. */
        val SERVICE_UUID: UUID = UUID.fromString("8f3c2a71-5b9e-4d1a-9c47-2e6b8d0f1a35")

        /** Needs BLUETOOTH_CONNECT (API 31+) or BLUETOOTH (older); the caller checks. */
        @SuppressLint("MissingPermission")
        suspend fun open(adapter: BluetoothAdapter, address: String): BluetoothTransport = withContext(Dispatchers.IO) {
            // Discovery slows RFCOMM connections down a lot and can make them fail.
            runCatching { adapter.cancelDiscovery() }
            val device = adapter.getRemoteDevice(address)
            val s = device.createInsecureRfcommSocketToServiceRecord(SERVICE_UUID)
            try {
                s.connect()
                BluetoothTransport(s)
            } catch (e: IOException) {
                runCatching { s.close() }
                throw e
            }
        }
    }
}
