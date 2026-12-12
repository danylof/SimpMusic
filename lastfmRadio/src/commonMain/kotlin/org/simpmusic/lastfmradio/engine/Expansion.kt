package org.simpmusic.lastfmradio.engine

import kotlin.math.pow
import kotlin.random.Random

/**
 * Candidate scores s(c) from the similarity graph (SPEC §4.2):
 *
 *     s(c) = seed(c) + Σ_a seed(a)·m(a, c)^γ + δ · Σ_b s₁(b)·m(b, c)^γ
 *
 * The first term is the seed's own weight. That is the same as treating every seed as similar to
 * itself with m = 1, so a seed that is also a neighbour of other seeds simply accumulates both.
 * The middle sum runs over the expanded seeds a (first hop); the last over the second-hop sources b,
 * weighted by their score s₁ after the first hop.
 *
 * Inputs are maps in insertion order and are iterated in that order, so the floating-point result
 * doesn't depend on hash order.
 */
fun candidateScores(
    seedWeights: Map<ArtistKey, Double>,
    firstHop: Map<ArtistKey, List<SimilarArtist>>,
    secondHop: Map<ArtistKey, List<SimilarArtist>>,
    gamma: Double,
    secondHopDamping: Double,
): Map<ArtistKey, Double> {
    val scores = LinkedHashMap(seedWeights)
    val firstSources = firstHop.keys.associateWith { seedWeights[it] ?: 0.0 }
    scores.addSpread(firstSources, firstHop, gamma, 1.0)
    // Second-hop sources are weighted by their first-hop score, captured before the second hop adds anything.
    val secondSources = secondHop.keys.associateWith { scores[it] ?: 0.0 }
    scores.addSpread(secondSources, secondHop, gamma, secondHopDamping)
    return scores
}

private fun MutableMap<ArtistKey, Double>.addSpread(
    sources: Map<ArtistKey, Double>,
    neighbours: Map<ArtistKey, List<SimilarArtist>>,
    gamma: Double,
    damping: Double,
) {
    for ((source, weight) in sources) {
        if (weight <= 0.0) continue
        for (similar in neighbours[source].orEmpty()) {
            val key = ArtistKey.of(similar.name)
            if (key == source || similar.match <= 0.0) continue
            this[key] = (this[key] ?: 0.0) + damping * weight * similar.match.coerceAtMost(1.0).pow(gamma)
        }
    }
}

/** First-hop seeds: [count] artists drawn ∝ weight without replacement, skipping ones already expanded. */
internal fun Random.pickSeeds(
    seedWeights: Map<ArtistKey, Double>,
    count: Int,
    alreadyExpanded: Set<ArtistKey>,
): List<ArtistKey> = weightedSampleWithoutReplacement(seedWeights.filterKeys { it !in alreadyExpanded }, count)

/**
 * Second-hop sources: the [count] best-scoring artists reached in the first hop that haven't been
 * expanded yet (expanding an artist twice adds nothing new).
 */
internal fun secondHopSources(
    scores: Map<ArtistKey, Double>,
    firstHop: Map<ArtistKey, List<SimilarArtist>>,
    alreadyExpanded: Set<ArtistKey>,
    count: Int,
): List<ArtistKey> {
    val reached = firstHop.values.flatMapTo(LinkedHashSet()) { list -> list.map { ArtistKey.of(it.name) } }
    return reached
        .filter { it !in alreadyExpanded }
        .sortedWith(byScoreDescending(scores))
        .take(count)
}

/** Undirected neighbour sets from every fetched similar list, for session feedback (SPEC §4.7). */
internal fun neighbourIndex(lists: Map<ArtistKey, List<SimilarArtist>>): Map<ArtistKey, Set<ArtistKey>> {
    val index = mutableMapOf<ArtistKey, MutableSet<ArtistKey>>()
    for ((source, similar) in lists) {
        for (entry in similar) {
            val key = ArtistKey.of(entry.name)
            if (key == source) continue
            index.getOrPut(source) { mutableSetOf() }.add(key)
            index.getOrPut(key) { mutableSetOf() }.add(source)
        }
    }
    return index
}

/** Highest score first; ties broken by key so the order is total and reproducible. */
internal fun byScoreDescending(scores: Map<ArtistKey, Double>): Comparator<ArtistKey> =
    compareByDescending<ArtistKey> { scores[it] ?: 0.0 }.thenBy { it.value }
