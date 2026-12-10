package io.github.alazcelik.birdcall.engine

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import io.github.alazcelik.birdcall.BirdCallApp
import io.github.alazcelik.birdcall.MainActivity
import io.github.alazcelik.birdcall.ModelState
import io.github.alazcelik.birdcall.R
import io.github.alazcelik.birdcall.audio.AudioCapture
import io.github.alazcelik.birdcall.audio.AudioRing
import io.github.alazcelik.birdcall.audio.SpectrogramBuilder
import io.github.alazcelik.birdcall.audio.Wav
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.LogEntry
import io.github.alazcelik.birdcall.ml.SpeciesModels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/**
 * Foreground service that listens continuously (also with the screen off), classifies every
 * 3-second window with the on-device model and writes everything it hears to the field log.
 */
class ListeningService : LifecycleService() {
    private val c by lazy { applicationContext.container }
    private var capture: AudioCapture? = null
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var locationHeld = false
    private val ring = AudioRing(SpeciesModels.SAMPLE_RATE * 8)
    private val merger = EncounterMerger()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopListening()
            return START_NOT_STICKY
        }
        if (job == null) startListening()
        return START_NOT_STICKY
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun startListening() {
        val withMic = has(Manifest.permission.RECORD_AUDIO)
        val withLocation = has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)
        var types = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (withMic) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (withLocation) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        // startForeground must always be called after startForegroundService, even if we stop at once.
        try {
            ServiceCompat.startForeground(this, NOTIFY_ONGOING, ongoing(getString(R.string.notif_starting)), types)
        } catch (t: Exception) { // SecurityException / ForegroundServiceStartNotAllowedException
            c.live.update { it.copy(running = false, error = getString(R.string.error_mic, t.message ?: "")) }
            stopSelf()
            return
        }
        if (!withMic) { stopListening(); return }

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BirdCall:listening")
            .apply { acquire(12 * 60 * 60 * 1000L) }
        if (withLocation) locationHeld = c.location.acquire()
        merger.reset()

        val spec = SpectrogramBuilder()
        val cap = AudioCapture(
            this,
            onAudio = { samples ->
                ring.write(samples)
                spec.push(samples).forEach { c.live.emitColumn(it) }
            },
            onError = { msg ->
                c.live.update { it.copy(error = getString(R.string.error_mic, msg)) }
                lifecycleScope.launch { stopListening() }
            },
        )
        try {
            cap.start()
        } catch (t: Throwable) {
            c.live.update { it.copy(running = false, error = getString(R.string.error_mic, t.message ?: "")) }
            stopListening()
            return
        }
        capture = cap
        c.live.update {
            LiveState(
                running = true, startedMs = System.currentTimeMillis(), micRate = cap.deviceRate, micSource = cap.sourceName,
            )
        }
        job = lifecycleScope.launch(Dispatchers.Default) { analyseLoop() }
    }

    private suspend fun analyseLoop() {
        val state = c.models.first { it !is ModelState.Loading }
        if (state !is ModelState.Ready) {
            c.live.update { it.copy(error = "Species model unavailable: ${(state as ModelState.Failed).message}") }
            kotlinx.coroutines.withContext(Dispatchers.Main) { stopListening() }
            return
        }
        val models = state.models
        val catalog = c.catalog.filterNotNull().first()
        val engine = DetectionEngine(catalog)
        var lastTotal = 0L
        var lastNotified = -1
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            if (ring.total - lastTotal < HOP || ring.total < SpeciesModels.WINDOW / 2) {
                delay(100)
                continue
            }
            lastTotal = ring.total
            val window = ring.latest(SpeciesModels.WINDOW)
            if (SpeciesModels.isSilent(window)) continue
            val t0 = System.currentTimeMillis()
            val scores = models.classify(window)
            val now = System.currentTimeMillis()
            val settings = c.settings.current
            val fix = c.location.current(60_000)
            val eval = engine.evaluate(scores, c.expectedAt(fix), settings)
            var newRecords = 0
            for (hit in eval.hits) {
                val allowClip = settings.saveClips && !(settings.skipHumanClips && eval.humanVoice)
                when (val a = merger.onHit(hit, now)) {
                    is EncounterMerger.Action.Create -> {
                        val clip = if (allowClip) writeClip(window, hit) else null
                        val entry = LogEntry(
                            speciesIx = hit.species.ix, scientific = hit.species.scientific,
                            commonName = hit.species.displayName, group = hit.species.group, iucn = hit.species.iucn,
                            firstMs = now, lastMs = now, calls = 1, confidence = hit.confidence,
                            possible = hit.possible, geoProb = hit.geoProb, unusual = hit.unusual,
                            lat = fix?.lat, lon = fix?.lon, accuracyM = fix?.accuracyM, clipPath = clip?.path,
                        )
                        val id = c.log.insert(entry)
                        merger.created(hit.species.ix, id)
                        newRecords++
                        if (hit.species.iucn.isThreatened && settings.alertThreatened) alertThreatened(entry.copy(id = id))
                        if (hit.species.isThreatSound && settings.alertThreatSounds) alertThreatSound(entry.copy(id = id))
                        c.live.onHeard(LiveSpecies(hit.species, hit.confidence, now, 1, id, hit.possible, hit.unusual))
                    }
                    is EncounterMerger.Action.Extend -> {
                        val e = c.log.getEntry(a.entryId)
                        if (e == null) { merger.forget(hit.species.ix); continue } // deleted while still calling
                        var clip = e.clipPath
                        if (a.better && allowClip) {
                            writeClip(window, hit)?.let { f -> clip?.let { File(it).delete() }; clip = f.path }
                        }
                        val betterFix = fix != null && (e.accuracyM == null || fix.accuracyM < e.accuracyM)
                        val updated = e.copy(
                            lastMs = now, calls = e.calls + 1, confidence = maxOf(e.confidence, hit.confidence),
                            possible = e.possible && hit.possible, clipPath = clip,
                            lat = if (betterFix) fix!!.lat else e.lat, lon = if (betterFix) fix!!.lon else e.lon,
                            accuracyM = if (betterFix) fix!!.accuracyM else e.accuracyM,
                        )
                        c.log.update(updated)
                        c.live.onHeard(
                            LiveSpecies(hit.species, updated.confidence, now, updated.calls, e.id, updated.possible, hit.unusual)
                        )
                    }
                }
            }
            c.live.update {
                it.copy(windowsAnalysed = it.windowsAnalysed + 1, lastInferenceMs = now - t0, records = it.records + newRecords)
            }
            val st = c.live.state.value
            if (st.heard.size != lastNotified) {
                lastNotified = st.heard.size
                NotificationManagerCompat.from(this).runCatching {
                    notify(NOTIFY_ONGOING, ongoing(resources.getQuantityString(R.plurals.notif_listening, st.heard.size, st.heard.size, st.threatenedCount)))
                }
            }
        }
    }

    private fun writeClip(window: FloatArray, hit: Hit): File? = runCatching {
        c.log.newClipFile(hit.species.scientific.replace(' ', '_')).also { Wav.write(it, window, SpeciesModels.SAMPLE_RATE) }
    }.getOrNull()

    private fun openLogIntent(entryId: Long?): PendingIntent {
        val i = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            entryId?.let { putExtra(MainActivity.EXTRA_ENTRY, it) }
        }
        return PendingIntent.getActivity(this, entryId?.toInt() ?: 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun ongoing(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ListeningService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, BirdCallApp.CHANNEL_LISTENING)
            .setSmallIcon(R.drawable.ic_stat_listen)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openLogIntent(null))
            .addAction(0, getString(R.string.action_stop), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun alertThreatened(e: LogEntry) {
        val qualifiers = buildList {
            if (e.possible) add(getString(R.string.alert_possible))
            if (e.unusual) add(getString(R.string.alert_unusual))
        }
        val text = getString(R.string.alert_threatened_text, e.scientific, (e.confidence * 100).roundToInt()) +
            if (qualifiers.isEmpty()) "" else " · " + qualifiers.joinToString(" · ")
        val title = if (e.possible) getString(R.string.alert_threatened_title_possible, e.iucn.label, e.commonName)
        else getString(R.string.alert_threatened_title, e.iucn.label, e.commonName)
        alert(e, title, text)
    }

    private fun alertThreatSound(e: LogEntry) = alert(
        e, getString(R.string.alert_sound_title, e.commonName),
        getString(R.string.alert_sound_text, (e.confidence * 100).roundToInt()),
    )

    private fun alert(e: LogEntry, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) return
        val n = NotificationCompat.Builder(this, BirdCallApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_listen)
            .setContentTitle(title)
            .setContentText(text)
            .setColor(e.iucn.color.toInt())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setContentIntent(openLogIntent(e.id))
            .build()
        runCatching { NotificationManagerCompat.from(this).notify((NOTIFY_ALERT_BASE + e.id).toInt(), n) }
    }

    private fun stopListening() {
        job?.cancel()
        job = null
        capture?.stop()
        capture = null
        if (locationHeld) c.location.release()
        locationHeld = false
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        c.live.update { it.copy(running = false) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (job != null) stopListening()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "stop"
        private const val HOP = SpeciesModels.SAMPLE_RATE // analyse a new 3 s window every second
        private const val NOTIFY_ONGOING = 1
        private const val NOTIFY_ALERT_BASE = 1000L

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, ListeningService::class.java))
        fun stop(context: Context) = context.startService(Intent(context, ListeningService::class.java).setAction(ACTION_STOP))
    }
}
