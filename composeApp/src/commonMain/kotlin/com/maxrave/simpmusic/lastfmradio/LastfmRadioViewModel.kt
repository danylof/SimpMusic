package com.maxrave.simpmusic.lastfmradio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maxrave.data.lastfmradio.LastfmRadioQueue
import com.maxrave.data.lastfmradio.LastfmRadioQueue.StartResult
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import kotlin.math.roundToInt

// LFM-RADIO: fork feature (SPEC §5). The station picker's state and its per-station sliders.

/** DataStore key of the picker's settings: last station, sliders per station, last seed artist. */
private const val PREFS_KEY = "lfm_radio_picker"

/** The three sliders of one station (SPEC §5). */
@Serializable
data class StationTuning(
    val newShare: Double,
    val popularityAlpha: Double,
    val temperature: Double,
) {
    /** False for a stored value from an older range; callers drop it rather than crash a station start. */
    val isValid: Boolean
        get() =
            newShare in 0.0..1.0 &&
                popularityAlpha in StationConfig.ALPHA_RANGE &&
                temperature in StationConfig.TEMPERATURE_RANGE

    companion object {
        fun defaults(kind: StationKind) =
            StationTuning(StationConfig.defaultNewShare(kind), StationConfig.DEFAULT_ALPHA, StationConfig.DEFAULT_TEMPERATURE)

        /**
         * Song radio is for discovery: 70 % new artists, a stronger lean to less-listened artists than
         * the stations' 0.25, and flatter sampling (τ 1.5) so it strays further from the song's artist.
         */
        val SONG_RADIO = StationTuning(newShare = 0.7, popularityAlpha = 0.4, temperature = 1.5)
    }
}

data class LastfmRadioUiState(
    val kind: StationKind = StationKind.DISCOVERY,
    val tunings: Map<StationKind, StationTuning> = StationKind.entries.associateWith(StationTuning::defaults),
    val seedArtist: String = "",
    val loggedIn: Boolean = true,
    val available: Boolean = true,
    val starting: Boolean = false,
    val problem: LastfmRadioProblem? = null,
) {
    val tuning: StationTuning get() = tunings.getValue(kind)
}

enum class LastfmRadioProblem { NO_KEY, NOT_LOGGED_IN, NOTHING_PLAYABLE, NEED_ARTIST }

/**
 * Holds what the picker shows and starts the chosen station through [LastfmRadioQueue].
 *
 * The start itself runs in the queue's own scope, not [viewModelScope], so closing the sheet while the
 * first batch resolves doesn't cancel it. The result comes back to [state] and [started], which are
 * thread-safe, so the callback may arrive on any thread.
 */
class LastfmRadioViewModel(
    private val dataStoreManager: DataStoreManager,
    private val queue: LastfmRadioQueue,
    private val mediaPlayerHandler: MediaPlayerHandler,
) : ViewModel() {
    private val _state = MutableStateFlow(LastfmRadioUiState(available = queue.isAvailable))
    val state: StateFlow<LastfmRadioUiState> = _state.asStateFlow()

    // A one-off event rather than state: the sheet closes once, not every time it recomposes.
    private val _started = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val started: SharedFlow<Unit> = _started.asSharedFlow()

    init {
        viewModelScope.launch {
            val prefs = decode(dataStoreManager.getString(PREFS_KEY).first())
            _state.update { state ->
                state.copy(
                    kind = prefs?.kind ?: state.kind,
                    tunings = state.tunings + prefs?.tunings.orEmpty().filterValues { it.isValid },
                    seedArtist = prefs?.seedArtist.orEmpty(),
                )
            }
        }
        // Followed rather than read once: logging in from Settings and coming back enables Play.
        viewModelScope.launch {
            dataStoreManager.lastfmUsername.collect { user -> _state.update { it.copy(loggedIn = user.isNotBlank()) } }
        }
    }

    fun select(kind: StationKind) = _state.update { it.copy(kind = kind, problem = null) }

    fun setSeedArtist(text: String) = _state.update { it.copy(seedArtist = text, problem = null) }

    fun setNewShare(value: Float) = tune { it.copy(newShare = value.rounded()) }

    fun setPopularityAlpha(value: Float) = tune { it.copy(popularityAlpha = value.rounded()) }

    fun setTemperature(value: Float) = tune { it.copy(temperature = value.rounded()) }

    fun resetTuning() = tune { StationTuning.defaults(_state.value.kind) }

    fun play() {
        val state = _state.value
        if (state.starting) return
        val seed = state.seedArtist.trim()
        if (state.kind == StationKind.SIMILAR_ARTIST && seed.isEmpty()) {
            _state.update { it.copy(problem = LastfmRadioProblem.NEED_ARTIST) }
            return
        }
        val tuning = state.tuning
        val config =
            StationConfig(
                kind = state.kind,
                newShare = if (state.kind == StationKind.LIBRARY) 0.0 else tuning.newShare,
                popularityAlpha = tuning.popularityAlpha,
                temperature = tuning.temperature,
                seedArtist = seed.takeIf { state.kind == StationKind.SIMILAR_ARTIST },
            )
        _state.update { it.copy(starting = true, problem = null) }
        viewModelScope.launch { save(state) }
        queue.launch(config, mediaPlayerHandler) { result ->
            val problem =
                when (result) {
                    StartResult.Started -> null
                    StartResult.NoApiKey -> LastfmRadioProblem.NO_KEY
                    StartResult.NotLoggedIn -> LastfmRadioProblem.NOT_LOGGED_IN
                    StartResult.NothingPlayable -> LastfmRadioProblem.NOTHING_PLAYABLE
                }
            _state.update { it.copy(starting = false, problem = problem) }
            if (problem == null) _started.tryEmit(Unit)
        }
    }

    private fun tune(change: (StationTuning) -> StationTuning) {
        _state.update { state ->
            val next = change(state.tuning)
            if (next.isValid) state.copy(tunings = state.tunings + (state.kind to next)) else state
        }
        viewModelScope.launch { save(_state.value) }
    }

    private suspend fun save(state: LastfmRadioUiState) {
        dataStoreManager.putString(PREFS_KEY, json.encodeToString(Prefs.serializer(), Prefs(state.kind, state.tunings, state.seedArtist)))
    }

    @Serializable
    private data class Prefs(
        val kind: StationKind,
        val tunings: Map<StationKind, StationTuning> = emptyMap(),
        val seedArtist: String = "",
    )

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String?): Prefs? = text?.let { runCatching { json.decodeFromString(Prefs.serializer(), it) }.getOrNull() }
    }
}

/** Slider values are kept to two decimals, so stored settings stay readable. */
internal fun Float.rounded(): Double = (this * 100).roundToInt() / 100.0
