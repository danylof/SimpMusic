package org.simpmusic.lastfmradio.match

import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.api.ResponseCache
import org.simpmusic.lastfmradio.engine.CatalogArtist
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.Release
import org.simpmusic.lastfmradio.engine.ReleaseCatalog
import org.simpmusic.lastfmradio.engine.ReleaseKind
import org.simpmusic.lastfmradio.engine.ReleaseTracks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CachingReleaseCatalogTest {
    private val tuning = RadioTuning()
    private val album = Release("MPREb_1", "Album", 2025, ReleaseKind.ALBUM)
    private val low = CatalogArtist("UC1", "Low", listOf("Words"), listOf(album))

    private class Fake : ReleaseCatalog {
        var artists: List<CatalogArtist>? = null
        var tracks: ReleaseTracks? = null
        val calls = mutableListOf<String>()

        override suspend fun artists(name: String): List<CatalogArtist>? = artists.also { calls += "artists $name" }

        override suspend fun tracks(release: Release): ReleaseTracks? = tracks.also { calls += "tracks ${release.id}" }
    }

    @Test
    fun answersAreKeptFailuresAreNot() =
        runTest {
            var now = 0L
            val inner = Fake()
            val catalog = CachingReleaseCatalog(inner, ResponseCache(directory = null, clock = { now }), tuning, WallClock { now })

            assertNull(catalog.artists("Low")) // failed: asked again next time
            inner.artists = listOf(low)
            assertEquals(listOf(low), catalog.artists("Low"))
            inner.artists = null
            assertEquals(listOf(low), catalog.artists("LOW")) // same artist key, from the cache
            assertEquals(2, inner.calls.size)

            inner.artists = emptyList()
            assertEquals(emptyList(), catalog.artists("Nobody"))
            assertEquals(emptyList(), catalog.artists("Nobody")) // "not found" is an answer too
            assertEquals(3, inner.calls.size)

            inner.tracks = ReleaseTracks(listOf("Low"), listOf(MatchCandidate("v", "Song", listOf("Low"))))
            assertEquals("v", catalog.tracks(album)?.tracks?.single()?.videoId)
            inner.tracks = null
            assertEquals("v", catalog.tracks(album)?.tracks?.single()?.videoId)
            assertEquals(4, inner.calls.size)

            now += tuning.releaseCacheDays * 24L * 60 * 60 * 1000
            inner.artists = emptyList()
            assertEquals(emptyList(), catalog.artists("Low")) // expired: asked again
            assertEquals(5, inner.calls.size)
        }
}
