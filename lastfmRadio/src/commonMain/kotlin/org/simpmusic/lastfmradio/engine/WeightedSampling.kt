package org.simpmusic.lastfmradio.engine

import kotlin.math.ln
import kotlin.random.Random

/** An index drawn with probability `weights[i] / Σ weights`, or -1 when no weight is positive. */
internal fun Random.weightedIndex(weights: DoubleArray): Int {
    var total = 0.0
    for (w in weights) if (w > 0.0) total += w
    if (total <= 0.0 || !total.isFinite()) return -1
    var r = nextDouble() * total
    for (i in weights.indices) {
        val w = weights[i]
        if (w <= 0.0) continue
        r -= w
        if (r < 0.0) return i
    }
    // Floating-point leftovers can leave r at a hair above 0 after the last positive weight.
    return weights.indexOfLast { it > 0.0 }
}

/**
 * [k] distinct items drawn with probability proportional to their weight, without replacement.
 *
 * Efraimidis & Spirakis (2006): give each item the key ln(u)/w with u ~ U(0,1) and keep the k largest
 * keys. That is distributed exactly like drawing one item ∝ w, removing it, and repeating, but in a
 * single pass. Items with non-positive weight are never drawn.
 */
internal fun <T> Random.weightedSampleWithoutReplacement(
    items: Map<T, Double>,
    k: Int,
): List<T> =
    items.entries
        .filter { it.value > 0.0 }
        .map { (item, weight) -> item to ln(nextDouble()) / weight }
        .sortedByDescending { it.second }
        .take(k)
        .map { it.first }
