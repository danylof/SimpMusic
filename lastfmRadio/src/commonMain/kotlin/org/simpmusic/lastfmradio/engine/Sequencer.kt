package org.simpmusic.lastfmradio.engine

import kotlin.random.Random

/** One way to fill a slot: draw from [pool], skipping artists heard in the last [spacing] tracks. */
data class SlotRule(
    val pool: Familiarity,
    val spacing: Int,
)

/**
 * The rules to try for the next slot, most preferred first (SPEC §4.4, §4.6).
 *
 * - The slot goes to the new pool with probability d, otherwise to the known pool.
 * - Library and Mix: after [RadioTuning.maxConsecutiveNew] new tracks in a row, the slot is known.
 * - When the preferred pool can't fill the slot, relax artist spacing 12 → 6 first. Only then fall
 *   back to the other pool, which is never allowed at d = 0 (Library stays 100 % known) or d = 1.
 * - With the Released filter on, the other pool comes before relaxed spacing instead: the filter
 *   leaves small pools (a decade's known artists in one genre can be a handful), and there the
 *   old order would trade variety for the known/new balance on every few slots.
 *
 * [recent] is the familiarity of the tracks already queued, oldest first.
 */
fun Random.slotRules(
    station: StationConfig,
    recent: List<Familiarity>,
    tuning: RadioTuning,
): List<SlotRule> {
    val d = station.newShare
    val limitsNewRuns = station.kind == StationKind.LIBRARY || station.kind == StationKind.MIX
    val newRun = recent.takeLastWhile { it == Familiarity.NEW }.size
    val preferred =
        when {
            d <= 0.0 -> Familiarity.KNOWN
            d >= 1.0 -> Familiarity.NEW
            limitsNewRuns && newRun >= tuning.maxConsecutiveNew -> Familiarity.KNOWN
            nextDouble() < d -> Familiarity.NEW
            else -> Familiarity.KNOWN
        }
    val spacings = listOf(tuning.artistSpacing, tuning.relaxedArtistSpacing).distinct()
    val pools =
        if (d <= 0.0 || d >= 1.0) {
            listOf(preferred)
        } else {
            listOf(preferred, if (preferred == Familiarity.NEW) Familiarity.KNOWN else Familiarity.NEW)
        }
    return if (station.released == Released.ANY) {
        pools.flatMap { pool -> spacings.map { SlotRule(pool, it) } }
    } else {
        spacings.flatMap { spacing -> pools.map { SlotRule(it, spacing) } }
    }
}

/** True when [artist] isn't among the last [spacing] entries of [history] (oldest first). */
fun isSpaced(
    artist: ArtistKey,
    history: List<ArtistKey>,
    spacing: Int,
): Boolean {
    val from = (history.size - spacing).coerceAtLeast(0)
    for (i in from until history.size) if (history[i] == artist) return false
    return true
}
