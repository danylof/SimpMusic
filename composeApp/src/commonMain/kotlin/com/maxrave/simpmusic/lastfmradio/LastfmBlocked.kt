package com.maxrave.simpmusic.lastfmradio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.data.lastfmradio.BlocklistStore
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.ui.component.ActionButton
import com.maxrave.simpmusic.ui.component.SettingItem
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.MusicOff
import com.maxrave.simpmusic.ui.icon.PersonOff
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.flow.firstOrNull
import multiplatform.network.cmptoast.ToastDuration
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.simpmusic.lastfmradio.engine.BlockedArtist
import org.simpmusic.lastfmradio.engine.BlockedSong
import org.simpmusic.lastfmradio.engine.Blocklist
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.lfm_block_artist
import simpmusic.composeapp.generated.resources.lfm_block_song
import simpmusic.composeapp.generated.resources.lfm_blocked_artists
import simpmusic.composeapp.generated.resources.lfm_blocked_counts
import simpmusic.composeapp.generated.resources.lfm_blocked_hint
import simpmusic.composeapp.generated.resources.lfm_blocked_none
import simpmusic.composeapp.generated.resources.lfm_blocked_setting
import simpmusic.composeapp.generated.resources.lfm_blocked_songs
import simpmusic.composeapp.generated.resources.lfm_blocked_toast
import simpmusic.composeapp.generated.resources.lfm_unblock
import simpmusic.composeapp.generated.resources.lfm_unblock_artist
import simpmusic.composeapp.generated.resources.lfm_unblock_song

// LFM-RADIO: fork feature (SPEC §2 "Blocked"). The song menu's block items and the list in Settings.
// The blocklist itself, and the guard that keeps it out of every queue, live in core/data.

/** How many of a song's credited artists get their own "Don't play …" item. */
private const val MAX_ARTIST_ITEMS = 3

/** The song menu's fork items: Start Last.fm radio, then Don't play this song and Don't play each artist. */
@Composable
fun LastfmSongActions(
    videoId: String,
    onDone: () -> Unit,
) {
    LastfmSongRadioAction(videoId, onDone)
    BlockActions(videoId, onDone)
}

/**
 * Block or unblock the song and its artists. Each item reads as what it will do, so a blocked song
 * (one the user tapped, which still plays) offers "Play this song again".
 */
@Composable
private fun BlockActions(
    videoId: String,
    onDone: () -> Unit,
) {
    if (videoId.isEmpty()) return
    val store = koinInject<BlocklistStore>()
    val songRepository = koinInject<SongRepository>()
    // The menu only has the id; the song's artists (with channel ids) come from the database row.
    val track by produceState<Track?>(null, videoId) { value = songRepository.getSongById(videoId).firstOrNull()?.toTrack() }
    val list by store.blocklist.collectAsStateWithLifecycle()
    val song = track ?: return
    val toastText = stringResource(Res.string.lfm_blocked_toast)
    val blockedToast = { showToast(message = toastText, duration = ToastDuration.Short, gravity = ToastGravity.Bottom) }

    val songBlocked = list.songs.any { it.videoId == song.videoId }
    ActionButton(icon = SimpIcons.MusicOff, text = if (songBlocked) Res.string.lfm_unblock_song else Res.string.lfm_block_song) {
        if (songBlocked) {
            store.unblock(BlockedSong(song.videoId, song.title, emptyList()))
        } else {
            store.block(song)
            blockedToast()
        }
        onDone()
    }
    for (artist in song.artists.orEmpty().filter { it.name.isNotBlank() }.take(MAX_ARTIST_ITEMS)) {
        val entry = BlockedArtist(name = artist.name.trim(), id = artist.id?.takeIf { it.isNotBlank() })
        val artistBlocked = list.isBlocked(entry)
        ActionButton(
            icon = SimpIcons.PersonOff,
            text = null,
            textString = stringResource(if (artistBlocked) Res.string.lfm_unblock_artist else Res.string.lfm_block_artist, entry.name),
        ) {
            if (artistBlocked) {
                store.unblock(entry)
            } else {
                store.block(entry)
                blockedToast()
            }
            onDone()
        }
    }
}

private fun Blocklist.isBlocked(artist: BlockedArtist) = without(artist).artists.size != artists.size

/** Settings → Last.fm: song radio's defaults, then the blocked list. */
@Composable
fun LastfmRadioSettings() {
    LastfmSongRadioSetting()
    BlockedSetting()
}

@Composable
private fun BlockedSetting() {
    val store = koinInject<BlocklistStore>()
    val list by store.blocklist.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    SettingItem(
        title = stringResource(Res.string.lfm_blocked_setting),
        subtitle =
            if (list.isEmpty) {
                stringResource(Res.string.lfm_blocked_none)
            } else {
                stringResource(Res.string.lfm_blocked_counts, list.artists.size, list.songs.size)
            },
        onClick = { open = true },
    )
    if (open) BlockedSheet(list, store, onDismiss = { open = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BlockedSheet(
    list: Blocklist,
    store: BlocklistStore,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    Text(stringResource(Res.string.lfm_blocked_setting), style = typo().titleLarge)
                    Text(
                        stringResource(if (list.isEmpty) Res.string.lfm_blocked_none else Res.string.lfm_blocked_hint),
                        style = typo().bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (list.artists.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.lfm_blocked_artists)) }
                items(list.artists, key = { "artist|${it.id}|${it.name}" }) { artist ->
                    BlockedRow(title = artist.name, subtitle = null) { store.unblock(artist) }
                }
            }
            if (list.songs.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.lfm_blocked_songs)) }
                items(list.songs, key = { "song|${it.videoId}" }) { song ->
                    BlockedRow(title = song.title, subtitle = song.artists.joinToString(", ").ifEmpty { null }) { store.unblock(song) }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = typo().titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
}

@Composable
private fun BlockedRow(
    title: String,
    subtitle: String?,
    onUnblock: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = typo().bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onUnblock) {
            Icon(SimpIcons.Close, contentDescription = stringResource(Res.string.lfm_unblock))
        }
    }
}
