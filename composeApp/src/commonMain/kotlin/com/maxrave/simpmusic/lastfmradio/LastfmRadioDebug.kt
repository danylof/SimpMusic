package com.maxrave.simpmusic.lastfmradio

import com.maxrave.data.lastfmradio.LastfmRadioQueue
import com.maxrave.data.lastfmradio.LastfmRadioQueue.StartResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind

// LFM-RADIO: TEMPORARY debug entry point (SPEC §8.3), until the station picker in §8.4 replaces it.

/**
 * Starts a station from the search bar.
 *
 * Accepted forms:
 * - `lfm:library`, `lfm:mix`, `lfm:discovery`
 * - `lfm:similar <artist>`
 * - any of these followed by `new=0.5 alpha=0.3 tau=1.2` to override the defaults
 *
 * @return true when [query] was such a command, so the caller doesn't also search for it.
 */
fun startLastfmRadioFromSearch(
    query: String,
    toast: (String) -> Unit,
): Boolean {
    val text = query.trim()
    if (!text.startsWith("lfm:", ignoreCase = true)) return false
    val words = text.substring(4).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val (options, rest) = words.drop(1).partition { '=' in it }
    val values = options.associate { it.substringBefore('=').lowercase() to it.substringAfter('=').toDoubleOrNull() }
    val kind =
        when (words.firstOrNull()?.lowercase()) {
            "library" -> StationKind.LIBRARY
            "mix" -> StationKind.MIX
            "discovery" -> StationKind.DISCOVERY
            "similar" -> StationKind.SIMILAR_ARTIST
            else -> {
                toast("Last.fm Radio: use lfm:library, lfm:mix, lfm:discovery or lfm:similar <artist>")
                return true
            }
        }
    val config =
        runCatching {
            val defaults = StationConfig(kind, seedArtist = rest.joinToString(" ").ifEmpty { null })
            // copy() runs StationConfig's range checks again, so a bad value lands in the toast below.
            defaults.copy(
                newShare = values["new"] ?: defaults.newShare,
                popularityAlpha = values["alpha"] ?: defaults.popularityAlpha,
                temperature = values["tau"] ?: defaults.temperature,
            )
        }.getOrElse {
            toast("Last.fm Radio: ${it.message}")
            return true
        }
    toast("Last.fm Radio: starting ${kind.name.lowercase()}…")
    val koin = KoinPlatform.getKoin()
    koin.get<LastfmRadioQueue>().launch(config, koin.get()) { result ->
        val message =
            when (result) {
                StartResult.Started -> null
                StartResult.NoApiKey -> "Last.fm Radio: this build has no LASTFM_API_KEY"
                StartResult.NotLoggedIn -> "Last.fm Radio: log in to Last.fm in Settings first"
                StartResult.NothingPlayable -> "Last.fm Radio: nothing playable came back; see the LfmRadio log"
            }
        // Toasts go through the UI, so back to the main thread.
        if (message != null) CoroutineScope(Dispatchers.Main).launch { toast(message) }
    }
    return true
}
