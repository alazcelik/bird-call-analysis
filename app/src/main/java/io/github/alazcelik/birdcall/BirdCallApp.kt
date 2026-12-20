package io.github.alazcelik.birdcall

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import io.github.alazcelik.birdcall.box.BoxRepository
import io.github.alazcelik.birdcall.data.FieldLog
import io.github.alazcelik.birdcall.data.SettingsStore
import io.github.alazcelik.birdcall.data.SpeciesCatalog
import io.github.alazcelik.birdcall.engine.LiveSession
import io.github.alazcelik.birdcall.location.Compass
import io.github.alazcelik.birdcall.location.Geo
import io.github.alazcelik.birdcall.location.GpsFix
import io.github.alazcelik.birdcall.location.LocationTracker
import io.github.alazcelik.birdcall.ml.SpeciesModels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.Locale

class BirdCallApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        createChannels()
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LISTENING, getString(R.string.channel_listening), NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                description = getString(R.string.channel_alerts_desc)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 150, 80, 150, 80, 300)
            }
        )
    }

    companion object {
        const val CHANNEL_LISTENING = "listening"
        const val CHANNEL_ALERTS = "alerts"
    }
}

val Context.container: AppContainer get() = (applicationContext as BirdCallApp).container

sealed interface ModelState {
    data class Loading(val message: String) : ModelState
    data class Ready(val models: SpeciesModels) : ModelState
    data class Failed(val message: String) : ModelState
}

/** Simple manual dependency container shared by the service and the UI. */
class AppContainer(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(app)
    val log = FieldLog(app)
    val location = LocationTracker(app)
    val compass = Compass(app, location)
    val live = LiveSession()

    /** Connection to a BirdBox and its cached captures (separate from the field log). */
    val box = BoxRepository(app, scope) { lastPosition() }

    private val _catalog = MutableStateFlow<SpeciesCatalog?>(null)
    val catalog: StateFlow<SpeciesCatalog?> = _catalog.asStateFlow()

    private val _models = MutableStateFlow<ModelState>(ModelState.Loading("Preparing species models…"))
    val models: StateFlow<ModelState> = _models.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            settings.settings.map { it.nameStyle }.distinctUntilChanged().collect { style ->
                _catalog.value = SpeciesCatalog.load(
                    app.assets.open("model/labels.csv"),
                    app.assets.open("iucn_status.csv"),
                    Locale.getDefault(),
                    style,
                )
            }
        }
        scope.launch(Dispatchers.IO) {
            _models.value = try {
                val dir = File(app.filesDir, "models").apply { mkdirs() }
                val audio = copyAsset("model/audio.onnx", File(dir, "audio.onnx"))
                val geo = copyAsset("model/geo.onnx", File(dir, "geo.onnx"))
                val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
                ModelState.Ready(SpeciesModels(audio, geo, threads))
            } catch (t: Throwable) {
                ModelState.Failed(t.message ?: t.javaClass.simpleName)
            }
        }
    }

    /** A recent position for the box (it has no GPS): the current fix, or a brief GPS wake-up. */
    private suspend fun lastPosition(): GpsFix? {
        location.current(30 * 60_000)?.let { return it }
        if (!location.acquire()) return null
        return try {
            withTimeoutOrNull(4_000) { location.fix.first { it != null } } ?: location.fix.value
        } finally {
            location.release()
        }
    }

    /** Copies a model out of the APK once per app version (ONNX Runtime needs a real file). */
    private fun copyAsset(name: String, target: File): File {
        val stamp = File(target.path + ".version")
        val version = BuildConfig.VERSION_CODE.toString()
        if (!target.exists() || !stamp.exists() || stamp.readText() != version) {
            val tmp = File(target.path + ".tmp")
            app.assets.open(name).use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            target.delete()
            check(tmp.renameTo(target)) { "could not store $name" }
            stamp.writeText(version)
        }
        return target
    }

    // ---- species expected at the current place and week (geo-model), cached ----
    private data class GeoKey(val lat: Double, val lon: Double, val week: Int)
    private var geoKey: GeoKey? = null
    private var geoValue: FloatArray? = null

    @Synchronized
    fun expectedAt(fix: GpsFix?): FloatArray? {
        fix ?: return null
        val models = (models.value as? ModelState.Ready)?.models ?: return null
        val week = SpeciesModels.week()
        val key = geoKey
        if (key != null && key.week == week && Geo.distanceM(fix.latLon, io.github.alazcelik.birdcall.location.LatLon(key.lat, key.lon)) < 5_000) {
            return geoValue
        }
        geoValue = models.expected(fix.lat, fix.lon, week)
        geoKey = GeoKey(fix.lat, fix.lon, week)
        return geoValue
    }
}
