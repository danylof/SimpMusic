package org.simpmusic.lastfmradio.engine

import kotlinx.serialization.Serializable
import kotlin.random.Random

/** The Home panel's three artists (SPEC §5.1). Null where the charts have no fitting artist. */
@Serializable
data class RadioSuggestions(
    /** One of the user's top artists of the last 7 days. */
    val recent: String? = null,
    /** Played a lot overall, but not once in the last 3 months. */
    val rediscover: String? = null,
    /** Any of the user's all-time top artists. */
    val random: String? = null,
    /** One of the user's top genres, for a Tag station (not an artist, so not in [artists]). */
    val genre: String? = null,
) {
    val artists: List<String> get() = listOfNotNull(recent, rediscover, random)
}

/**
 * Picks the Home panel's artists from three of the user's charts.
 *
 * - **Recent:** from the top [RadioTuning.suggestRecentPool] of [week], ∝ plays.
 * - **Rediscover:** an artist in [overall] with at least [RadioTuning.suggestRediscoverMinPlays] plays
 *   who appears in neither [quarter] nor [week], ∝ plays, so long-time favourites come up first.
 * - **Random:** uniform over the top [RadioTuning.suggestRandomPool] of [overall].
 *
 * The three are distinct. Artists in [avoid] (the previous panel) are passed over while any other
 * candidate remains, so a refresh shows something new.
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

    val recent = pick(week.take(tuning.suggestRecentPool)) { it.plays.toDouble() }
    // The week too: a chart page can cut off the quarter's long tail, but never this week's artists.
    val playedLately = (quarter + week).mapTo(HashSet()) { ArtistKey.of(it.name) }
    val rediscover =
        pick(overall.filter { it.plays >= tuning.suggestRediscoverMinPlays && ArtistKey.of(it.name) !in playedLately }) {
            it.plays.toDouble()
        }
    val random = pick(overall.take(tuning.suggestRandomPool)) { 1.0 }
    return RadioSuggestions(recent, rediscover, random)
}
