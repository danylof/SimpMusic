package org.simpmusic.lastfmradio.api

import kotlinx.serialization.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Last.fm's JSON quirks, each one a way a naive schema would throw or silently mis-read: a list
 * that arrives as a single object, numbers as strings, the artist name under "#text", placeholder
 * text where an empty list should be.
 */
class LastfmJsonTest {
    private inline fun <reified T> decode(json: String): T = LastfmJson.decodeFromString(serializer<T>(), json)

    @Test
    fun `a single similar artist arrives as an object and still reads as a list`() {
        val artists = decode<SimilarArtistsResponse>(SampleResponses.SIMILAR_SINGLE).similarartists.artist
        assertEquals(listOf("Sonny & Cher"), artists.map { it.name })
        assertEquals(1f, artists.single().match)
    }

    @Test
    fun `numbers read from strings or numbers, and garbage reads as null rather than zero`() {
        val artists = decode<SimilarArtistsResponse>(SampleResponses.SIMILAR_MIXED_NUMBERS).similarartists.artist
        assertEquals(listOf(0.85f, 0.42f, null), artists.map { it.match })
    }

    @Test
    fun `artist top tags read as a list, whether Last-fm sends several or one`() {
        val tags = decode<TopTagsResponse>(SampleResponses.ARTIST_TOP_TAGS).toptags.tag
        assertEquals(listOf(LfmTag("dubstep", 100), LfmTag("electronic", 61), LfmTag("seen live", 0)), tags)
        val single = decode<TopTagsResponse>(SampleResponses.ARTIST_TOP_TAGS_SINGLE).toptags.tag
        assertEquals(listOf(LfmTag("ambient", 100)), single)
    }

    @Test
    fun `user top artists keep the user's play counts, ranks and paging`() {
        val page = decode<TopArtistsResponse>(SampleResponses.USER_TOP_ARTISTS).topartists.toPage()
        assertEquals(listOf("Boards of Canada", "Burial"), page.items.map { it.name })
        assertEquals(listOf(1520L, 987L), page.items.map { it.playcount })
        assertEquals(listOf(1, 2), page.items.map { it.rank })
        assertEquals(LfmPage(page.items, page = 1, totalPages = 12, total = 24), page)
    }

    @Test
    fun `recent tracks mark the track playing now and read scrobble times in seconds`() {
        val (playing, scrobbled) = decode<RecentTracksResponse>(SampleResponses.RECENT_TRACKS_EXTENDED).recenttracks.track
        assertTrue(playing.isNowPlaying)
        assertNull(playing.date)
        assertEquals(false, playing.loved)
        assertEquals("Burial", playing.artist.name)

        assertFalse(scrobbled.isNowPlaying)
        assertEquals(1_700_000_000L, scrobbled.date)
        assertEquals(true, scrobbled.loved)
        assertEquals("Four Tet", scrobbled.artist.name)
    }

    @Test
    fun `without extended, the artist name sits under #text and one track is a bare object`() {
        val track = decode<RecentTracksResponse>(SampleResponses.RECENT_TRACKS_PLAIN_SINGLE).recenttracks.track.single()
        assertEquals("Burial", track.artist.name)
        assertEquals("Archangel", track.name)
        assertNull(track.loved)
    }

    @Test
    fun `an empty list and a placeholder where the list should be both read as empty`() {
        assertEquals(emptyList(), decode<SimilarArtistsResponse>(SampleResponses.SIMILAR_EMPTY).similarartists.artist)

        val page = decode<TopTracksResponse>(SampleResponses.TOP_TRACKS_PLACEHOLDER).toptracks.toPage()
        assertEquals(emptyList(), page.items)
        assertEquals(0, page.total)
    }

    @Test
    fun `user top tracks carry durations, and zero means unknown`() {
        val tracks = decode<TopTracksResponse>(SampleResponses.USER_TOP_TRACKS).toptracks.track
        assertEquals(listOf(151, null), tracks.map { it.durationSeconds })
        assertEquals(listOf(57L, 12L), tracks.map { it.playcount })
    }

    @Test
    fun `artist top tracks carry global counts and ranks`() {
        val tracks = decode<TopTracksResponse>(SampleResponses.ARTIST_TOP_TRACKS).toptracks.track
        assertEquals(listOf(9_876_543L, 3_456_789L), tracks.map { it.playcount })
        assertEquals(listOf(876_543L, 456_789L), tracks.map { it.listeners })
        assertEquals(listOf(1, 2), tracks.map { it.rank })
    }

    @Test
    fun `artist info lifts the nested stats onto the artist`() {
        val artist = decode<ArtistInfoResponse>(SampleResponses.ARTIST_INFO).toArtist()
        assertEquals("Burial", artist.name)
        assertEquals(1_234_567L, artist.listeners)
        assertEquals(98_765_432L, artist.playcount)
        assertEquals(321L, artist.userplaycount)
    }

    @Test
    fun `loved tracks carry the time they were loved`() {
        val track = decode<LovedTracksResponse>(SampleResponses.LOVED_TRACKS).lovedtracks.track.single()
        assertEquals(1_690_000_000L, track.date)
        assertEquals("Burial", track.artist.name)
    }
}
