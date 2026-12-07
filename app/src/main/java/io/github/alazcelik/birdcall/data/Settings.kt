package io.github.alazcelik.birdcall.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LocationFilter { OFF, MARK, HIDE }

data class AppSettings(
    /** Minimum model confidence for a record. */
    val threshold: Float = 0.5f,
    /** Threatened species are logged from 60 % of the threshold, flagged "possible". */
    val threatenedBoost: Boolean = true,
    val locationFilter: LocationFilter = LocationFilter.MARK,
    val includeOtherAnimals: Boolean = false,
    val logNoise: Boolean = true,
    val saveClips: Boolean = true,
    val skipHumanClips: Boolean = true,
    val alertThreatened: Boolean = true,
    val alertThreatSounds: Boolean = true,
    val nameStyle: NameStyle = NameStyle.DEVICE_LANGUAGE,
) {
    fun thresholdFor(s: Species): Float = if (threatenedBoost && s.iucn.isThreatened) threshold * 0.6f else threshold
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = state.asStateFlow()
    val current: AppSettings get() = state.value

    private fun read(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            threshold = prefs.getFloat("threshold", d.threshold),
            threatenedBoost = prefs.getBoolean("threatenedBoost", d.threatenedBoost),
            locationFilter = enumOr(prefs.getString("locationFilter", null), d.locationFilter),
            includeOtherAnimals = prefs.getBoolean("includeOtherAnimals", d.includeOtherAnimals),
            logNoise = prefs.getBoolean("logNoise", d.logNoise),
            saveClips = prefs.getBoolean("saveClips", d.saveClips),
            skipHumanClips = prefs.getBoolean("skipHumanClips", d.skipHumanClips),
            alertThreatened = prefs.getBoolean("alertThreatened", d.alertThreatened),
            alertThreatSounds = prefs.getBoolean("alertThreatSounds", d.alertThreatSounds),
            nameStyle = enumOr(prefs.getString("nameStyle", null), d.nameStyle),
        )
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val s = transform(state.value)
        prefs.edit()
            .putFloat("threshold", s.threshold)
            .putBoolean("threatenedBoost", s.threatenedBoost)
            .putString("locationFilter", s.locationFilter.name)
            .putBoolean("includeOtherAnimals", s.includeOtherAnimals)
            .putBoolean("logNoise", s.logNoise)
            .putBoolean("saveClips", s.saveClips)
            .putBoolean("skipHumanClips", s.skipHumanClips)
            .putBoolean("alertThreatened", s.alertThreatened)
            .putBoolean("alertThreatSounds", s.alertThreatSounds)
            .putString("nameStyle", s.nameStyle.name)
            .apply()
        state.value = s
    }

    private inline fun <reified E : Enum<E>> enumOr(v: String?, d: E): E =
        v?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: d
}
