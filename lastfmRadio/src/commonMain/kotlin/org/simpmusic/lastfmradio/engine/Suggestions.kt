package org.simpmusic.lastfmradio.engine

import kotlinx.serialization.Serializable
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The Home panel's picks (SPEC §5.1), up to [RadioTuning.suggestPerKind] of each kind. A list is
 * shorter, or empty, where the charts have too few fitting artists.
 */
@Serializable
data class RadioSuggestions(
    /** Among the user's top artists of the last 3 months. */
    val recent: List<String> = emptyList(),
    /** Played a lot overall, but not once in the last 3 months. */
    val rediscover: List<String> = emptyList(),
    /** Any of the user's all-time top artists. */
    val random: List<String> = emptyList(),
    /** Among the user's top genres, for Tag stations (not artists, so not in [artists]). */
    val genres: List<String> = emptyList(),
    /** Among the genres next to the user's ([nearbyGenres]), also for Tag stations. */
    val nearby: List<String> = emptyList(),
    /** Among the user's top genres again, for Tag stations of new releases ([Released.RECENT]). */
    val fresh: List<String> = emptyList(),
) {
    val artists: List<String> get() = recent + rediscover + random
}

/**
 * Picks the Home panel's artists from three of the user's charts, [RadioTuning.suggestPerKind] of each
 * kind, drawn without replacement:
 *
 * - **Recent:** from the top [RadioTuning.suggestRecentPool] of [quarter], ∝ √plays.
 * - **Rediscover:** artists in [overall] with at least [RadioTuning.suggestRediscoverMinPlays] plays
 *   who appear in neither [quarter] nor [week], ∝ plays, so long-time favourites come up first.
 * - **Random:** uniform over the top [RadioTuning.suggestRandomPool] of [overall].
 *
 * No artist appears twice on the panel. Artists in [avoid] (the previous panel) are passed over
 * while any other candidate remains, so a refresh shows something new.
 */
fun Random.suggestArtists(
    week: List<ArtistPlays>,
    quarter: List<ArtistPlays>,
    overall: List<ArtistPlays>,
    avoid: Set<ArtistKey> = emptySet(),
    tuning: RadioTuning = RadioTuning(),
): RadioSuggestions {
    val taken = mutableSetOf<ArtistKey>()

    fun pick(
        candidates: List<ArtistPlays>,
        weight: (ArtistPlays) -> Double,
    ): String? {
        val open = candidates.filter { ArtistKey.of(it.name) !in taken }
        val fresh = open.filter { ArtistKey.of(it.name) !in avoid }.ifEmpty { open }
        val chosen = fresh.getOrNull(weightedIndex(DoubleArray(fresh.size) { weight(fresh[it]) })) ?: return null
        taken += ArtistKey.of(chosen.name)
        return chosen.name
    }

    fun pickSome(
        candidates: List<ArtistPlays>,
        weight: (ArtistPlays) -> Double,
    ): List<String> = List(tuning.suggestPerKind) { pick(candidates, weight) }.filterNotNull()

    val recent = pickSome(quarter.take(tuning.suggestRecentPool)) { sqrt(it.plays.toDouble()) }
    // The week too: a chart page can cut off the quarter's long tail, but never this week's artists.
    val playedLately = (quarter + week).mapTo(HashSet()) { ArtistKey.of(it.name) }
    val forgotten = overall.filter { it.plays >= tuning.suggestRediscoverMinPlays && ArtistKey.of(it.name) !in playedLately }
    val rediscover = pickSome(forgotten) { it.plays.toDouble() }
    val random = pickSome(overall.take(tuning.suggestRandomPool)) { 1.0 }
    return RadioSuggestions(recent, rediscover, random)
}
