package org.simpmusic.lastfmradio.engine

import org.simpmusic.lastfmradio.match.MatchCandidate
import kotlin.math.ln

/** One track chosen by the engine, before it is matched to YouTube Music. */
data class RadioPick(
    /** Artist and title as Last.fm spells them (matcher input). */
    val artist: String,
    val title: String,
    val durationSeconds: Int?,
    val artistKey: ArtistKey,
    val trackKey: TrackKey,
    val familiarity: Familiarity,
    /** s'(c) of the artist when it was drawn. */
    val score: Double,
    val listeners: Long?,
    /** The catalogue track itself, when the station plays releases (Released filter): skip matching. */
    val match: MatchCandidate? = null,
)

/** The preview tool's balance metrics (SPEC §6.2). */
data class BalanceReport(
    val picks: Int,
    val distinctArtists: Int,
    /** Shannon entropy of the artist distribution, in bits. */
    val artistEntropyBits: Double,
    /** Entropy ÷ log2(distinct artists): 1 means every artist appeared equally often. */
    val evenness: Double,
    val newShare: Double,
    /** Share of the picks taken by the most frequent artist. */
    val topArtistShare: Double,
    /** Median listeners of the picks ÷ L_ref; below 1 means more niche than the user's usual. */
    val medianListenersRatio: Double?,
    /** Picks whose artist already played within the previous `spacing` picks. */
    val spacingViolations: Int,
    val trackRepeats: Int,
)

fun balanceReport(
    picks: List<RadioPick>,
    referenceListeners: Double?,
    spacing: Int,
): BalanceReport {
    val counts = picks.groupingBy { it.artistKey }.eachCount()
    val n = picks.size.toDouble()
    val entropy = counts.values.sumOf { c -> val p = c / n; -p * ln(p) / ln(2.0) }
    val distinct = counts.size
    val artists = picks.map { it.artistKey }
    val median = referenceListeners(picks.mapNotNull { it.listeners })
    return BalanceReport(
        picks = picks.size,
        distinctArtists = distinct,
        artistEntropyBits = entropy,
        evenness = if (distinct > 1) entropy / (ln(distinct.toDouble()) / ln(2.0)) else 1.0,
        newShare = if (picks.isEmpty()) 0.0 else picks.count { it.familiarity == Familiarity.NEW } / n,
        topArtistShare = if (picks.isEmpty()) 0.0 else (counts.values.maxOrNull() ?: 0) / n,
        medianListenersRatio = if (median != null && referenceListeners != null) median / referenceListeners else null,
        spacingViolations = artists.indices.count { i -> !isSpaced(artists[i], artists.subList(0, i), spacing) },
        trackRepeats = picks.size - picks.map { it.trackKey }.toSet().size,
    )
}
