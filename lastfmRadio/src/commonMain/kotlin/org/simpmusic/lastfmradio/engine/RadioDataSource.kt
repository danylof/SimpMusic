package org.simpmusic.lastfmradio.engine

import org.simpmusic.lastfmradio.api.LastfmPeriod
import org.simpmusic.lastfmradio.match.MatchCandidate

/**
 * What the engine reads from Last.fm, bound to one user. Production goes through
 * `LastfmRadioDataSource` (rate limiter + cache); tests use a synthetic graph.
 *
 * Every method returns null when the data is unavailable (network, API error, nothing cached).
 * An empty list is a real, empty answer.
 */
interface RadioDataSource {
    /** The user's top artists for one chart period, with the user's plays in that period. */
    suspend fun topArtists(
        period: LastfmPeriod,
        limit: Int,
    ): List<ArtistPlays>?

    /**
     * Every artist the user has scrobbled, with all-time plays: the all-time chart read [pageSize]
     * per request, at most [maxPages] requests. For telling known artists from new (§4.4). Null if
     * the first page failed; a later page that fails is left out.
     */
    suspend fun libraryArtists(
        pageSize: Int,
        maxPages: Int,
    ): List<ArtistPlays>?

    /** The user's all-time top tracks with play counts (Library's deep-cut weighting). */
    suspend fun topTracks(limit: Int): List<TrackPlays>?

    /** Everything scrobbled since [sinceEpochSeconds], newest first, at most [maxPages] pages. */
    suspend fun recentTracks(
        sinceEpochSeconds: Long,
        maxPages: Int,
    ): List<TrackRef>?

    suspend fun lovedTracks(limit: Int): List<TrackRef>?

    /** `artist.getSimilar`: neighbours with match ∈ [0, 1]. */
    suspend fun similarArtists(
        artist: String,
        limit: Int,
    ): List<SimilarArtist>?

    /** `artist.getTopTracks`, most popular first. */
    suspend fun artistTopTracks(
        artist: String,
        limit: Int,
    ): List<CatalogTrack>?

    /** Global listeners and the user's own plays of [artist]. */
    suspend fun artistStats(artist: String): ArtistStats?

    /** `tag.getTopArtists`: the artists most tagged [tag], strongest first (Tag station, SPEC §2). */
    suspend fun tagTopArtists(
        tag: String,
        limit: Int,
    ): List<String>?

    /** `artist.getTopTags`, strongest first, weights 0–100 relative to the top tag. */
    suspend fun artistTopTags(artist: String): List<TagWeight>?
}

data class TagWeight(
    val name: String,
    val weight: Int,
)

data class ArtistPlays(
    val name: String,
    val plays: Long,
)

data class TrackPlays(
    val artist: String,
    val title: String,
    val plays: Long,
)

data class TrackRef(
    val artist: String,
    val title: String,
)

data class SimilarArtist(
    val name: String,
    val match: Double,
)

data class CatalogTrack(
    val artist: String,
    val title: String,
    /** Seconds; null when Last.fm doesn't know. The matcher uses it (SPEC §3.3 rule 5). */
    val durationSeconds: Int? = null,
    /** Set when the track comes from the catalogue itself (Released filter): playable without matching. */
    val match: MatchCandidate? = null,
)

data class ArtistStats(
    val listeners: Long?,
    /** The user's scrobbles of this artist; null when Last.fm didn't say. */
    val userPlays: Long?,
)
