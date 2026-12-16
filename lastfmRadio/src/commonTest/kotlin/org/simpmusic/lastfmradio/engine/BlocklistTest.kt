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
        val list = Blocklist().with(BlockedArtist("The Beatles"))
        assertTrue(list.blocksArtist("Beatles"))
        assertTrue(list.blocksArtist("the beatles"))
        assertTrue(list.blocks(null, "Help!", listOf("The  Beatles")))
        assertFalse(list.blocksArtist("The Beatles Tribute Band"))
    }

    @Test
    fun aBlockedArtistIsBlockedWhereFeatured() {
        val list = Blocklist().with(BlockedArtist("Pharrell Williams"))
        assertTrue(list.blocks("v1", "Get Lucky", listOf("Daft Punk & Pharrell Williams")))
        assertTrue(list.blocks("v1", "Get Lucky", listOf("Daft Punk", "Pharrell Williams")))
        assertFalse(list.blocks("v2", "Around the World", listOf("Daft Punk")))
    }

    @Test
    fun aNameIsNotBlockedByAnotherThatStartsTheSame() {
        val list = Blocklist().with(BlockedArtist("Low"))
        assertFalse(list.blocksArtist("Low Roar"))
        assertFalse(list.blocks("v1", "Low", listOf("Flo Rida")))
    }

    @Test
    fun anArtistIsBlockedByChannelIdUnderAnotherName() {
        val list = Blocklist().with(BlockedArtist("Beach House", id = "UC123"))
        assertTrue(list.blocks("v1", "Myth", listOf("BeachHouseVEVO"), listOf("UC123")))
        assertTrue(list.blocksArtist("Whatever", id = "UC123"))
        assertFalse(list.blocks("v1", "Myth", listOf("Someone"), listOf("UC999")))
    }

    @Test
    fun aSongIsBlockedUnderAnyOfItsVideos() {
        val list = Blocklist().with(spaceSong)
        assertTrue(list.blocks("ATV1", "anything", listOf("anyone")), "the same video")
        assertTrue(list.blocks("OMV9", "Space Song (Official Video)", listOf("Beach House")), "the music video")
        assertTrue(list.blocks("UGC5", "Beach House - Space Song (Official Video)", listOf("Beach House")), "artist in the title")
        assertTrue(list.blocks("LIVE", "Space Song (Live)", listOf("beach house")), "a version counts as the song")
    }

    @Test
    fun aSongDoesNotBlockTheArtistOrACover() {
        val list = Blocklist().with(spaceSong)
        assertFalse(list.blocks("v2", "Myth", listOf("Beach House")), "another song by the artist")
        assertFalse(list.blocks("v3", "Space Song", listOf("Some Cover Band")), "a cover")
        assertFalse(list.blocksArtist("Beach House"))
    }

    @Test
    fun picksAreCheckedByArtistAndTitleAndByTheirRecording() {
        val list = Blocklist().with(spaceSong)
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
    fun newestComeFirstAndBlockingAgainMovesAnEntryUp() {
        val list =
            Blocklist()
                .with(BlockedArtist("A"))
                .with(BlockedArtist("B"))
                .with(BlockedArtist("a"))
                .with(spaceSong)
                .with(spaceSong.copy(title = "Space Song!"))
        assertEquals(listOf("a", "B"), list.artists.map { it.name })
        assertEquals(listOf("Space Song!"), list.songs.map { it.title })
        assertEquals(listOf("B"), list.without(BlockedArtist("A")).artists.map { it.name })
        assertTrue(list.without(spaceSong).songs.isEmpty())
        assertTrue(list.without(BlockedArtist("a")).without(BlockedArtist("B")).without(spaceSong).isEmpty)
    }

    @Test
    fun survivesSavingAndLoading() {
        val list = Blocklist().with(BlockedArtist("Low", id = "UC1")).with(spaceSong)
        val json = Json { ignoreUnknownKeys = true }
        val back = json.decodeFromString(Blocklist.serializer(), json.encodeToString(Blocklist.serializer(), list))
        assertEquals(list, back)
        assertTrue(back.blocksArtist("low"))
        assertTrue(back.blocks("ATV1", "", emptyList()))
    }
}
