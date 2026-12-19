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
import org.simpmusic.lastfmradio.engine.Released
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import kotlin.math.roundToInt

// LFM-RADIO: fork feature (SPEC §5). The station picker's state and its per-station sliders.

/** DataStore key of the picker's settings: last station, sliders per station, last seed artist. */
private const val PREFS_KEY = "lfm_radio_picker"

/** The three sliders of one station (SPEC §5), and its Released filter (§2). */
@Serializable
data class StationTuning(
    val newShare: Double,
    val popularityAlpha: Double,
    val temperature: Double,
    val released: Released = Released.ANY,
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
    val seedTag: String = "",
    /** The user's top genres for the Tag chips; null until they've loaded. */
    val genres: List<String>? = null,
    /** Genres next to the user's, for the Nearby chips; null until they've loaded. */
    val nearbyGenres: List<String>? = null,
    val loggedIn: Boolean = true,
    val available: Boolean = true,
    val starting: Boolean = false,
    val problem: LastfmRadioProblem? = null,
) {
    val tuning: StationTuning get() = tunings.getValue(kind)
}

enum class LastfmRadioProblem { NO_KEY, NOT_LOGGED_IN, OFFLINE, NOTHING_PLAYABLE, NEED_ARTIST, NEED_TAG }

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

    // Declared before init: initialisers run in source order, and init may already call loadGenres().
    private var genresRequested = false

    init {
        viewModelScope.launch {
            val prefs = decode(dataStoreManager.getString(PREFS_KEY).first())
            _state.update { state ->
                state.copy(
                    kind = prefs?.kind ?: state.kind,
                    tunings = state.tunings + prefs?.tunings.orEmpty().filterValues { it.isValid },
                    seedArtist = prefs?.seedArtist.orEmpty(),
                    seedTag = prefs?.seedTag.orEmpty(),
                )
            }
            if (_state.value.kind == StationKind.TAG) loadGenres()
        }
        // Followed rather than read once: logging in from Settings and coming back enables Play.
        viewModelScope.launch {
            dataStoreManager.lastfmUsername.collect { user -> _state.update { it.copy(loggedIn = user.isNotBlank()) } }
        }
    }

    fun select(kind: StationKind) {
        _state.update { it.copy(kind = kind, problem = null) }
        if (kind == StationKind.TAG) loadGenres()
    }

    fun setSeedArtist(text: String) = _state.update { it.copy(seedArtist = text, problem = null) }

    fun setSeedTag(text: String) = _state.update { it.copy(seedTag = text, problem = null) }

    /**
     * The Tag chips: about 30 artist.getTopTags calls the first time (~8 s at 4 req/s), cached for a
     * month after; then the Nearby chips, which leave the user's genres out and cost about 60 more.
     * Only once the Tag station is chosen, so opening the picker costs nothing.
     */
    private fun loadGenres() {
        if (genresRequested) return
        genresRequested = true
        viewModelScope.launch {
            val genres = queue.userGenres()
            _state.update { it.copy(genres = genres) }
            val nearby = queue.nearbyGenres(own = genres)
            _state.update { it.copy(nearbyGenres = nearby) }
        }
    }

    fun setNewShare(value: Float) = tune { it.copy(newShare = value.rounded()) }

    fun setPopularityAlpha(value: Float) = tune { it.copy(popularityAlpha = value.rounded()) }

    fun setTemperature(value: Float) = tune { it.copy(temperature = value.rounded()) }

    fun setReleased(value: Released) = tune { it.copy(released = value) }

    // The sliders only: the Released filter is a choice of music, not a setting to fall back from.
    fun resetTuning() = tune { StationTuning.defaults(_state.value.kind).copy(released = it.released) }

    fun play() {
        val state = _state.value
        if (state.starting) return
        val seed = state.seedArtist.trim()
        if (state.kind == StationKind.SIMILAR_ARTIST && seed.isEmpty()) {
            _state.update { it.copy(problem = LastfmRadioProblem.NEED_ARTIST) }
            return
        }
        val tag = state.seedTag.trim()
        if (state.kind == StationKind.TAG && tag.isEmpty()) {
            _state.update { it.copy(problem = LastfmRadioProblem.NEED_TAG) }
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
                seedTag = tag.takeIf { state.kind == StationKind.TAG },
                released = if (state.kind.hasReleasedFilter) tuning.released else Released.ANY,
            )
        _state.update { it.copy(starting = true, problem = null) }
        viewModelScope.launch { save(state) }
        queue.launch(config, mediaPlayerHandler) { result ->
            val problem =
                when (result) {
                    StartResult.Started -> null
                    StartResult.NoApiKey -> LastfmRadioProblem.NO_KEY
                    StartResult.NotLoggedIn -> LastfmRadioProblem.NOT_LOGGED_IN
                    StartResult.Offline -> LastfmRadioProblem.OFFLINE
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
        val prefs = Prefs(state.kind, state.tunings, state.seedArtist, state.seedTag)
        dataStoreManager.putString(PREFS_KEY, json.encodeToString(Prefs.serializer(), prefs))
    }

    @Serializable
    private data class Prefs(
        val kind: StationKind,
        val tunings: Map<StationKind, StationTuning> = emptyMap(),
        val seedArtist: String = "",
        val seedTag: String = "",
    )

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String?): Prefs? = text?.let { runCatching { json.decodeFromString(Prefs.serializer(), it) }.getOrNull() }
    }
}

/** Slider values are kept to two decimals, so stored settings stay readable. */
internal fun Float.rounded(): Double = (this * 100).roundToInt() / 100.0

/**
 * Whether the picker offers the Released filter. Not on Library: it plays the user's own artists,
 * and checking a whole library against the catalogue costs more than it's worth for now.
 */
internal val StationKind.hasReleasedFilter: Boolean get() = this != StationKind.LIBRARY
