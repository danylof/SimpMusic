package org.simpmusic.lastfmradio.engine

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlocklistTest {
    private val spaceSong = BlockedSong(videoId = "ATV1", title = "Space Song", artists = listOf("Beach House"))

    @Test
    fun anArtistIsBlockedByNameTheWayTheMatcherComparesNames() {
        val list = Blocklist(artists = listOf(BlockedArtist("The Beatles")))
        assertTrue(list.blocksArtist("Beatles"))
        assertTrue(list.blocksArtist("the beatles"))
        assertTrue(list.blocks(null, "Help!", listOf("The  Beatles")))
        assertFalse(list.blocksArtist("The Beatles Tribute Band"))
    }

    @Test
    fun aBlockedArtistIsBlockedWhereFeatured() {
        val list = Blocklist(artists = listOf(BlockedArtist("Pharrell Williams")))
        assertTrue(list.blocks("v1", "Get Lucky", listOf("Daft Punk & Pharrell Williams")))
        assertTrue(list.blocks("v1", "Get Lucky", listOf("Daft Punk", "Pharrell Williams")))
        assertFalse(list.blocks("v2", "Around the World", listOf("Daft Punk")))
    }

    @Test
    fun aNameIsNotBlockedByAnotherThatStartsTheSame() {
        val list = Blocklist(artists = listOf(BlockedArtist("Low")))
        assertFalse(list.blocksArtist("Low Roar"))
        assertFalse(list.blocks("v1", "Low", listOf("Flo Rida")))
    }

    @Test
    fun anArtistIsBlockedByChannelIdUnderAnotherName() {
        val list = Blocklist(artists = listOf(BlockedArtist("Beach House", id = "UC123")))
        assertTrue(list.blocks("v1", "Myth", listOf("BeachHouseVEVO"), listOf("UC123")))
        assertTrue(list.blocksArtist("Whatever", id = "UC123"))
        assertFalse(list.blocks("v1", "Myth", listOf("Someone"), listOf("UC999")))
    }

    @Test
    fun aSongIsBlockedUnderAnyOfItsVideos() {
        val list = Blocklist(songs = listOf(spaceSong))
        assertTrue(list.blocks("ATV1", "anything", listOf("anyone")), "the same video")
        assertTrue(list.blocks("OMV9", "Space Song (Official Video)", listOf("Beach House")), "the music video")
        assertTrue(list.blocks("UGC5", "Beach House - Space Song (Official Video)", listOf("Beach House")), "artist in the title")
        assertTrue(list.blocks("LIVE", "Space Song (Live)", listOf("beach house")), "a version counts as the song")
    }

    @Test
    fun aSongDoesNotBlockTheArtistOrACover() {
        val list = Blocklist(songs = listOf(spaceSong))
        assertFalse(list.blocks("v2", "Myth", listOf("Beach House")), "another song by the artist")
        assertFalse(list.blocks("v3", "Space Song", listOf("Some Cover Band")), "a cover")
        assertFalse(list.blocksArtist("Beach House"))
    }

    @Test
    fun picksAreCheckedByArtistAndTitleAndByTheirRecording() {
        val list = Blocklist(songs = listOf(spaceSong))
        val pick =
            RadioPick(
                artist = "Beach House",
                title = "Space Song",
                durationSeconds = 320,
                artistKey = ArtistKey.of("Beach House"),
                trackKey = TrackKey.of("Beach House", "Space Song"),
                familiarity = Familiarity.KNOWN,
                score = 1.0,
                listeners = null,
            )
        assertTrue(list.blocks(pick))
        assertFalse(list.blocks(pick.copy(title = "Myth", trackKey = TrackKey.of("Beach House", "Myth"))))
    }

    @Test
    fun aNameWithACommaOrAndIsOneArtist() {
        val list = Blocklist(artists = listOf(BlockedArtist("Tyler, The Creator"), BlockedArtist("Earth, Wind & Fire")))
        assertTrue(list.blocksArtist("Tyler, The Creator"))
        assertTrue(list.blocksArtist("Earth, Wind & Fire"))
        assertFalse(list.blocksArtist("Tyler"))
        assertFalse(list.blocksArtist("Fire"))
    }

    @Test
    fun aSongSavedWithItsArtistsInOneStringIsStillFound() {
        val list = Blocklist(songs = listOf(BlockedSong("v1", "Get Lucky", listOf("Daft Punk, Pharrell Williams"))))
        assertTrue(list.blocks(null, "Get Lucky", listOf("Daft Punk")))
        assertTrue(list.blocks("v2", "Get Lucky (Official Audio)", listOf("Daft Punk", "Pharrell Williams")))
        assertFalse(list.blocks(null, "Get Lucky", listOf("Some Cover Band")))
    }

    @Test
    fun survivesSavingAndLoading() {
        val list = Blocklist(artists = listOf(BlockedArtist("Low", id = "UC1")), songs = listOf(spaceSong))
        val json = Json { ignoreUnknownKeys = true }
        val back = json.decodeFromString(Blocklist.serializer(), json.encodeToString(Blocklist.serializer(), list))
        assertEquals(list, back)
        assertTrue(back.blocksArtist("low"))
        assertTrue(back.blocks("ATV1", "", emptyList()))
    }
}
