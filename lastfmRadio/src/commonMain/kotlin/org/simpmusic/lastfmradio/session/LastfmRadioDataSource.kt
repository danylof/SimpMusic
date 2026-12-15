package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.simpmusic.lastfmradio.api.LastfmPeriod
import org.simpmusic.lastfmradio.api.LastfmReadClient
import org.simpmusic.lastfmradio.api.getOrNull
import org.simpmusic.lastfmradio.engine.ArtistPlays
import org.simpmusic.lastfmradio.engine.ArtistStats
import org.simpmusic.lastfmradio.engine.CatalogTrack
import org.simpmusic.lastfmradio.engine.RadioDataSource
import org.simpmusic.lastfmradio.engine.SimilarArtist
import org.simpmusic.lastfmradio.engine.TagWeight
import org.simpmusic.lastfmradio.engine.TrackPlays
import org.simpmusic.lastfmradio.engine.TrackRef

private const val RECENT_PAGE_SIZE = 200
private const val SECONDS_PER_HOUR = 3_600L

/**
 * The engine's view of Last.fm for one [user]. Every call goes through [LastfmReadClient], so the
 * shared rate limiter, cache, User-Agent and error-body checks apply (CLAUDE.md "API etiquette").
 */
class LastfmRadioDataSource(
    private val client: LastfmReadClient,
    private val user: String,
) : RadioDataSource {
    override suspend fun topArtists(
        period: LastfmPeriod,
        limit: Int,
    ): List<ArtistPlays>? =
        client
            .userTopArtists(user, period, limit)
            .getOrNull()
            ?.items
            ?.map { ArtistPlays(it.name, it.playcount ?: 0L) }

    override suspend fun libraryArtists(
        pageSize: Int,
        maxPages: Int,
    ): List<ArtistPlays>? {
        // Page 1 is the same request as topArtists(OVERALL, pageSize), so it's usually cached.
        val first = client.userTopArtists(user, LastfmPeriod.OVERALL, pageSize).getOrNull() ?: return null
        val rest =
            coroutineScope {
                (2..minOf(first.totalPages, maxPages)).map { page ->
                    async { client.userTopArtists(user, LastfmPeriod.OVERALL, pageSize, page).getOrNull()?.items.orEmpty() }
                }.awaitAll()
            }
        return (first.items + rest.flatten()).map { ArtistPlays(it.name, it.playcount ?: 0L) }
    }

    override suspend fun topTracks(limit: Int): List<TrackPlays>? =
        client
            .userTopTracks(user, LastfmPeriod.OVERALL, limit)
            .getOrNull()
            ?.items
            ?.map { TrackPlays(it.artist.name, it.name, it.playcount ?: 0L) }

    override suspend fun recentTracks(
        sinceEpochSeconds: Long,
        maxPages: Int,
    ): List<TrackRef>? {
        // `from` is part of the cache key: rounding down to the hour lets the 5-minute cache hit.
        val from = sinceEpochSeconds - sinceEpochSeconds.mod(SECONDS_PER_HOUR)
        val tracks = mutableListOf<TrackRef>()
        for (page in 1..maxPages) {
            val result =
                client.userRecentTracks(user, from, RECENT_PAGE_SIZE, page).getOrNull()
                    ?: return if (page == 1) null else tracks
            result.items.mapTo(tracks) { TrackRef(it.artist.name, it.name) }
            if (page >= result.totalPages) break
        }
        return tracks
    }

    override suspend fun lovedTracks(limit: Int): List<TrackRef>? =
        client
            .userLovedTracks(user, limit)
            .getOrNull()
            ?.items
            ?.map { TrackRef(it.artist.name, it.name) }

    override suspend fun similarArtists(
        artist: String,
        limit: Int,
    ): List<SimilarArtist>? =
        client
            .artistSimilar(artist, limit)
            .getOrNull()
            ?.map { SimilarArtist(it.name, it.match?.toDouble() ?: 0.0) }

    override suspend fun artistTopTracks(
        artist: String,
        limit: Int,
    ): List<CatalogTrack>? =
        client
            .artistTopTracks(artist, limit)
            .getOrNull()
            ?.filter { it.name.isNotBlank() }
            ?.map { CatalogTrack(it.artist.name, it.name, it.durationSeconds) }

    override suspend fun artistStats(artist: String): ArtistStats? =
        client
            .artistInfo(artist, username = user)
            .getOrNull()
            ?.let { ArtistStats(listeners = it.listeners, userPlays = it.userplaycount) }

    override suspend fun tagTopArtists(
        tag: String,
        limit: Int,
    ): List<String>? =
        client
            .tagTopArtists(tag, limit)
            .getOrNull()
            ?.items
            ?.map { it.name }
            ?.filter { it.isNotBlank() }

    override suspend fun artistTopTags(artist: String): List<TagWeight>? =
        client
            .artistTopTags(artist)
            .getOrNull()
            ?.filter { it.name.isNotBlank() }
            ?.map { TagWeight(it.name, it.count ?: 0) }
}
