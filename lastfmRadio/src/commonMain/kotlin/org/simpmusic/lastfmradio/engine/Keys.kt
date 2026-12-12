package org.simpmusic.lastfmradio.engine

import kotlin.jvm.JvmInline

/**
 * An artist's identity inside the engine. Last.fm matches artist names case-insensitively, so names
 * that differ only in case or spacing are one artist.
 *
 * A `value class` wraps a single value at no runtime cost but gives it its own type, so an artist key
 * can't be passed where a track key or a display name is expected.
 */
@JvmInline
value class ArtistKey private constructor(
    val value: String,
) {
    override fun toString() = value

    companion object {
        fun of(name: String) = ArtistKey(name.trim().lowercase().replace(WHITESPACE, " "))
    }
}

/**
 * A track's identity for exclusions (played this session, scrobbled recently, failed to match).
 *
 * The title is normalised aggressively: bracketed parts and anything after " - " are dropped, so
 * "Song (Remastered 2011)" and "Song - Live" count as "Song". Over-merging only excludes a near
 * duplicate; under-merging would let the same song play twice.
 */
data class TrackKey(
    val artist: ArtistKey,
    val title: String,
) {
    companion object {
        fun of(
            artist: String,
            title: String,
        ) = TrackKey(ArtistKey.of(artist), normalizeTitle(title))
    }
}

internal fun normalizeTitle(title: String): String {
    val base =
        title
            .lowercase()
            .replace(BRACKETED, " ")
            .substringBefore(" - ")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()
    return base.ifEmpty { title.trim().lowercase() }
}

private val WHITESPACE = Regex("\\s+")
private val BRACKETED = Regex("""[(\[][^)\]]*[)\]]""")
private val NON_WORD = Regex("""[^\p{L}\p{N}\s]""")
