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
    /**
     * Discovery: seeds expanded before the first track (with listener counts for the best
     * [fetchChunk] candidates), so the opener is new with probability d like any other slot (§4.8).
     */
    val coldStartSeeds: Int = 4,
    /** L_ref is the median listeners of this many of the user's heaviest artists. */
    val referenceArtistCount: Int = 50,
    /** Floor on listeners / L_ref, which caps the boost an obscure artist can get at (1/floor)^α. */
    val minListenersRatio: Double = 0.01,
    // §4.4 Known vs new
    /** An artist with at least this many of the user's scrobbles is "known" (SPEC §11 Q1). */
    val knownMinPlays: Long = 1,
    /**
     * The user's library, read only to tell played artists from new ones: the all-time chart at this
     * page size (the cold start reads page 1, which the Home panel reads too), the rest of it at the
     * start of the expansion. The profile still takes [topArtistsPerPeriod]. Without it the pre-cut
     * spends its new-artist budget on artists the user played once or twice, which getInfo then
     * marks known: a long library can have thousands of those.
     */
    val libraryChartLimit: Int = 1000,
    /** Pages read at most, so 10 000 artists; the rest are told apart by getInfo as before. */
    val libraryChartPages: Int = 10,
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
    /** Tracks found before a station starts playing (§4.8); the rest of the first batch follows while it plays. */
    val firstBatchSize: Int = 1,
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
    /** Cards per kind on the panel: this many Recent, Rediscover, Random and Genre stations each. */
    val suggestPerKind: Int = 3,
    /** Artists fetched per chart for the panel: 1000 is one page, enough to tell "not in 3 months". */
    val suggestChartLimit: Int = 1000,
    /**
     * Recent: drawn ∝ √plays from this many of the 3-month chart's top artists. Wide and flat, so a
     * few artists on heavy rotation don't fill every panel.
     */
    val suggestRecentPool: Int = 100,
    /** Rediscover: all-time plays an artist needs to count as one the user played a lot. */
    val suggestRediscoverMinPlays: Long = 20,
    /** Random: drawn uniformly from this many of the all-time top artists. */
    val suggestRandomPool: Int = 500,
    /** The panel's picks are re-rolled when they are older than this. */
    val suggestRefreshHours: Int = 12,
    // Tag stations and the user's genres (SPEC §2 Tag)
    /** Artists a Tag station takes from tag.getTopArtists (one request). */
    val tagArtistLimit: Int = 500,
    /**
     * ρ: the tag's k-th artist (k from 1) seeds with weight k^(−ρ). Below 1 the long tail keeps real
     * airtime: at 0.5 the top 50 of 500 artists hold about a third of the total weight.
     */
    val tagRankExponent: Double = 0.5,
    /** The user's genres come from the tags of this many all-time top artists (one artist.getTopTags each). */
    val genreArtists: Int = 30,
    /** Genres offered in the picker, and nearby genres too; the Home panel's cards draw from these lists. */
    val genreCount: Int = 12,
    /** η: an artist counts towards the user's genres with plays^η, so one obsession can't set them all. */
    val genrePlaysExponent: Double = 0.5,
    /** Tags weaker than this on Last.fm's 0–100 scale (relative to the artist's top tag) are noise. */
    val genreMinTagWeight: Int = 10,
    /** A genre needs this many of the user's artists, so one artist's odd tag can't become one. */
    val genreMinArtists: Int = 2,
    /** Nearby genres: the all-time top artists whose artist.getSimilar lists find the neighbours. */
    val nearbySeedArtists: Int = 20,
    /** Nearby genres: the neighbours (unplayed, by m(n)) whose tags are read, one artist.getTopTags each. */
    val nearbyArtists: Int = 30,
    /** Common tags that aren't genres. Compared after [tagKey] folding; typing one in the picker still works. */
    val genreStoplist: Set<String> =
        setOf(
            "seen live", "favorites", "favourites", "favorite", "favourite", "my favorites", "albums i own",
            "love", "loved", "awesome", "beautiful", "amazing", "cool", "spotify", "under 2000 listeners",
            "female vocalists", "male vocalists", "female vocalist", "male vocalist", "all", "music",
        ),
    // Released filter (SPEC §2 "Released")
    /**
     * Release titles holding one of these (as whole words) are reissues, compilations, live
     * recordings or remixes: their year isn't when the music came out, or it isn't the music itself.
     */
    val releaseSkipWords: List<String> =
        listOf(
            "remaster", "remastered", "remasters", "deluxe", "anniversary", "edition", "reissue", "expanded",
            "best of", "greatest hits", "anthology", "collection", "essentials", "b sides", "rarities",
            "live at", "live in", "live from", "live on", "live session", "live sessions", "unplugged", "in concert",
            "itunes session", "spotify sessions", "spotify singles", "remix", "remixes", "remixed",
        ),
    /**
     * Artists checked against the catalogue per expansion round (strongest first; about 3 YouTube
     * requests each, then cached for [releaseCacheDays])...
     */
    val releaseChecksPerRound: Int = 120,
    /** ...unless this many have passed (per round so far): enough for spacing with room to spare. */
    val releaseEligibleTarget: Int = 40,
    /** Releases in range an artist's tracks are drawn from (one album page each), chosen at random. */
    val releasesPerArtist: Int = 3,
    /** How long an artist's catalogue and a release's track list are kept; new releases show up after this. */
    val releaseCacheDays: Int = 14,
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

    /**
     * One Last.fm tag (a genre, mostly): the tag's top artists and nothing reached through the
     * similarity graph, so the station stays on genre. The profile works as in Similar-to.
     */
    TAG,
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
    /** [StationKind.TAG] only: the tag as the user typed or chose it, e.g. "shoegaze". */
    val seedTag: String? = null,
    /** Which release years to play; [Released.ANY] plays Last.fm's top tracks as before. */
    val released: Released = Released.ANY,
) {
    init {
        require(newShare in 0.0..1.0) { "newShare must be in [0, 1]" }
        require(popularityAlpha in ALPHA_RANGE) { "popularityAlpha must be in $ALPHA_RANGE" }
        require(temperature in TEMPERATURE_RANGE) { "temperature must be in $TEMPERATURE_RANGE" }
        require(kind != StationKind.LIBRARY || newShare == 0.0) { "Library plays only artists the user has played" }
        require(kind != StationKind.SIMILAR_ARTIST || !seedArtist.isNullOrBlank()) { "Similar-to needs a seed artist" }
        require(kind != StationKind.TAG || !seedTag.isNullOrBlank()) { "A Tag station needs a tag" }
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
                StationKind.TAG -> 0.5
            }
    }
}
