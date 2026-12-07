package io.github.alazcelik.birdcall.location

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

data class GpsFix(val lat: Double, val lon: Double, val accuracyM: Float, val altitude: Double, val timeMs: Long) {
    val latLon get() = LatLon(lat, lon)
    fun ageMs(now: Long = System.currentTimeMillis()) = now - timeMs
}

/**
 * Satellite GPS through the platform LocationManager: works with no internet and without
 * Google Play services. Reference-counted so the service and screens can share it.
 */
class LocationTracker(context: Context) {
    private val lm = context.getSystemService(LocationManager::class.java)
    private val _fix = MutableStateFlow<GpsFix?>(null)
    val fix: StateFlow<GpsFix?> = _fix.asStateFlow()
    private var users = 0

    // An object (not a lambda): on Android 8–10 the other callbacks are abstract and would crash.
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = accept(location)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private fun accept(loc: Location) {
        // Real age of the fix (a cached "last known" location can be hours old).
        val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000
        val timeMs = System.currentTimeMillis() - ageMs.coerceAtLeast(0)
        val cur = _fix.value
        if (cur != null && timeMs < cur.timeMs) return
        // Prefer a fresh GPS fix over a coarse network one that arrives a moment later.
        if (cur != null && loc.accuracy > cur.accuracyM * 3 && timeMs - cur.timeMs < 20_000) return
        _fix.value = GpsFix(loc.latitude, loc.longitude, loc.accuracy, loc.altitude, timeMs)
    }

    /** Most recent fix if younger than [maxAgeMs]. */
    fun current(maxAgeMs: Long = 30_000): GpsFix? = _fix.value?.takeIf { it.ageMs() <= maxAgeMs }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun acquire(): Boolean {
        users++
        if (users > 1) return true
        return try {
            val providers = lm.allProviders
            if (LocationManager.GPS_PROVIDER in providers) {
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { accept(it) }
                // Registered even while disabled: updates start as soon as the user turns location on.
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, listener, Looper.getMainLooper())
            }
            if (LocationManager.NETWORK_PROVIDER in providers) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 10_000L, 0f, listener, Looper.getMainLooper())
            }
            true
        } catch (e: SecurityException) {
            users--
            false
        }
    }

    @Synchronized
    fun release() {
        if (users == 0) return
        users--
        if (users == 0) lm.removeUpdates(listener)
    }
}

data class Heading(
    /** Degrees clockwise from true north. */
    val trueDeg: Double,
    /** True when the phone is held upright: heading is then the direction the back camera faces. */
    val upright: Boolean,
    val needsCalibration: Boolean,
    /** False without a recent GPS fix: the heading is then magnetic, not true north. */
    val declinationApplied: Boolean = true,
)

/**
 * Compass from the rotation-vector sensor, corrected to true north with the
 * World Magnetic Model (offline, built into Android).
 */
class Compass(context: Context, private val location: LocationTracker) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    private val _heading = MutableStateFlow<Heading?>(null)
    val heading: StateFlow<Heading?> = _heading.asStateFlow()
    val available: Boolean get() = sensor != null
    private var calibrationNeeded = false
    private var smoothSin = 0.0
    private var smoothCos = 1.0
    private var users = 0

    private val r = FloatArray(9)
    private val remapped = FloatArray(9)
    private val orientation = FloatArray(3)

    @Synchronized
    fun acquire() {
        users++
        if (users == 1 && sensor != null) sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    @Synchronized
    fun release() {
        if (users == 0) return
        users--
        if (users == 0) sm.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(r, event.values)
        // r[8] is the "up" component of the screen normal: ~1 lying flat, ~0 held upright.
        val upright = abs(r[8]) < 0.6f
        val m = if (upright) {
            SensorManager.remapCoordinateSystem(r, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped); remapped
        } else r
        SensorManager.getOrientation(m, orientation)
        var magnetic = Math.toDegrees(orientation[0].toDouble())
        if (magnetic < 0) magnetic += 360
        val fix = location.current(10 * 60_000)
        val declination = fix?.let {
            GeomagneticField(it.lat.toFloat(), it.lon.toFloat(), it.altitude.toFloat(), System.currentTimeMillis()).declination.toDouble()
        } ?: 0.0
        val trueDeg = (magnetic + declination + 360) % 360
        // Circular low-pass filter so the needle doesn't jitter.
        val a = 0.15
        val rad = Math.toRadians(trueDeg)
        smoothSin = smoothSin * (1 - a) + sin(rad) * a
        smoothCos = smoothCos * (1 - a) + cos(rad) * a
        val smooth = (Math.toDegrees(atan2(smoothSin, smoothCos)) + 360) % 360
        _heading.value = Heading(smooth, upright, calibrationNeeded, declinationApplied = fix != null)
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        calibrationNeeded = accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
    }
}
