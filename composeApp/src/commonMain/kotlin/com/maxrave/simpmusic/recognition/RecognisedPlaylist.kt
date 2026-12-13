package com.maxrave.simpmusic.recognition

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.LocalResource
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.domain.utils.trackMatchScore
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.lfm_recognised_already
import simpmusic.composeapp.generated.resources.lfm_recognised_failed
import simpmusic.composeapp.generated.resources.lfm_recognised_not_found
import simpmusic.composeapp.generated.resources.lfm_recognised_playlist
import simpmusic.composeapp.generated.resources.lfm_recognised_saved
import simpmusic.composeapp.generated.resources.lfm_recognised_saving

// LFM-RADIO: fork feature (SPEC §8.6), not part of upstream's song recognition.

/**
 * Keeps every song the recognition sheet names in one local playlist, "Recognised".
 *
 * The song is saved only if a YouTube Music result passes [trackMatchScore], the rule upstream's
 * import and lyrics lookups use: same version, close title, a shared artist. If none passes, nothing
 * is saved, because a wrong song in the list is worse than a missing one.
 *
 * Saves run in [scope] rather than in the sheet's composition. Otherwise, closing the sheet or tapping
 * Find would cancel a save halfway. [mutex] serialises saves, so two quick recognitions can neither
 * create the playlist twice nor add the same song twice.
 */
class RecognisedPlaylist internal constructor(
    private val catalog: RecognisedCatalog,
    private val store: RecognisedStore,
    private val scope: CoroutineScope,
) {
    constructor(
        searchRepository: SearchRepository,
        localPlaylistRepository: LocalPlaylistRepository,
        dataStoreManager: DataStoreManager,
    ) : this(
        RepositoryCatalog(searchRepository),
        RepositoryStore(localPlaylistRepository, dataStoreManager),
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    enum class SaveResult { SAVED, ALREADY_SAVED, NOT_FOUND, FAILED }

    private val mutex = Mutex()

    /** Starts saving [title] by [artist]. Cancelling the caller's await does not cancel the save. */
    fun saveAsync(
        title: String,
        artist: String,
    ): Deferred<SaveResult> = scope.async { save(title, artist) }

    internal suspend fun save(
        title: String,
        artist: String,
    ): SaveResult =
        mutex.withLock {
            try {
                val track =
                    when (val found = find(title, recognisedArtists(artist), "$title $artist".trim())) {
                        Found.Failed -> return@withLock SaveResult.FAILED
                        Found.None -> return@withLock SaveResult.NOT_FOUND.also { Logger.i(TAG, "Recognised: no safe match, not saved") }
                        is Found.Match -> found.track
                    }
                val playlist = store.existing() ?: store.create() ?: return@withLock SaveResult.FAILED
                when {
                    track.videoId in playlist.tracks.orEmpty() -> SaveResult.ALREADY_SAVED
                    store.add(playlist, track) -> SaveResult.SAVED
                    else -> SaveResult.FAILED
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Recognised: save failed", e)
                SaveResult.FAILED
            }
        }

    /** Songs first, then videos, as upstream's link import does: some recordings exist only as a video. */
    private suspend fun find(
        title: String,
        artists: List<String>,
        query: String,
    ): Found {
        val songs = catalog.songs(query) ?: return Found.Failed
        pickRecognisedMatch(title, artists, songs)?.let { return Found.Match(it) }
        val videos = catalog.videos(query) ?: return Found.Failed
        return pickRecognisedMatch(title, artists, videos)?.let { Found.Match(it) } ?: Found.None
    }

    private sealed interface Found {
        data class Match(
            val track: Track,
        ) : Found

        data object None : Found

        data object Failed : Found
    }

    private companion object {
        const val TAG = "LfmRadio"
    }
}

/** One line under the recognised song; null means the save is still running. */
@Composable
fun RecognisedStatus(
    result: RecognisedPlaylist.SaveResult?,
    color: Color,
) {
    val text =
        when (result) {
            null -> Res.string.lfm_recognised_saving
            RecognisedPlaylist.SaveResult.SAVED -> Res.string.lfm_recognised_saved
            RecognisedPlaylist.SaveResult.ALREADY_SAVED -> Res.string.lfm_recognised_already
            RecognisedPlaylist.SaveResult.NOT_FOUND -> Res.string.lfm_recognised_not_found
            RecognisedPlaylist.SaveResult.FAILED -> Res.string.lfm_recognised_failed
        }
    Text(text = stringResource(text), style = typo().bodySmall, color = color, textAlign = TextAlign.Center)
}

/**
 * Shazam's artist line as names to compare. Credits such as "Daft Punk & Pharrell Williams" or
 * "A feat. B" are split, and the whole line is kept too, for a band whose name contains "&" or ",".
 * [trackMatchScore] needs only one shared name, so extra entries can only add true matches.
 */
internal fun recognisedArtists(artist: String): List<String> {
    val whole = artist.trim()
    if (whole.isEmpty()) return emptyList()
    val parts =
        whole
            .split(FEATURING)
            .flatMap { it.split(',', '&') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    return (listOf(whole) + parts).distinct()
}

private val FEATURING = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+""", RegexOption.IGNORE_CASE)

/** The best-scoring candidate that passes [trackMatchScore], or null. Ties keep YouTube's order. */
internal fun pickRecognisedMatch(
    title: String,
    artists: List<String>,
    candidates: List<Track>,
): Track? =
    candidates
        .map { it to trackMatchScore(title, artists, it.title, it.artists.orEmpty().map { a -> a.name }) }
        .filter { (_, score) -> score > 0f }
        .maxByOrNull { (_, score) -> score }
        ?.first

/** YouTube Music search; null means the search did not complete. */
internal interface RecognisedCatalog {
    suspend fun songs(query: String): List<Track>?

    suspend fun videos(query: String): List<Track>?
}

/** Where the Recognised playlist lives. */
internal interface RecognisedStore {
    /** The playlist, or null if it was never created or the user deleted it. */
    suspend fun existing(): LocalPlaylistEntity?

    suspend fun create(): LocalPlaylistEntity?

    suspend fun add(
        playlist: LocalPlaylistEntity,
        track: Track,
    ): Boolean
}

private class RepositoryCatalog(
    private val search: SearchRepository,
) : RecognisedCatalog {
    override suspend fun songs(query: String): List<Track>? =
        (search.getSearchDataSong(query).first() as? Resource.Success)?.data?.map { it.toTrack() }

    override suspend fun videos(query: String): List<Track>? =
        (search.getSearchDataVideo(query).first() as? Resource.Success)?.data?.map { it.toTrack() }
}

private class RepositoryStore(
    private val playlists: LocalPlaylistRepository,
    private val dataStore: DataStoreManager,
) : RecognisedStore {
    override suspend fun existing(): LocalPlaylistEntity? {
        val id = dataStore.getString(PLAYLIST_ID_KEY).first()?.toLongOrNull() ?: return null
        return playlists.getAllLocalPlaylists().first().find { it.id == id }
    }

    override suspend fun create(): LocalPlaylistEntity? {
        val title = getString(Res.string.lfm_recognised_playlist)
        playlists.insertLocalPlaylist(LocalPlaylistEntity(title = title), successMessage = "").toList()
        // insertLocalPlaylist reports a message, not the new id. Ids autoincrement, so the newest
        // playlist with this title is the one just made.
        val created = playlists.getAllLocalPlaylists().first().filter { it.title == title }.maxByOrNull { it.id } ?: return null
        dataStore.putString(PLAYLIST_ID_KEY, created.id.toString())
        return created
    }

    // Collected to the end, not to the first Success: when the user has synced the playlist to
    // YouTube, the flow goes on to add the song there too.
    override suspend fun add(
        playlist: LocalPlaylistEntity,
        track: Track,
    ): Boolean =
        playlists
            .addTrackToLocalPlaylist(playlist.id, track.toSongEntity(), successMessage = "", updatedYtMessage = "", errorMessage = "")
            .toList()
            .any { it is LocalResource.Success }

    private companion object {
        const val PLAYLIST_ID_KEY = "lfm_recognised_playlist_id"
    }
}
