package io.github.alazcelik.birdcall.engine

import io.github.alazcelik.birdcall.data.Species
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class LiveSpecies(
    val species: Species,
    val confidence: Float,
    val lastMs: Long,
    val detections: Int,
    val entryId: Long,
    val possible: Boolean,
    val unusual: Boolean,
)

data class LiveState(
    val running: Boolean = false,
    val startedMs: Long = 0,
    val micRate: Int = 0,
    val micSource: String = "",
    val windowsAnalysed: Int = 0,
    val lastInferenceMs: Long = 0,
    /** Every species heard this session, most recent first. */
    val heard: List<LiveSpecies> = emptyList(),
    val records: Int = 0,
    val error: String? = null,
) {
    val threatenedCount: Int get() = heard.count { it.species.iucn.isThreatened }
}

/** Live state of the current listening session, shared between the service and the UI. */
class LiveSession {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()

    private val _spectrogram = MutableSharedFlow<FloatArray>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val spectrogram: SharedFlow<FloatArray> = _spectrogram.asSharedFlow()

    fun emitColumn(c: FloatArray) { _spectrogram.tryEmit(c) }

    fun update(f: (LiveState) -> LiveState) = _state.update(f)

    fun onHeard(s: LiveSpecies) = _state.update { st ->
        st.copy(heard = listOf(s) + st.heard.filter { it.species.ix != s.species.ix })
    }
}
