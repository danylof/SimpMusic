package com.maxrave.simpmusic.lastfmradio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.maxrave.data.lastfmradio.LastfmRadioQueue
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.ui.icon.ArrowOutward
import com.maxrave.simpmusic.ui.icon.CalendarToday
import com.maxrave.simpmusic.ui.icon.AutoGraph
import com.maxrave.simpmusic.ui.icon.GraphicEq
import com.maxrave.simpmusic.ui.icon.History
import com.maxrave.simpmusic.ui.icon.Refresh
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.RadioSuggestions
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.Released
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.lfm_home_fresh
import simpmusic.composeapp.generated.resources.lfm_home_fresh_reason
import simpmusic.composeapp.generated.resources.lfm_home_genre
import simpmusic.composeapp.generated.resources.lfm_home_genre_reason
import simpmusic.composeapp.generated.resources.lfm_home_nearby
import simpmusic.composeapp.generated.resources.lfm_home_nearby_reason
import simpmusic.composeapp.generated.resources.lfm_home_random
import simpmusic.composeapp.generated.resources.lfm_home_random_reason
import simpmusic.composeapp.generated.resources.lfm_home_recent
import simpmusic.composeapp.generated.resources.lfm_home_recent_reason
import simpmusic.composeapp.generated.resources.lfm_home_rediscover
import simpmusic.composeapp.generated.resources.lfm_home_rediscover_reason
import simpmusic.composeapp.generated.resources.lfm_home_refresh
import simpmusic.composeapp.generated.resources.lfm_home_subtitle
import simpmusic.composeapp.generated.resources.lfm_home_title
import kotlin.time.Clock

// LFM-RADIO: fork feature (SPEC §5.1). The Home panel: artist stations from the user's Last.fm charts
// and genre stations from their tags (plain, new releases, and nearby).

private const val TAG = "LfmRadio"

/** DataStore key of the panel's current picks, with when and for whom they were made. */
private const val PANEL_KEY = "lfm_radio_home"

/** Rediscover leans familiar: mostly the forgotten artist and the artists around it you already know. */
private const val REDISCOVER_NEW_SHARE = 0.3

enum class SuggestionKind {
    RECENT,
    REDISCOVER,
    RANDOM,
    GENRE,

    /** New releases in one of the user's genres: a Tag station with [Released.RECENT]. */
    FRESH,
    NEARBY,
    ;

    /** Seeded with a tag rather than an artist. */
    val isGenre: Boolean get() = this == GENRE || this == FRESH || this == NEARBY
}

data class SuggestionCard(
    val kind: SuggestionKind,
    /** The seed artist, or the tag for [SuggestionKind.isGenre] kinds. */
    val name: String,
    val photoUrl: String?,
) {
    /** Unique on the panel: no artist or genre appears twice under one kind. */
    val id: String get() = "${kind.name}:$name"
}

data class LastfmRadioShelfState(
    val cards: List<SuggestionCard> = emptyList(),
    val refreshing: Boolean = false,
    /** [SuggestionCard.id] of the card whose station is starting; it shows a spinner until the first batch plays. */
    val starting: String? = null,
)

/**
 * The panel's picks and the stations they start.
 *
 * Picks are saved with their time and re-rolled when the panel is shown and they are older than
 * [RadioTuning.suggestRefreshHours], or by hand. There is no background job: the next picks appear the
 * next time Home is open after that. Stations start in the queue's own scope (as the picker's do), so
 * leaving Home doesn't cancel one.
 */
class LastfmRadioShelfViewModel(
    private val dataStoreManager: DataStoreManager,
    private val queue: LastfmRadioQueue,
    private val searchRepository: SearchRepository,
    private val songRadio: LastfmSongRadio,
    private val mediaPlayerHandler: MediaPlayerHandler,
    private val tuning: RadioTuning = RadioTuning(),
) : ViewModel() {
    private val _state = MutableStateFlow(LastfmRadioShelfState())
    val state: StateFlow<LastfmRadioShelfState> = _state.asStateFlow()

    /** One refresh at a time: a second tap while one is running is dropped. */
    private val refreshLock = Mutex()

    init {
        viewModelScope.launch {
            // Followed, not read once: logging in shows the panel, logging out hides it.
            dataStoreManager.lastfmUsername.collectLatest { user ->
                if (user.isBlank() || !queue.isAvailable) {
                    _state.update { it.copy(cards = emptyList()) }
                    return@collectLatest
                }
                val stored = load()?.takeIf { it.user == user }
                stored?.let(::show)
                val stale = stored == null || now() - stored.madeAtMillis >= tuning.suggestRefreshHours * MILLIS_PER_HOUR
                if (stale) refresh(user, stored)
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val user = dataStoreManager.lastfmUsername.first().takeIf { it.isNotBlank() } ?: return@launch
            refresh(user, load()?.takeIf { it.user == user })
        }
    }

    fun play(card: SuggestionCard) {
        if (_state.value.starting != null) return
        _state.update { it.copy(starting = card.id) }
        viewModelScope.launch {
            // Song radio's settings from Settings, so there is one place to tune one-tap stations.
            val settings = songRadio.tuning.first()
            val genre = card.kind.isGenre
            val config =
                StationConfig(
                    kind = if (genre) StationKind.TAG else StationKind.SIMILAR_ARTIST,
                    newShare = if (card.kind == SuggestionKind.REDISCOVER) REDISCOVER_NEW_SHARE else settings.newShare,
                    popularityAlpha = settings.popularityAlpha,
                    temperature = settings.temperature,
                    seedArtist = card.name.takeUnless { genre },
                    seedTag = card.name.takeIf { genre },
                    released = if (card.kind == SuggestionKind.FRESH) Released.RECENT else Released.ANY,
                )
            queue.launch(config, mediaPlayerHandler) { result ->
                _state.update { it.copy(starting = null) }
                result.problem()?.let { viewModelScope.launch { toast(it) } }
            }
        }
    }

    private suspend fun refresh(
        user: String,
        previous: StoredPanel?,
    ) {
        if (!refreshLock.tryLock()) return
        _state.update { it.copy(refreshing = true) }
        try {
            // On failure the old picks stay up; the next visit tries again.
            val last = previous?.suggestions
            val avoidGenres = last?.genres.orEmpty() + last?.nearby.orEmpty() + last?.fresh.orEmpty()
            val suggestions = queue.suggestions(avoid = last?.artists.orEmpty(), avoidGenres = avoidGenres) ?: return
            // Nine artist searches: side by side, so a refresh takes about as long as one.
            val photos =
                coroutineScope {
                    suggestions.artists.map { artist -> async { photoOf(artist)?.let { artist to it } } }.awaitAll()
                }.filterNotNull().toMap()
            val panel = StoredPanel(user, now(), suggestions, photos)
            dataStoreManager.putString(PANEL_KEY, json.encodeToString(StoredPanel.serializer(), panel))
            show(panel)
        } finally {
            _state.update { it.copy(refreshing = false) }
            refreshLock.unlock()
        }
    }

    /**
     * The artist's picture from YouTube Music's artist search, only when a result has the same name.
     * Better no picture than a stranger's: the card shows an icon then.
     */
    private suspend fun photoOf(artist: String): String? {
        val results = (searchRepository.getSearchDataArtist(artist).firstOrNull() as? Resource.Success)?.data ?: return null
        val key = ArtistKey.of(artist)
        return results.firstOrNull { ArtistKey.of(it.artist) == key }?.thumbnails?.lastOrNull()?.url
    }

    private fun show(panel: StoredPanel) {
        val s = panel.suggestions
        // Grouped by kind, so the labels read as sections along the row.
        val cards =
            s.recent.map { SuggestionCard(SuggestionKind.RECENT, it, panel.photos[it]) } +
                s.rediscover.map { SuggestionCard(SuggestionKind.REDISCOVER, it, panel.photos[it]) } +
                s.random.map { SuggestionCard(SuggestionKind.RANDOM, it, panel.photos[it]) } +
                // A genre has no picture; the card shows its icon.
                s.genres.map { SuggestionCard(SuggestionKind.GENRE, it, photoUrl = null) } +
                s.fresh.map { SuggestionCard(SuggestionKind.FRESH, it, photoUrl = null) } +
                s.nearby.map { SuggestionCard(SuggestionKind.NEARBY, it, photoUrl = null) }
        _state.update { it.copy(cards = cards) }
    }

    private suspend fun load(): StoredPanel? =
        dataStoreManager.getString(PANEL_KEY).first()?.let { text ->
            runCatching { json.decodeFromString(StoredPanel.serializer(), text) }
                .onFailure { Logger.w(TAG, "Dropping unreadable Home panel: ${it.message}") }
                .getOrNull()
        }

    @Serializable
    private data class StoredPanel(
        val user: String,
        val madeAtMillis: Long,
        val suggestions: RadioSuggestions,
        val photos: Map<String, String> = emptyMap(),
    )

    private companion object {
        const val MILLIS_PER_HOUR = 3_600_000L
        val json = Json { ignoreUnknownKeys = true }

        fun now(): Long = Clock.System.now().toEpochMilliseconds()
    }
}

/** The panel itself, placed under Home's first shelf. Shows nothing without a key, a login or picks. */
@Composable
fun LastfmRadioShelf(viewModel: LastfmRadioShelfViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state.cards.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.lfm_home_subtitle), style = typo().bodySmall)
                Text(
                    stringResource(Res.string.lfm_home_title),
                    style = typo().headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.refreshing) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = viewModel::refresh) {
                    Icon(SimpIcons.Refresh, contentDescription = stringResource(Res.string.lfm_home_refresh))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.cards, key = { it.id }) { card ->
                SuggestionCardView(card, starting = state.starting == card.id) { viewModel.play(card) }
            }
        }
    }
}

@Composable
private fun SuggestionCardView(
    card: SuggestionCard,
    starting: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.width(CARD_SIZE).clip(RoundedCornerShape(12.dp)).clickable(enabled = !starting, onClick = onClick),
    ) {
        Box(
            modifier =
                Modifier
                    .size(CARD_SIZE)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (card.photoUrl != null) {
                AsyncImage(model = card.photoUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(card.kind.icon(), contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (starting) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(32.dp), color = Color.White, strokeWidth = 3.dp)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(stringResource(card.kind.label()), style = typo().labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(card.name, style = typo().titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            stringResource(card.kind.reason()),
            style = typo().bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val CARD_SIZE = 160.dp

private fun SuggestionKind.label(): StringResource =
    when (this) {
        SuggestionKind.RECENT -> Res.string.lfm_home_recent
        SuggestionKind.REDISCOVER -> Res.string.lfm_home_rediscover
        SuggestionKind.RANDOM -> Res.string.lfm_home_random
        SuggestionKind.GENRE -> Res.string.lfm_home_genre
        SuggestionKind.FRESH -> Res.string.lfm_home_fresh
        SuggestionKind.NEARBY -> Res.string.lfm_home_nearby
    }

private fun SuggestionKind.reason(): StringResource =
    when (this) {
        SuggestionKind.RECENT -> Res.string.lfm_home_recent_reason
        SuggestionKind.REDISCOVER -> Res.string.lfm_home_rediscover_reason
        SuggestionKind.RANDOM -> Res.string.lfm_home_random_reason
        SuggestionKind.GENRE -> Res.string.lfm_home_genre_reason
        SuggestionKind.FRESH -> Res.string.lfm_home_fresh_reason
        SuggestionKind.NEARBY -> Res.string.lfm_home_nearby_reason
    }

private fun SuggestionKind.icon(): ImageVector =
    when (this) {
        SuggestionKind.RECENT -> SimpIcons.AutoGraph
        SuggestionKind.REDISCOVER -> SimpIcons.History
        SuggestionKind.RANDOM -> SimpIcons.Shuffle
        SuggestionKind.GENRE -> SimpIcons.GraphicEq
        SuggestionKind.FRESH -> SimpIcons.CalendarToday
        SuggestionKind.NEARBY -> SimpIcons.ArrowOutward
    }
