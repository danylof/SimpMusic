package org.simpmusic.lastfmradio.engine

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/** Has the user played this artist? SPEC §4.4. */
enum class Familiarity { KNOWN, NEW }

/** An artist that can be drawn for a slot. */
data class Candidate(
    val artist: ArtistKey,
    val name: String,
    /** s(c) from the graph (§4.2). */
    val score: Double,
    /** Global Last.fm listeners; null until `artist.getInfo` has answered. */
    val listeners: Long?,
    val familiarity: Familiarity,
    /** s'(c) = s(c) / (listeners / L_ref)^α (§4.3). */
    val adjustedScore: Double,
)

// ---- §4.3 Popularity penalty ----

/** L_ref: the median listener count of the user's heaviest artists; null with no data. */
fun referenceListeners(listeners: List<Long>): Double? {
    val sorted = listeners.filter { it > 0 }.sorted()
    if (sorted.isEmpty()) return null
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
}

/**
 * (listeners / L_ref)^−α. The ratio is floored at [minRatio] so a near-empty duplicate artist page
 * (Last.fm has many) can't get an unbounded boost: at α = 0.6 and a floor of 0.01 the most a
 * candidate can gain is 100^0.6 ≈ 16×. Neutral (1) while listeners or L_ref are unknown.
 */
fun popularityFactor(
    listeners: Long?,
    reference: Double?,
    alpha: Double,
    minRatio: Double,
): Double {
    if (listeners == null || reference == null || alpha == 0.0) return 1.0
    return max(listeners / reference, minRatio).pow(-alpha)
}

// ---- §4.4 Known vs new ----

/**
 * KNOWN when the user has at least [minPlays] scrobbles of the artist, by their charts or by
 * `artist.getInfo`'s userplaycount. NEW when getInfo answered with fewer. Null when there's no way
 * to tell yet: such an artist waits out of both pools until its info arrives.
 */
fun familiarityOf(
    chartPlays: Long?,
    stats: ArtistStats?,
    minPlays: Long,
): Familiarity? {
    val plays = max(chartPlays ?: 0L, stats?.userPlays ?: 0L)
    return when {
        plays >= minPlays -> Familiarity.KNOWN
        stats != null -> Familiarity.NEW
        else -> null
    }
}

/**
 * The candidates that get an `artist.getInfo` call: the best [budget] by s(c) (SPEC §4.3 pre-cut).
 *
 * The budget is split between artists the user has played and the rest in proportion to how often
 * each pool is drawn from (1 − d and d), so neither pool starves on stations where the other side
 * scores higher. A side that can't use its share passes the rest to the other.
 */
fun precut(
    scores: Map<ArtistKey, Double>,
    chartPlays: Map<ArtistKey, Long>,
    minPlays: Long,
    budget: Int,
    newShare: Double,
): List<ArtistKey> {
    val order = byScoreDescending(scores)
    val (played, others) = scores.keys.partition { (chartPlays[it] ?: 0L) >= minPlays }
    var playedBudget = (budget * (1 - newShare)).roundToInt()
    var otherBudget = budget - playedBudget
    if (played.size < playedBudget) otherBudget += playedBudget - played.size
    if (others.size < otherBudget) playedBudget += otherBudget - others.size
    return (played.sortedWith(order).take(playedBudget) + others.sortedWith(order).take(otherBudget))
        .sortedWith(order)
}

/** The drawable pool: precut artists whose familiarity is known, with s'(c) applied. */
fun buildPool(
    keys: List<ArtistKey>,
    scores: Map<ArtistKey, Double>,
    chartPlays: Map<ArtistKey, Long>,
    stats: Map<ArtistKey, ArtistStats>,
    names: Map<ArtistKey, String>,
    reference: Double?,
    alpha: Double,
    tuning: RadioTuning,
): List<Candidate> =
    keys.mapNotNull { key ->
        val score = scores[key] ?: return@mapNotNull null
        if (score <= 0.0) return@mapNotNull null
        val info = stats[key]
        val familiarity = familiarityOf(chartPlays[key], info, tuning.knownMinPlays) ?: return@mapNotNull null
        val listeners = info?.listeners
        Candidate(
            artist = key,
            name = names[key] ?: key.value,
            score = score,
            listeners = listeners,
            familiarity = familiarity,
            adjustedScore = score * popularityFactor(listeners, reference, alpha, tuning.minListenersRatio),
        )
    }

/**
 * Sampling weight ∝ s'(c)^(1/τ) · f(c). Temperature τ flattens (τ > 1) or sharpens (τ < 1) the
 * score distribution; the session feedback multiplier f (§4.7) comes after it, so a skip halves an
 * artist's chances whatever the Variety slider says.
 */
fun samplingWeight(
    candidate: Candidate,
    temperature: Double,
    feedback: Double,
): Double = candidate.adjustedScore.pow(1.0 / temperature) * feedback

internal fun Random.sampleCandidate(
    candidates: List<Candidate>,
    weight: (Candidate) -> Double,
): Candidate? {
    val index = weightedIndex(DoubleArray(candidates.size) { weight(candidates[it]) })
    return if (index < 0) null else candidates[index]
}
