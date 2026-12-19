package com.maxrave.simpmusic.lastfmradio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.data.lastfmradio.LastfmRadioQueue
import com.maxrave.data.lastfmradio.LastfmRadioQueue.StartResult
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.ui.component.ActionButton
import com.maxrave.simpmusic.ui.component.SettingItem
import com.maxrave.simpmusic.ui.icon.AutoGraph
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import multiplatform.network.cmptoast.ToastDuration
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.lfm_radio_defaults
import simpmusic.composeapp.generated.resources.lfm_radio_familiar
import simpmusic.composeapp.generated.resources.lfm_radio_focused
import simpmusic.composeapp.generated.resources.lfm_radio_new
import simpmusic.composeapp.generated.resources.lfm_radio_niche
import simpmusic.composeapp.generated.resources.lfm_radio_no_key
import simpmusic.composeapp.generated.resources.lfm_radio_not_logged_in
import simpmusic.composeapp.generated.resources.lfm_radio_nothing_playable
import simpmusic.composeapp.generated.resources.lfm_radio_offline
import simpmusic.composeapp.generated.resources.lfm_radio_popular
import simpmusic.composeapp.generated.resources.lfm_radio_varied
import simpmusic.composeapp.generated.resources.lfm_song_radio
import simpmusic.composeapp.generated.resources.lfm_song_radio_hint
import simpmusic.composeapp.generated.resources.lfm_song_radio_no_artist
import simpmusic.composeapp.generated.resources.lfm_song_radio_setting
import simpmusic.composeapp.generated.resources.lfm_song_radio_setting_subtitle

// LFM-RADIO: fork feature (SPEC §2, song radio). A Last.fm station started from a song's menu, and its
// defaults in Settings.

/** DataStore key of song radio's sliders. */
private const val SONG_RADIO_KEY = "lfm_song_radio_tuning"

/**
 * Starts song radio and keeps its settings.
 *
 * A song radio is a Similar-to station seeded with the song's first credited artist, with the song
 * itself played first. It uses its own sliders from Settings, read at tap time, so a change there
 * applies to the next one.
 *
 * A Koin single with its own scope: the song menu closes as soon as the item is tapped, and the start
 * (a database read, then building the Last.fm session) has to outlive it.
 */
class LastfmSongRadio(
    private val dataStoreManager: DataStoreManager,
    private val songRepository: SongRepository,
    private val queue: LastfmRadioQueue,
    private val mediaPlayerHandler: MediaPlayerHandler,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** False in builds without a Last.fm key; the menu item hides itself then. */
    val isAvailable: Boolean get() = queue.isAvailable

    val tuning: Flow<StationTuning> = dataStoreManager.getString(SONG_RADIO_KEY).map { decode(it) ?: StationTuning.SONG_RADIO }

    fun setTuning(value: StationTuning) {
        if (!value.isValid) return
        scope.launch { dataStoreManager.putString(SONG_RADIO_KEY, json.encodeToString(StationTuning.serializer(), value)) }
    }

    fun start(videoId: String) {
        scope.launch {
            val lead = songRepository.getSongById(videoId).firstOrNull()?.toTrack()
            val seed = lead?.artists?.firstOrNull()?.name?.trim()?.takeIf { it.isNotEmpty() }
            if (lead == null || seed == null) {
                toast(Res.string.lfm_song_radio_no_artist)
                return@launch
            }
            val tuning = tuning.first()
            val config =
                StationConfig(
                    kind = StationKind.SIMILAR_ARTIST,
                    newShare = tuning.newShare,
                    popularityAlpha = tuning.popularityAlpha,
                    temperature = tuning.temperature,
                    seedArtist = seed,
                )
            queue.launchFromSong(config, lead, mediaPlayerHandler) { result ->
                result.problem()?.let { scope.launch { toast(it) } }
            }
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        /** Null for anything unreadable or out of range, which falls back to the defaults. */
        fun decode(text: String?): StationTuning? =
            text?.let { runCatching { json.decodeFromString(StationTuning.serializer(), it) }.getOrNull() }?.takeIf { it.isValid }
    }
}

/** What to tell the user when a one-tap start (song menu, Home panel) didn't start; null when it did. */
internal fun StartResult.problem(): StringResource? =
    when (this) {
        StartResult.Started -> null
        StartResult.NoApiKey -> Res.string.lfm_radio_no_key
        StartResult.NotLoggedIn -> Res.string.lfm_radio_not_logged_in
        StartResult.Offline -> Res.string.lfm_radio_offline
        StartResult.NothingPlayable -> Res.string.lfm_radio_nothing_playable
    }

/** A short toast from any thread; one-tap starts have no sheet of their own to show a message in. */
internal suspend fun toast(message: StringResource) {
    val text = getString(message)
    withContext(Dispatchers.Main) { showToast(message = text, duration = ToastDuration.Short, gravity = ToastGravity.Bottom) }
}

/** The song menu's "Start Last.fm radio" item, under upstream's Start radio. Hidden without a key. */
@Composable
fun LastfmSongRadioAction(
    videoId: String,
    onStarted: () -> Unit,
) {
    val songRadio = koinInject<LastfmSongRadio>()
    if (!songRadio.isAvailable || videoId.isEmpty()) return
    ActionButton(icon = SimpIcons.AutoGraph, text = Res.string.lfm_song_radio) {
        songRadio.start(videoId)
        onStarted()
    }
}

/** Settings → Last.fm: the row for song radio's defaults, opening a sheet with the picker's three sliders. */
@Composable
fun LastfmSongRadioSetting() {
    val songRadio = koinInject<LastfmSongRadio>()
    val tuning by songRadio.tuning.collectAsStateWithLifecycle(StationTuning.SONG_RADIO)
    var open by rememberSaveable { mutableStateOf(false) }
    SettingItem(
        title = stringResource(Res.string.lfm_song_radio_setting),
        subtitle = stringResource(Res.string.lfm_song_radio_setting_subtitle),
        onClick = { open = true },
    )
    if (open) SongRadioSheet(initial = tuning, save = songRadio::setTuning, onDismiss = { open = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SongRadioSheet(
    initial: StationTuning,
    save: (StationTuning) -> Unit,
    onDismiss: () -> Unit,
) {
    // Edited locally and saved once when the sheet goes away, not on every slider frame. onDispose
    // also runs when the sheet leaves for another reason, such as navigating away from Settings.
    val draft = remember { mutableStateOf(initial) }
    DisposableEffect(Unit) { onDispose { save(draft.value) } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(Res.string.lfm_song_radio_setting), style = typo().titleLarge)
            Text(stringResource(Res.string.lfm_song_radio_hint), style = typo().bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val tuning = draft.value
            TuningSlider(Res.string.lfm_radio_familiar, Res.string.lfm_radio_new, tuning.newShare, 0.0..1.0) {
                draft.value = draft.value.copy(newShare = it.rounded())
            }
            TuningSlider(Res.string.lfm_radio_popular, Res.string.lfm_radio_niche, tuning.popularityAlpha, StationConfig.ALPHA_RANGE) {
                draft.value = draft.value.copy(popularityAlpha = it.rounded())
            }
            TuningSlider(Res.string.lfm_radio_focused, Res.string.lfm_radio_varied, tuning.temperature, StationConfig.TEMPERATURE_RANGE) {
                draft.value = draft.value.copy(temperature = it.rounded())
            }
            TextButton(onClick = { draft.value = StationTuning.SONG_RADIO }) { Text(stringResource(Res.string.lfm_radio_defaults)) }
        }
    }
}
