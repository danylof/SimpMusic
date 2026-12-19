package com.maxrave.simpmusic.lastfmradio

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.data.lastfmradio.LastfmRadioQueue
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.utils.isLastfmRadioId
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Sensors
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.typo
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.simpmusic.lastfmradio.engine.Released
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.tagKey
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.lfm_radio
import simpmusic.composeapp.generated.resources.lfm_radio_artist
import simpmusic.composeapp.generated.resources.lfm_radio_defaults
import simpmusic.composeapp.generated.resources.lfm_radio_familiar
import simpmusic.composeapp.generated.resources.lfm_radio_focused
import simpmusic.composeapp.generated.resources.lfm_radio_genres_loading
import simpmusic.composeapp.generated.resources.lfm_radio_nearby_genres
import simpmusic.composeapp.generated.resources.lfm_radio_nearby_loading
import simpmusic.composeapp.generated.resources.lfm_radio_need_artist
import simpmusic.composeapp.generated.resources.lfm_radio_need_tag
import simpmusic.composeapp.generated.resources.lfm_radio_new
import simpmusic.composeapp.generated.resources.lfm_radio_niche
import simpmusic.composeapp.generated.resources.lfm_radio_no_key
import simpmusic.composeapp.generated.resources.lfm_radio_not_logged_in
import simpmusic.composeapp.generated.resources.lfm_radio_nothing_playable
import simpmusic.composeapp.generated.resources.lfm_radio_offline
import simpmusic.composeapp.generated.resources.lfm_radio_play
import simpmusic.composeapp.generated.resources.lfm_radio_popular
import simpmusic.composeapp.generated.resources.lfm_radio_released
import simpmusic.composeapp.generated.resources.lfm_radio_released_hint
import simpmusic.composeapp.generated.resources.lfm_radio_released_nothing
import simpmusic.composeapp.generated.resources.lfm_radio_starting
import simpmusic.composeapp.generated.resources.lfm_radio_subtitle
import simpmusic.composeapp.generated.resources.lfm_radio_tag
import simpmusic.composeapp.generated.resources.lfm_radio_tag_nothing
import simpmusic.composeapp.generated.resources.lfm_radio_varied
import simpmusic.composeapp.generated.resources.lfm_radio_your_genres
import simpmusic.composeapp.generated.resources.lfm_released_1980s
import simpmusic.composeapp.generated.resources.lfm_released_1990s
import simpmusic.composeapp.generated.resources.lfm_released_2000s
import simpmusic.composeapp.generated.resources.lfm_released_2010s
import simpmusic.composeapp.generated.resources.lfm_released_2020s
import simpmusic.composeapp.generated.resources.lfm_released_any
import simpmusic.composeapp.generated.resources.lfm_released_earlier
import simpmusic.composeapp.generated.resources.lfm_released_recent
import simpmusic.composeapp.generated.resources.lfm_station_discovery
import simpmusic.composeapp.generated.resources.lfm_station_discovery_hint
import simpmusic.composeapp.generated.resources.lfm_station_library
import simpmusic.composeapp.generated.resources.lfm_station_library_hint
import simpmusic.composeapp.generated.resources.lfm_station_mix
import simpmusic.composeapp.generated.resources.lfm_station_mix_hint
import simpmusic.composeapp.generated.resources.lfm_station_similar
import simpmusic.composeapp.generated.resources.lfm_station_similar_hint
import simpmusic.composeapp.generated.resources.lfm_station_tag
import simpmusic.composeapp.generated.resources.lfm_station_tag_hint

// LFM-RADIO: fork feature (SPEC §5). The Library entry and the station picker it opens.

/** The Last.fm Radio card in Your library, under Replay Mix; tapping it opens [LastfmRadioSheet]. */
@Composable
fun LastfmRadioCard(container: Color) {
    var open by rememberSaveable { mutableStateOf(false) }
    Card(
        onClick = { open = true },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(44.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SimpIcons.Sensors, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(stringResource(Res.string.lfm_radio), style = typo().titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    stringResource(Res.string.lfm_radio_subtitle),
                    style = typo().bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (open) LastfmRadioSheet(onDismiss = { open = false })
}

/** Station choice, the Similar-to artist and the three sliders (SPEC §5), remembered per station. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LastfmRadioSheet(
    onDismiss: () -> Unit,
    viewModel: LastfmRadioViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.started.collect { onDismiss() } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    // Scrolls on short screens once the Tag chips are showing.
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(Res.string.lfm_radio), style = typo().titleLarge)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (kind in StationKind.entries) {
                    FilterChip(
                        selected = state.kind == kind,
                        onClick = { viewModel.select(kind) },
                        label = { Text(stringResource(kind.title())) },
                    )
                }
            }
            Text(stringResource(state.kind.hint()), style = typo().bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (state.kind == StationKind.SIMILAR_ARTIST) {
                OutlinedTextField(
                    value = state.seedArtist,
                    onValueChange = viewModel::setSeedArtist,
                    label = { Text(stringResource(Res.string.lfm_radio_artist)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { viewModel.play() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (state.kind == StationKind.TAG) {
                OutlinedTextField(
                    value = state.seedTag,
                    onValueChange = viewModel::setSeedTag,
                    label = { Text(stringResource(Res.string.lfm_radio_tag)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { viewModel.play() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                GenreChips(
                    state.genres,
                    Res.string.lfm_radio_your_genres,
                    Res.string.lfm_radio_genres_loading,
                    chosen = state.seedTag,
                    onPick = viewModel::setSeedTag,
                )
                // Nearby genres are worked out from the user's, so their row appears once those are in.
                if (state.genres != null) {
                    GenreChips(
                        state.nearbyGenres,
                        Res.string.lfm_radio_nearby_genres,
                        Res.string.lfm_radio_nearby_loading,
                        chosen = state.seedTag,
                        onPick = viewModel::setSeedTag,
                    )
                }
            }

            val tuning = state.tuning
            if (state.kind.hasReleasedFilter) ReleasedChips(tuning.released, viewModel::setReleased)
            // Library plays only artists you've played, so its share of new artists is fixed at 0.
            if (state.kind != StationKind.LIBRARY) {
                TuningSlider(Res.string.lfm_radio_familiar, Res.string.lfm_radio_new, tuning.newShare, 0.0..1.0, viewModel::setNewShare)
            }
            TuningSlider(
                Res.string.lfm_radio_popular,
                Res.string.lfm_radio_niche,
                tuning.popularityAlpha,
                StationConfig.ALPHA_RANGE,
                viewModel::setPopularityAlpha,
            )
            TuningSlider(
                Res.string.lfm_radio_focused,
                Res.string.lfm_radio_varied,
                tuning.temperature,
                StationConfig.TEMPERATURE_RANGE,
                viewModel::setTemperature,
            )

            state.problem()?.let { problem ->
                Text(stringResource(problem), style = typo().bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = viewModel::resetTuning) { Text(stringResource(Res.string.lfm_radio_defaults)) }
                Spacer(Modifier.weight(1f))
                if (state.starting) {
                    Text(
                        stringResource(Res.string.lfm_radio_starting),
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(2f, fill = false).padding(end = 12.dp),
                    )
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    Button(onClick = viewModel::play, enabled = state.available && state.loggedIn) {
                        Icon(SimpIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(Res.string.lfm_radio_play))
                    }
                }
            }
        }
    }
}

/** Genres as one-tap choices for the Tag field, under [title]; the [loading] line while they load. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenreChips(
    genres: List<String>?,
    title: StringResource,
    loading: StringResource,
    chosen: String,
    onPick: (String) -> Unit,
) {
    if (genres == null) {
        Text(stringResource(loading), style = typo().bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    if (genres.isEmpty()) return
    Column {
        Text(stringResource(title), style = typo().labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (genre in genres) {
                FilterChip(
                    selected = tagKey(genre) == tagKey(chosen),
                    onClick = { onPick(genre) },
                    label = { Text(genre) },
                )
            }
        }
    }
}

/** The Released presets (SPEC §2 "Released"), with a note on the slower start once one is chosen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReleasedChips(
    chosen: Released,
    onPick: (Released) -> Unit,
) {
    Column {
        Text(stringResource(Res.string.lfm_radio_released), style = typo().labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (released in Released.entries) {
                FilterChip(
                    selected = released == chosen,
                    onClick = { onPick(released) },
                    label = { Text(stringResource(released.label())) },
                )
            }
        }
        if (chosen != Released.ANY) {
            Text(stringResource(Res.string.lfm_radio_released_hint), style = typo().bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun Released.label(): StringResource =
    when (this) {
        Released.ANY -> Res.string.lfm_released_any
        Released.RECENT -> Res.string.lfm_released_recent
        Released.Y2020S -> Res.string.lfm_released_2020s
        Released.Y2010S -> Res.string.lfm_released_2010s
        Released.Y2000S -> Res.string.lfm_released_2000s
        Released.Y1990S -> Res.string.lfm_released_1990s
        Released.Y1980S -> Res.string.lfm_released_1980s
        Released.EARLIER -> Res.string.lfm_released_earlier
    }

/** One slider with its two plain-language ends ("Familiar" … "New"). */
@Composable
internal fun TuningSlider(
    start: StringResource,
    end: StringResource,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(stringResource(start), style = typo().labelLarge)
            Spacer(Modifier.weight(1f))
            Text(stringResource(end), style = typo().labelLarge)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = onChange,
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            modifier = Modifier.fillMaxWidth().height(36.dp),
        )
    }
}

/** What stops a start, in the order the user can fix it: no key, not logged in, then the last result. */
private fun LastfmRadioUiState.problem(): StringResource? =
    when {
        !available -> Res.string.lfm_radio_no_key
        !loggedIn -> Res.string.lfm_radio_not_logged_in
        else ->
            when (problem) {
                null -> null
                LastfmRadioProblem.NO_KEY -> Res.string.lfm_radio_no_key
                LastfmRadioProblem.NOT_LOGGED_IN -> Res.string.lfm_radio_not_logged_in
                LastfmRadioProblem.OFFLINE -> Res.string.lfm_radio_offline
                LastfmRadioProblem.NOTHING_PLAYABLE ->
                    when {
                        kind.hasReleasedFilter && tuning.released != Released.ANY -> Res.string.lfm_radio_released_nothing
                        kind == StationKind.TAG -> Res.string.lfm_radio_tag_nothing
                        else -> Res.string.lfm_radio_nothing_playable
                    }
                LastfmRadioProblem.NEED_ARTIST -> Res.string.lfm_radio_need_artist
                LastfmRadioProblem.NEED_TAG -> Res.string.lfm_radio_need_tag
            }
    }

private fun StationKind.title(): StringResource =
    when (this) {
        StationKind.LIBRARY -> Res.string.lfm_station_library
        StationKind.MIX -> Res.string.lfm_station_mix
        StationKind.DISCOVERY -> Res.string.lfm_station_discovery
        StationKind.SIMILAR_ARTIST -> Res.string.lfm_station_similar
        StationKind.TAG -> Res.string.lfm_station_tag
    }

private fun StationKind.hint(): StringResource =
    when (this) {
        StationKind.LIBRARY -> Res.string.lfm_station_library_hint
        StationKind.MIX -> Res.string.lfm_station_mix_hint
        StationKind.DISCOVERY -> Res.string.lfm_station_discovery_hint
        StationKind.SIMILAR_ARTIST -> Res.string.lfm_station_similar_hint
        StationKind.TAG -> Res.string.lfm_station_tag_hint
    }

/**
 * The queue header's fallback line (SPEC §3.4), e.g. "Last.fm unavailable, playing YouTube radio".
 * Shows only while a station queue is playing and covering with YouTube's radio.
 */
@Composable
fun LastfmRadioNotice(color: Color) {
    val notice by koinInject<LastfmRadioQueue>().notice.collectAsStateWithLifecycle()
    val queue by koinInject<MediaPlayerHandler>().queueData.collectAsStateWithLifecycle()
    val text = notice?.takeIf { queue?.data?.playlistId?.isLastfmRadioId() == true } ?: return
    Text(text, style = typo().labelSmall, color = color, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.fillMaxWidth())
}
