package org.simpmusic.lastfmradio.engine

import kotlinx.serialization.Serializable
import org.simpmusic.lastfmradio.match.MatchCandidate
import org.simpmusic.lastfmradio.match.creditNames
import org.simpmusic.lastfmradio.match.matchArtist
import org.simpmusic.lastfmradio.match.matchTitle

// What the user never wants to hear (SPEC §2 "Blocked"). The app keeps the list and its screens; this is
// the form stations and the queue guard compare with: stations leave blocked artists and songs out
// before drawing, and the guard removes them from any other queue.

/** A blocked artist: by YouTube Music channel id when known, and always by name. */
@Serializable
data class BlockedArtist(
    val name: String,
    val id: String? = null,
)

/** A blocked song: its video, plus its artists and title, which catch the same song under another video. */
@Serializable
data class BlockedSong(
    val videoId: String,
    val title: String,
    val artists: List<String>,
)

/**
 * The user's blocked artists and songs, newest first.
 *
 * Names compare the way the matcher compares them (case, diacritics, "&"/"and", a leading "the"), and
 * a credit that joins several artists ("A & B") is checked by its parts too. So a blocked artist is
 * also blocked where they are featured. A song compares by base title: "Song (Live)" and "Song -
 * Remix" count as "Song". Over-blocking a version is better than playing a blocked song.
 */
@Serializable
data class Blocklist(
    val artists: List<BlockedArtist> = emptyList(),
    val songs: List<BlockedSong> = emptyList(),
) {
    // Delegated properties have no backing field, so serialization leaves them out.
    private val artistIds by lazy { artists.mapNotNullTo(HashSet()) { it.id?.takeIf(String::isNotBlank) } }

    // The whole name only: blocking "Tyler, The Creator" or "Earth, Wind & Fire" must not block "Tyler" or "Fire".
    private val artistNames by lazy { artists.mapTo(HashSet()) { matchArtist(it.name) }.apply { remove("") } }

    private val songIds by lazy { songs.mapTo(HashSet()) { it.videoId } }
    private val songKeys by lazy { songs.flatMapTo(HashSet()) { songKeys(it.artists, it.title) } }

    val isEmpty: Boolean get() = artists.isEmpty() && songs.isEmpty()

    /** Whether the artist credited as [name] (one artist, or several joined) or with channel [id] is blocked. */
    fun blocksArtist(
        name: String,
        id: String? = null,
    ): Boolean = (id != null && id in artistIds) || creditNames(name).any { it in artistNames }

    /**
     * Whether a track is blocked: it is a blocked song (the same video, or the same artist and base
     * title), or one of its credited artists is blocked. [artistIds] line up with [artists] where known.
     */
    fun blocks(
        videoId: String?,
        title: String,
        artists: List<String>,
        artistIds: List<String?> = emptyList(),
    ): Boolean {
        if (isEmpty) return false
        if (videoId != null && videoId in songIds) return true
        if (artistIds.any { it != null && it in this.artistIds }) return true
        if (artists.any { blocksArtist(it) }) return true
        return songKeys(artists, title).any { it in songKeys }
    }

    fun blocks(candidate: MatchCandidate): Boolean = blocks(candidate.videoId, candidate.title, candidate.artists, candidate.artistIds)

    fun blocks(pick: RadioPick): Boolean =
        blocks(null, pick.title, listOf(pick.artist)) || pick.match?.let { blocks(it) } == true

    companion object {
        val NONE = Blocklist()
    }
}

/**
 * (artist, base title) pairs for a track. A video titled "Artist - Song (Official Video)" drops its
 * "Artist - " first; otherwise the title would come out as the artist's name.
 */
private fun songKeys(
    artists: List<String>,
    title: String,
): List<Pair<String, String>> =
    artists.flatMap { credit ->
        val base = matchTitle(title.removeArtistPrefix(credit))
        if (base.isEmpty()) emptyList() else creditNames(credit).map { it to base }
    }

private fun String.removeArtistPrefix(artist: String): String {
    val prefix = "${artist.trim()} - "
    return if (artist.isNotBlank() && startsWith(prefix, ignoreCase = true)) substring(prefix.length) else this
}
