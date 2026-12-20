package io.github.alazcelik.birdcall.box

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class FoundDevice(val name: String, val address: String, val rssi: Int? = null, val bonded: Boolean = false) {
    val isBox: Boolean get() = name.startsWith("BirdBox", ignoreCase = true)

    /** 0–4 signal bars from RSSI (null when unknown, e.g. a paired device not seen in this scan). */
    val bars: Int? get() = rssi?.let {
        when {
            it >= -60 -> 4
            it >= -70 -> 3
            it >= -80 -> 2
            it >= -90 -> 1
            else -> 0
        }
    }
}

/** Boxes first, then by signal strength, then by name. */
fun List<FoundDevice>.sortedForBoxes(): List<FoundDevice> =
    sortedWith(compareByDescending<FoundDevice> { it.isBox }.thenByDescending { it.rssi ?: -200 }.thenBy { it.name.lowercase() })

/** Bonded devices plus classic Bluetooth discovery. */
class BoxDiscovery(context: Context) {
    private val app = context.applicationContext
    val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter

    private val _devices = MutableStateFlow<List<FoundDevice>>(emptyList())
    val devices: StateFlow<List<FoundDevice>> = _devices.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()
    private var registered = false

    val supported: Boolean get() = adapter != null
    @get:SuppressLint("MissingPermission")
    val enabled: Boolean get() = runCatching { adapter?.isEnabled == true }.getOrDefault(false)

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val d: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)) ?: return
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt().takeIf { it != Short.MIN_VALUE.toInt() }
                    val name = runCatching { d.name }.getOrNull() ?: intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: return
                    add(FoundDevice(name, d.address, rssi, runCatching { d.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)))
                }
                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> _scanning.value = true
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> _scanning.value = false
            }
        }
    }

    internal fun add(d: FoundDevice) = _devices.update { list ->
        val old = list.firstOrNull { it.address == d.address }
        val merged = if (old == null) d else d.copy(rssi = d.rssi ?: old.rssi, bonded = d.bonded || old.bonded, name = d.name.ifBlank { old.name })
        (list.filter { it.address != d.address } + merged).sortedForBoxes()
    }

    /** Lists paired devices and starts a ~12 s discovery. Needs [hasPermissions]. */
    @SuppressLint("MissingPermission")
    fun start() {
        val a = adapter ?: return
        if (!hasPermissions(app)) return
        runCatching { a.bondedDevices }.getOrNull()?.forEach { d ->
            val name = runCatching { d.name }.getOrNull() ?: return@forEach
            add(FoundDevice(name, d.address, null, bonded = true))
        }
        if (!registered) {
            val f = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
            ContextCompat.registerReceiver(app, receiver, f, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
        runCatching {
            if (a.isDiscovering) a.cancelDiscovery()
            _scanning.value = a.startDiscovery()
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        runCatching { if (hasPermissions(app)) adapter?.cancelDiscovery() }
        if (registered) { runCatching { app.unregisterReceiver(receiver) }; registered = false }
        _scanning.value = false
    }

    companion object {
        /** Runtime permissions needed to find and connect to a box. */
        fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            // Classic discovery needs location before Android 12.
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }

        fun hasPermissions(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 31) {
            permissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        } else {
            permissions().any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        }
    }
}
