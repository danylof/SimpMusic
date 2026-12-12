package org.simpmusic.lastfmradio.engine

import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

/**
 * Weight of the track at [rank] (0 = the artist's most popular) in its artist's top list (SPEC §4.5):
 *
 *     p(t) ∝ (r + 1)^(−β)                    Zipf, flattened by β < 1
 *          × 1 / (1 + ln(1 + myplays(t)))    Library: favour tracks the user has played less
 *          × lovedBoost if t is loved        Mix
 */
fun trackWeight(
    rank: Int,
    myPlays: Long,
    loved: Boolean,
    station: StationKind,
    tuning: RadioTuning,
): Double {
    var weight = (rank + 1.0).pow(-tuning.trackRankExponent)
    if (station == StationKind.LIBRARY) weight /= 1.0 + ln(1.0 + myPlays)
    if (station == StationKind.MIX && loved) weight *= tuning.lovedTrackBoost
    return weight
}

/** A track drawn ∝ [weight] among those not [excluded], or null when none is left. */
internal fun Random.pickTrack(
    tracks: List<CatalogTrack>,
    excluded: (TrackKey) -> Boolean,
    weight: (rank: Int, key: TrackKey) -> Double,
): Pair<CatalogTrack, TrackKey>? {
    val keys = tracks.map { TrackKey.of(it.artist, it.title) }
    val weights = DoubleArray(tracks.size) { i -> if (excluded(keys[i])) 0.0 else weight(i, keys[i]) }
    val index = weightedIndex(weights)
    return if (index < 0) null else tracks[index] to keys[index]
}
