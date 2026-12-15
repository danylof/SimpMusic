package org.simpmusic.lastfmradio.session

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.Familiarity
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.Released
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.TrackKey

/**
 * What survives an app restart (SPEC §3.4): the station's settings and its recent picks.
 *
 * The profile and graph aren't saved. They come back from the Last.fm response cache in a few
 * seconds, and saving them would duplicate that cache.
 */
@Serializable
data class SavedStation(
    val kind: StationKind,
    val newShare: Double,
    val popularityAlpha: Double,
    val temperature: Double,
    val seedArtist: String? = null,
    val history: List<SavedPick> = emptyList(),
    val seedTag: String? = null,
    val released: Released = Released.ANY,
) {
    /** Null when the saved values no longer pass [StationConfig]'s checks (e.g. a range changed). */
    fun config(): StationConfig? =
        runCatching { StationConfig(kind, newShare, popularityAlpha, temperature, seedArtist, seedTag, released) }.getOrNull()

    /** The saved picks as session history. Scores aren't kept; history only needs keys and familiarity. */
    fun picks(): List<RadioPick> =
        history.map { saved ->
            RadioPick(
                artist = saved.artist,
                title = saved.title,
                durationSeconds = null,
                artistKey = ArtistKey.of(saved.artist),
                trackKey = TrackKey.of(saved.artist, saved.title),
                familiarity = saved.familiarity,
                score = 0.0,
                listeners = null,
            )
        }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun of(
            config: StationConfig,
            history: List<RadioPick>,
            tuning: RadioTuning = RadioTuning(),
        ) = SavedStation(
            kind = config.kind,
            newShare = config.newShare,
            popularityAlpha = config.popularityAlpha,
            temperature = config.temperature,
            seedArtist = config.seedArtist,
            history = history.takeLast(tuning.savedHistoryLimit).map { SavedPick(it.artist, it.title, it.familiarity) },
            seedTag = config.seedTag,
            released = config.released,
        )

        /** Null for anything unreadable: a missing station is better than a crash on restore. */
        fun decode(text: String?): SavedStation? = text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

@Serializable
data class SavedPick(
    val artist: String,
    val title: String,
    val familiarity: Familiarity,
)

/**
 * Whether a track that stopped playing after [listenedMillis] was left early (a skip) rather than
 * played to its end. An unknown length counts as left early; [RadioSession.onSkipped] then decides
 * by the listened time alone, and a track heard for 30 s or more never counts.
 */
fun isEarlyExit(
    listenedMillis: Long,
    durationSeconds: Int?,
    tuning: RadioTuning = RadioTuning(),
): Boolean {
    if (durationSeconds == null || durationSeconds <= 0) return true
    return listenedMillis < (durationSeconds - tuning.endSlackSeconds) * 1000L
}
