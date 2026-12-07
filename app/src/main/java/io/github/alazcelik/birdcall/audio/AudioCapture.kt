package io.github.alazcelik.birdcall.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/**
 * Captures raw microphone audio on a dedicated thread and delivers it resampled to [targetRate].
 * Prefers the UNPROCESSED source (no noise suppression / AGC, which damage bird calls).
 */
class AudioCapture(
    private val context: Context,
    private val targetRate: Int = 32_000,
    private val onAudio: (FloatArray) -> Unit,
    /** Called on the audio thread if the microphone stops working (e.g. taken by a phone call). */
    private val onError: (String) -> Unit = {},
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    var deviceRate: Int = 0
        private set
    var sourceName: String = ""
        private set

    @SuppressLint("MissingPermission") // checked by the caller before starting the service
    fun start() {
        if (running) return
        val record = open() ?: error("Microphone could not be opened")
        running = true
        thread = Thread({
            val resampler = Resampler(deviceRate, targetRate)
            val buf = FloatArray(deviceRate / 10) // 100 ms
            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    onError("the microphone is in use by another app")
                    return@Thread
                }
                var errors = 0
                while (running) {
                    val n = record.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                    if (n < 0) {
                        Log.w(TAG, "AudioRecord.read error $n")
                        if (n == AudioRecord.ERROR_DEAD_OBJECT || ++errors > 20) {
                            onError("the microphone stopped (error $n)")
                            break
                        }
                        Thread.sleep(50)
                        continue
                    }
                    errors = 0
                    if (n > 0) onAudio(resampler.process(buf.copyOf(n)))
                }
            } catch (t: Throwable) {
                Log.e(TAG, "audio capture failed", t)
                onError(t.message ?: t.javaClass.simpleName)
            } finally {
                runCatching { record.stop() }
                record.release()
            }
        }, "audio-capture").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stop() {
        running = false
        thread?.join(1000)
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord? {
        val am = context.getSystemService(AudioManager::class.java)
        val unprocessed = am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val sources = buildList {
            if (unprocessed) add(MediaRecorder.AudioSource.UNPROCESSED to "unprocessed")
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION to "voice-recognition")
            add(MediaRecorder.AudioSource.MIC to "mic")
        }
        for ((source, name) in sources) {
            for (rate in listOf(targetRate, 48_000, 44_100)) {
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                if (min <= 0) continue
                val rec = runCatching {
                    AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, rate * 4))
                }.getOrNull() ?: continue
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    deviceRate = rate
                    sourceName = name
                    return rec
                }
                rec.release()
            }
        }
        return null
    }

    private companion object { const val TAG = "AudioCapture" }
}
