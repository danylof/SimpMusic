package com.maxrave.simpmusic.recognition

import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.simpmusic.recognition.RecognisedPlaylist.SaveResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// LFM-RADIO: fork feature (SPEC §8.6).
class RecognisedPlaylistTest {
    @Test
    fun picksTheSameRecordingAndRejectsOtherVersionsAndCovers() {
        val wanted = track("a", "Around the World", "Daft Punk")
        val candidates =
            listOf(
                track("live", "Around the World (Live)", "Daft Punk"),
                track("cover", "Around the World", "Someone Else"),
                wanted,
            )
        assertEquals(wanted, pickRecognisedMatch("Around the World", listOf("Daft Punk"), candidates))
        assertNull(pickRecognisedMatch("Around the World", listOf("Daft Punk"), candidates.take(2)))
    }

    @Test
    fun splitsCreditsButKeepsTheWholeName() {
        assertEquals(
            listOf("Daft Punk feat. Pharrell Williams & Nile Rodgers", "Daft Punk", "Pharrell Williams", "Nile Rodgers"),
            recognisedArtists("Daft Punk feat. Pharrell Williams & Nile Rodgers"),
        )
        assertEquals(listOf("Earth, Wind & Fire", "Earth", "Wind", "Fire"), recognisedArtists("Earth, Wind & Fire"))
        assertEquals(emptyList(), recognisedArtists("  "))
    }

    @Test
    fun firstSaveCreatesThePlaylistAndASecondSaveDoesNotDuplicate() =
        runBlocking {
            val store = FakeStore()
            val playlist = recognised(FakeCatalog(songs = listOf(track("v1", "Get Lucky", "Daft Punk"))), store)
            assertEquals(SaveResult.SAVED, playlist.save("Get Lucky", "Daft Punk feat. Pharrell Williams"))
            assertEquals(SaveResult.ALREADY_SAVED, playlist.save("Get Lucky", "Daft Punk feat. Pharrell Williams"))
            assertEquals(1, store.created)
            assertEquals(listOf("v1"), store.playlist?.tracks)
        }

    @Test
    fun fallsBackToVideosOnlyWhenNoSongMatches() =
        runBlocking {
            val store = FakeStore()
            val catalog =
                FakeCatalog(
                    songs = listOf(track("wrong", "Something Else", "Daft Punk")),
                    videos = listOf(track("vid", "Get Lucky (Official Video)", "Daft Punk")),
                )
            assertEquals(SaveResult.SAVED, recognised(catalog, store).save("Get Lucky", "Daft Punk"))
            assertEquals(listOf("vid"), store.playlist?.tracks)
        }

    @Test
    fun noSafeMatchSavesNothingAndCreatesNoPlaylist() =
        runBlocking {
            val store = FakeStore()
            val catalog = FakeCatalog(songs = listOf(track("x", "Get Lucky", "A Cover Band")), videos = emptyList())
            assertEquals(SaveResult.NOT_FOUND, recognised(catalog, store).save("Get Lucky", "Daft Punk"))
            assertEquals(0, store.created)
        }

    @Test
    fun aFailedSearchIsReportedAndSavesNothing() =
        runBlocking {
            val store = FakeStore()
            assertEquals(SaveResult.FAILED, recognised(FakeCatalog(songs = null), store).save("Get Lucky", "Daft Punk"))
            assertEquals(0, store.created)
        }

    @Test
    fun aDeletedPlaylistIsCreatedAgain() =
        runBlocking {
            val store = FakeStore()
            val playlist = recognised(FakeCatalog(songs = listOf(track("v1", "Get Lucky", "Daft Punk"))), store)
            playlist.save("Get Lucky", "Daft Punk")
            store.playlist = null
            assertEquals(SaveResult.SAVED, playlist.save("Get Lucky", "Daft Punk"))
            assertEquals(2, store.created)
        }

    @Test
    fun concurrentSavesOfOneSongAddItOnce() =
        runBlocking {
            val store = FakeStore()
            val playlist = recognised(FakeCatalog(songs = listOf(track("v1", "Get Lucky", "Daft Punk"))), store)
            val results = List(5) { playlist.saveAsync("Get Lucky", "Daft Punk") }.awaitAll()
            assertEquals(1, results.count { it == SaveResult.SAVED })
            assertTrue(results.all { it == SaveResult.SAVED || it == SaveResult.ALREADY_SAVED })
            assertEquals(listOf("v1"), store.playlist?.tracks)
            assertEquals(1, store.created)
        }

    private fun recognised(
        catalog: RecognisedCatalog,
        store: RecognisedStore,
    ) = RecognisedPlaylist(catalog, store, CoroutineScope(Dispatchers.Default))

    private class FakeCatalog(
        val songs: List<Track>?,
        val videos: List<Track>? = emptyList(),
    ) : RecognisedCatalog {
        override suspend fun songs(query: String) = songs

        override suspend fun videos(query: String) = videos
    }

    private class FakeStore : RecognisedStore {
        var playlist: LocalPlaylistEntity? = null
        var created = 0

        override suspend fun existing() = playlist

        override suspend fun create(): LocalPlaylistEntity {
            created++
            return LocalPlaylistEntity(id = created.toLong(), title = "Recognised", tracks = emptyList()).also { playlist = it }
        }

        override suspend fun add(
            playlist: LocalPlaylistEntity,
            track: Track,
        ): Boolean {
            this.playlist = playlist.copy(tracks = playlist.tracks.orEmpty() + track.videoId)
            return true
        }
    }

    private fun track(
        videoId: String,
        title: String,
        artist: String,
    ) = Track(
        album = null,
        artists = listOf(Artist(id = null, name = artist)),
        duration = null,
        durationSeconds = null,
        isAvailable = true,
        isExplicit = false,
        likeStatus = null,
        thumbnails = null,
        title = title,
        videoId = videoId,
        videoType = null,
        category = null,
        feedbackTokens = null,
        resultType = null,
    )
}
