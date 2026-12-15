package org.simpmusic.lastfmradio.engine

import kotlinx.coroutines.delay
import org.simpmusic.lastfmradio.api.LastfmPeriod
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlin.time.Duration

/**
 * A made-up listener and similarity graph with Last.fm's shapes, for property tests. No real
 * listening data (CLAUDE.md: the fork is public).
 *
 * Artists sit on a ring; each one's neighbours are mostly nearby on the ring, so the graph has
 * local communities the way real co-listening does. The user's profile is drawn from one arc of the
 * ring, which leaves most of the universe "new". Listener counts are log-uniform and independent of
 * everything else, so the popularity dial has something to act on.
 */
class SyntheticLibrary(
    seed: Int = 7,
    private val universeSize: Int = 800,
    profileSize: Int = 60,
    private val neighbours: Int = 100,
    private val tracksPerArtist: Int = 50,
    /** Simulated latency per call, in virtual time under runTest. */
    private val callDelay: Duration = Duration.ZERO,
    /** Artists outside the profile that the user has played a little (see [lightlyPlayed]). */
    lightlyPlayedCount: Int = 40,
    /** How many of those appear in the all-time chart when it's read past [DEEP_CHART_START]. */
    chartedLightly: Int = 20,
) : RadioDataSource {
    private val random = Random(seed)
    private val graphSeed = seed

    fun name(index: Int) = "Artist ${index.toString().padStart(3, '0')}"

    fun title(
        artist: Int,
        rank: Int,
    ) = "Song $artist-$rank"

    private val indexByKey = (0 until universeSize).associateBy { ArtistKey.of(name(it)) }

    val listeners: LongArray = LongArray(universeSize) { 10.0.pow(random.nextDouble(3.0, 7.0)).roundToLong() }

    /** Profile artists, heaviest first. */
    val profile: List<Int> = (0 until universeSize / 3).shuffled(random).take(profileSize)

    private val overallPlays: Map<Int, Long> =
        profile.withIndex().associate { (rank, artist) -> artist to (3000.0 / (rank + 1.0).pow(0.9)).roundToLong() + 5 }

    /**
     * Artists outside the profile the user has still played a little. The first [chartedLightly] sit
     * below rank [DEEP_CHART_START] of the all-time chart, so only a deep chart request sees them; the
     * rest are further down still and known only via artist.getInfo.
     */
    val lightlyPlayed: Set<Int> =
        ((0 until universeSize).toSet() - profile.toSet()).shuffled(random).take(lightlyPlayedCount).toSet()

    private val deepChart: List<ArtistPlays> = lightlyPlayed.take(chartedLightly).map { ArtistPlays(name(it), 2) }

    /** Recent scrobbles: the top three tracks of the ten heaviest artists, some as remaster variants. */
    val recent: List<TrackRef> =
        profile.take(10).flatMap { artist ->
            (0 until 3).map { rank ->
                val suffix = if (rank == 0) " (Remastered 2011)" else ""
                TrackRef(name(artist), title(artist, rank) + suffix)
            }
        }

    val loved: List<TrackRef> = profile.take(20).flatMap { a -> listOf(5, 9).map { TrackRef(name(a), title(a, it)) } }

    val calls = mutableMapOf<String, Int>()

    fun isKnown(artist: ArtistKey): Boolean {
        val index = indexByKey[artist] ?: return false
        return index in overallPlays || index in lightlyPlayed
    }

    fun listenersOf(artist: ArtistKey): Long? = indexByKey[artist]?.let { listeners[it] }

    fun similarOf(index: Int): List<SimilarArtist> {
        val r = Random(graphSeed * 100_003 + index)
        val chosen = LinkedHashSet<Int>()
        while (chosen.size < neighbours) {
            val other =
                if (r.nextDouble() < 0.7) {
                    (index + r.nextInt(-60, 61)).mod(universeSize)
                } else {
                    r.nextInt(universeSize)
                }
            if (other != index) chosen += other
        }
        return chosen.mapIndexed { j, other -> SimilarArtist(name(other), exp(-j / 25.0).coerceAtLeast(0.02)) }
    }

    private suspend fun record(method: String) {
        calls[method] = (calls[method] ?: 0) + 1
        if (callDelay.isPositive()) delay(callDelay)
    }

    private fun indexOf(artist: String) = indexByKey[ArtistKey.of(artist)]

    override suspend fun topArtists(
        period: LastfmPeriod,
        limit: Int,
    ): List<ArtistPlays> {
        record("topArtists")
        val (share, divisor) =
            when (period) {
                LastfmPeriod.WEEK -> 15 to 50.0
                LastfmPeriod.MONTH -> 30 to 12.0
                LastfmPeriod.HALF_YEAR -> 50 to 2.0
                else -> profile.size to 1.0
            }
        val top =
            profile
                .take(share)
                .map { ArtistPlays(name(it), (overallPlays.getValue(it) / divisor).roundToLong().coerceAtLeast(1)) }
                .sortedByDescending { it.plays }
        // Ranks between the profile and DEEP_CHART_START belong to artists outside this universe.
        val deep = if (period == LastfmPeriod.OVERALL && limit > DEEP_CHART_START) deepChart.take(limit - DEEP_CHART_START) else emptyList()
        return (top + deep).take(limit)
    }

    /** Page 1 is the all-time chart at [pageSize]; every lightly played artist not on it is on page 2. */
    override suspend fun libraryArtists(
        pageSize: Int,
        maxPages: Int,
    ): List<ArtistPlays> {
        val first = topArtists(LastfmPeriod.OVERALL, pageSize)
        if (maxPages < 2) return first
        record("topArtists")
        val listed = first.mapTo(HashSet()) { it.name }
        return first + lightlyPlayed.map(::name).filter { it !in listed }.map { ArtistPlays(it, 1) }
    }

    override suspend fun topTracks(limit: Int): List<TrackPlays> {
        record("topTracks")
        // The user's plays concentrate on each artist's first few tracks.
        return profile
            .flatMap { a -> (0 until 8).map { r -> TrackPlays(name(a), title(a, r), overallPlays.getValue(a) / (r + 2)) } }
            .sortedByDescending { it.plays }
            .take(limit)
    }

    override suspend fun recentTracks(
        sinceEpochSeconds: Long,
        maxPages: Int,
    ): List<TrackRef> {
        record("recentTracks")
        return recent
    }

    override suspend fun lovedTracks(limit: Int): List<TrackRef> {
        record("lovedTracks")
        return loved.take(limit)
    }

    override suspend fun similarArtists(
        artist: String,
        limit: Int,
    ): List<SimilarArtist>? {
        record("similarArtists")
        return indexOf(artist)?.let { similarOf(it).take(limit) }
    }

    override suspend fun artistTopTracks(
        artist: String,
        limit: Int,
    ): List<CatalogTrack>? {
        record("artistTopTracks")
        val index = indexOf(artist) ?: return null
        return (0 until minOf(limit, tracksPerArtist)).map { CatalogTrack(name(index), title(index, it), 180 + it) }
    }

    override suspend fun artistStats(artist: String): ArtistStats? {
        record("artistStats")
        val index = indexOf(artist) ?: return null
        val userPlays = overallPlays[index] ?: if (index in lightlyPlayed) 2L else 0L
        return ArtistStats(listeners[index], userPlays)
    }

    /** Genres are arcs of [TAG_SPAN] artists: "tag 0" is artists 0–99, "tag 1" 100–199, and so on. */
    fun tagName(k: Int) = "tag $k"

    fun tagOf(index: Int) = index / TAG_SPAN

    private val tagCount = (universeSize + TAG_SPAN - 1) / TAG_SPAN

    override suspend fun tagTopArtists(
        tag: String,
        limit: Int,
    ): List<String>? {
        record("tagTopArtists")
        val k = (0 until tagCount).firstOrNull { tagName(it).equals(tag.trim(), ignoreCase = true) } ?: return emptyList()
        return (k * TAG_SPAN until minOf((k + 1) * TAG_SPAN, universeSize))
            .sortedByDescending { listeners[it] }
            .take(limit)
            .map(::name)
    }

    /** Own genre 100, the junk tag every artist carries 60, the next arc's genre 30. */
    override suspend fun artistTopTags(artist: String): List<TagWeight>? {
        record("artistTopTags")
        val k = tagOf(indexOf(artist) ?: return null)
        return listOf(
            TagWeight(tagName(k), 100),
            TagWeight(JUNK_TAG, 60),
            TagWeight(tagName((k + 1) % tagCount), 30),
        )
    }

    companion object {
        const val TAG_SPAN = 100
        const val JUNK_TAG = "seen live"

        /** The all-time chart rank where the lightly played artists start (the session's charts read 200). */
        const val DEEP_CHART_START = 200
    }
}
