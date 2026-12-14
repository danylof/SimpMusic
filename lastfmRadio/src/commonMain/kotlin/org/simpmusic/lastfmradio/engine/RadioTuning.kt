package org.simpmusic.lastfmradio.engine

import org.simpmusic.lastfmradio.api.LastfmPeriod

/**
 * Every tunable number of the ranking engine (SPEC §4), in one place so the balance can be tuned with
 * the preview tool without touching logic. Defaults are the spec's starting points.
 *
 * The three user sliders are not here; they belong to a station ([StationConfig]).
 */
data class RadioTuning(
    // §4.1 Taste profile
    /** λ_p: each chart period's share of an artist's weight. */
    val periodWeights: Map<LastfmPeriod, Double> =
        mapOf(
            LastfmPeriod.WEEK to 0.15,
            LastfmPeriod.MONTH to 0.25,
            LastfmPeriod.HALF_YEAR to 0.30,
            LastfmPeriod.OVERALL to 0.30,
        ),
    val topArtistsPerPeriod: Int = 200,
    // §4.2 Candidate expansion
    /** K: seeds drawn ∝ w for one expansion. */
    val seedCount: Int = 50,
    val similarPerArtist: Int = 100,
    /** γ: sharpens similarity, so strong neighbours count for more than many weak ones. */
    val similarityExponent: Double = 1.5,
    /** Second hop (Discovery, Similar-to): how many first-hop candidates are expanded again. */
    val secondHopSeeds: Int = 30,
    /** δ: damping of second-hop contributions. */
    val secondHopDamping: Double = 0.35,
    /** Mix: share of seed weight that comes from loved tracks, the rest from top artists. */
    val mixLovedShare: Double = 0.5,
    // §4.3 Popularity penalty
    /** Candidates kept (best s(c) first) before listener counts are fetched. */
    val popularityPrecut: Int = 300,
    /**
     * Discovery and Similar-to: candidates given listener counts right after the first hop, before the
     * second, so a cold station has drawable artists within seconds rather than after every hop.
     */
    val earlyStatsArtists: Int = 40,
    /** L_ref is the median listeners of this many of the user's heaviest artists. */
    val referenceArtistCount: Int = 50,
    /** Floor on listeners / L_ref, which caps the boost an obscure artist can get at (1/floor)^α. */
    val minListenersRatio: Double = 0.01,
    // §4.4 Known vs new
    /** An artist with at least this many of the user's scrobbles is "known" (SPEC §11 Q1). */
    val knownMinPlays: Long = 1,
    // §4.5 Track choice
    val tracksPerArtist: Int = 50,
    /** β: Zipf flattening over an artist's top tracks; below 1, deep cuts get real airtime. */
    val trackRankExponent: Double = 0.6,
    /** Mix: weight multiplier for a track the user loved. */
    val lovedTrackBoost: Double = 1.5,
    /** Tracks scrobbled this recently are never picked (SPEC §11 Q2). */
    val recentExclusionDays: Int = 7,
    val recentTracksMaxPages: Int = 5,
    val userTopTracksLimit: Int = 1000,
    val lovedTracksLimit: Int = 1000,
    // §4.6 Sequencing
    val batchSize: Int = 10,
    /** The same artist doesn't come back within this many tracks... */
    val artistSpacing: Int = 12,
    /** ...unless the pool is too small, then within this many. */
    val relaxedArtistSpacing: Int = 6,
    /** Library and Mix: at most this many new-artist tracks in a row. */
    val maxConsecutiveNew: Int = 2,
    /** Draws one slot may spend on artists without usable tracks or on failed matches. */
    val drawsPerSlot: Int = 12,
    /** When the pool runs dry: how many more expansion rounds (new seeds, next hop) a session may run. */
    val maxRefillRounds: Int = 3,
    /** Background requests issued together; the shared rate limiter still caps them at 4/s. */
    val fetchChunk: Int = 8,
    // §4.7 Session feedback
    val quickSkipSeconds: Int = 30,
    val skipArtistFactor: Double = 0.5,
    val skipNeighbourFactor: Double = 0.9,
    val loveArtistFactor: Double = 1.5,
    // Matcher: Last.fm pick → YouTube Music video (§3.3)
    /** Minimum token-set similarity of the two base titles (brackets and " - …" removed). */
    val matchTitleSimilarity: Double = 0.85,
    /** A known length may differ by this share or by [matchDurationSeconds], whichever is larger. */
    val matchDurationRatio: Double = 0.10,
    val matchDurationSeconds: Int = 15,
    /** Words naming another version; a result with one is rejected unless the Last.fm title has it too. */
    val matchRejectWords: List<String> =
        listOf("live", "cover", "karaoke", "instrumental", "remix", "sped up", "slowed", "nightcore", "8d", "reverb"),
    /** How long a resolved or definitely-unmatched pick is remembered. */
    val matchCacheDays: Int = 30,
    // Queue (§3.4)
    /** Consecutive failed batches before the queue falls back once to YouTube's related tracks. */
    val failedBatchesBeforeFallback: Int = 2,
    /**
     * Tracks kept queued after the current one: a visible upcoming list, and Next always has somewhere
     * to go. The cost: a quick skip only shapes picks after these, since they are already chosen.
     */
    val tracksAhead: Int = 10,
    /** Picks saved for a restart (§3.4): enough to keep spacing and avoid repeats for ~20 hours. */
    val savedHistoryLimit: Int = 300,
    /** A track left this close to its end finished rather than being skipped. */
    val endSlackSeconds: Int = 3,
    // Home panel (§5.1)
    /** Artists fetched per chart for the panel: 1000 is one page, enough to tell "not in 3 months". */
    val suggestChartLimit: Int = 1000,
    /** Recent: drawn ∝ plays from this many of the 7-day chart's top artists. */
    val suggestRecentPool: Int = 10,
    /** Rediscover: all-time plays an artist needs to count as one the user played a lot. */
    val suggestRediscoverMinPlays: Long = 20,
    /** Random: drawn uniformly from this many of the all-time top artists. */
    val suggestRandomPool: Int = 500,
    /** The panel's picks are re-rolled when they are older than this. */
    val suggestRefreshHours: Int = 12,
)

enum class StationKind {
    /** Only artists the user has played, leaning to tracks they've played less. */
    LIBRARY,

    /** Loved tracks and top artists, with close neighbours. */
    MIX,

    /** Artists the user hasn't scrobbled, reached through their neighbourhood (two hops). */
    DISCOVERY,

    /** One artist and its neighbourhood; the user's profile only filters recent plays and known/new. */
    SIMILAR_ARTIST,
}

/**
 * One station and its three sliders (SPEC §5): Familiar ↔ New ([newShare], d), Popular ↔ Niche
 * ([popularityAlpha], α), Focused ↔ Varied ([temperature], τ).
 */
data class StationConfig(
    val kind: StationKind,
    val newShare: Double = defaultNewShare(kind),
    val popularityAlpha: Double = DEFAULT_ALPHA,
    val temperature: Double = DEFAULT_TEMPERATURE,
    /** [StationKind.SIMILAR_ARTIST] only. */
    val seedArtist: String? = null,
) {
    init {
        require(newShare in 0.0..1.0) { "newShare must be in [0, 1]" }
        require(popularityAlpha in ALPHA_RANGE) { "popularityAlpha must be in $ALPHA_RANGE" }
        require(temperature in TEMPERATURE_RANGE) { "temperature must be in $TEMPERATURE_RANGE" }
        require(kind != StationKind.LIBRARY || newShare == 0.0) { "Library plays only artists the user has played" }
        require(kind != StationKind.SIMILAR_ARTIST || !seedArtist.isNullOrBlank()) { "Similar-to needs a seed artist" }
    }

    companion object {
        val ALPHA_RANGE = 0.0..0.6
        const val DEFAULT_ALPHA = 0.25
        val TEMPERATURE_RANGE = 0.5..2.0
        const val DEFAULT_TEMPERATURE = 1.0

        fun defaultNewShare(kind: StationKind): Double =
            when (kind) {
                StationKind.LIBRARY -> 0.0
                StationKind.MIX -> 0.3
                StationKind.DISCOVERY -> 0.8
                StationKind.SIMILAR_ARTIST -> 0.5
            }
    }
}
