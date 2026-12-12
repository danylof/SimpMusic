package org.simpmusic.lastfmradio.engine

import org.simpmusic.lastfmradio.api.LastfmPeriod
import kotlin.math.ln

/**
 * The user's taste: a weight per artist (SPEC §4.1) plus what's needed to tell known artists from
 * new ones (§4.4).
 */
data class TasteProfile(
    /** w(a), normalised so Σ w = 1. */
    val weights: Map<ArtistKey, Double>,
    /** The user's plays per artist: the largest count any chart reported (overall is a superset). */
    val plays: Map<ArtistKey, Long>,
    /** Last.fm's spelling, for display and for API calls. */
    val names: Map<ArtistKey, String>,
) {
    val isEmpty: Boolean get() = weights.isEmpty()

    companion object {
        val EMPTY = TasteProfile(emptyMap(), emptyMap(), emptyMap())
    }
}

/**
 * w(a) = Σ_p λ_p · ln(1 + plays(a, p)), normalised to Σ w = 1.
 *
 * A period missing from [charts] (the request failed) simply contributes nothing; normalising
 * afterwards keeps w a distribution either way.
 */
fun buildProfile(
    charts: Map<LastfmPeriod, List<ArtistPlays>>,
    periodWeights: Map<LastfmPeriod, Double>,
): TasteProfile {
    val raw = linkedMapOf<ArtistKey, Double>()
    val plays = mutableMapOf<ArtistKey, Long>()
    val names = mutableMapOf<ArtistKey, String>()
    // Iterate periods in a fixed order so floating-point sums don't depend on map order.
    for (period in LastfmPeriod.entries) {
        val chart = charts[period] ?: continue
        val lambda = periodWeights[period] ?: continue
        for (entry in chart) {
            if (entry.plays <= 0) continue
            val key = ArtistKey.of(entry.name)
            raw[key] = (raw[key] ?: 0.0) + lambda * ln(1.0 + entry.plays)
            plays[key] = maxOf(plays[key] ?: 0L, entry.plays)
            names.getOrPut(key) { entry.name }
        }
    }
    return TasteProfile(raw.normalized(), plays, names)
}

/**
 * Mix station seeds (SPEC §2): a blend of the profile and the artists of loved tracks.
 *
 * loved(a) = ln(1 + number of loved tracks by a), normalised the same way as w, so one artist
 * with fifty loved tracks doesn't drown the rest. Result = (1 − η)·w + η·loved, with η = [lovedShare].
 */
fun mixSeedWeights(
    profile: TasteProfile,
    loved: List<TrackRef>,
    lovedShare: Double,
): Map<ArtistKey, Double> {
    val counts = loved.groupingBy { ArtistKey.of(it.artist) }.eachCount()
    if (counts.isEmpty()) return profile.weights
    val lovedWeights = counts.mapValues { (_, n) -> ln(1.0 + n) }.normalized()
    val keys = LinkedHashSet(profile.weights.keys).apply { addAll(lovedWeights.keys) }
    return keys.associateWith { key ->
        (1 - lovedShare) * (profile.weights[key] ?: 0.0) + lovedShare * (lovedWeights[key] ?: 0.0)
    }
}

internal fun <K> Map<K, Double>.normalized(): Map<K, Double> {
    val total = values.sum()
    if (total <= 0.0) return emptyMap()
    return mapValues { it.value / total }
}
