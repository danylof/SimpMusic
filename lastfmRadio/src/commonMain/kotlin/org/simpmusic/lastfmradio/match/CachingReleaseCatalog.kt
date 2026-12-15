package org.simpmusic.lastfmradio.match

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.api.ResponseCache
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.CatalogArtist
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.Release
import org.simpmusic.lastfmradio.engine.ReleaseCatalog
import org.simpmusic.lastfmradio.engine.ReleaseTracks

/**
 * [catalog] with its answers kept for [RadioTuning.releaseCacheDays]: an artist's page costs a few
 * catalogue requests, and a station checks hundreds of artists. A failed lookup (null) isn't kept;
 * an empty answer ("no such artist") is.
 *
 * [cache] must be its own instance on its own directory, as for [CachingTrackMatcher].
 */
class CachingReleaseCatalog(
    private val catalog: ReleaseCatalog,
    private val cache: ResponseCache,
    private val tuning: RadioTuning = RadioTuning(),
    private val clock: WallClock = WallClock.System,
) : ReleaseCatalog {
    override suspend fun artists(name: String): List<CatalogArtist>? =
        cached("artists|${ArtistKey.of(name).value}", ARTISTS) { catalog.artists(name) }

    override suspend fun tracks(release: Release): ReleaseTracks? =
        cached("tracks|${release.id}", TRACKS) { catalog.tracks(release) }

    private suspend fun <T> cached(
        key: String,
        serializer: KSerializer<T>,
        fetch: suspend () -> T?,
    ): T? {
        val ttl = tuning.releaseCacheDays * DAY_MILLIS
        cache.get(key)?.takeIf { clock.nowMillis() - it.storedAtMillis < ttl }?.let { hit ->
            runCatching { return json.decodeFromString(serializer, hit.body) }
        }
        val fresh = fetch() ?: return null
        cache.put(key, json.encodeToString(serializer, fresh))
        return fresh
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val ARTISTS = ListSerializer(CatalogArtist.serializer())
        val TRACKS = ReleaseTracks.serializer()
    }
}
