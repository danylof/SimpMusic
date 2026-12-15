package org.simpmusic.lastfmradio.engine

import kotlinx.serialization.Serializable
import org.simpmusic.lastfmradio.match.MatchCandidate
import org.simpmusic.lastfmradio.match.matchArtist
import org.simpmusic.lastfmradio.match.matchTitle

// The Released filter (SPEC §2 "Released"). Last.fm has no usable release years, so they come from
// the catalogue that plays the tracks (YouTube Music in the app), through [ReleaseCatalog].

/** Which release years a station plays. */
@Serializable
enum class Released {
    ANY,
    RECENT,
    Y2020S,
    Y2010S,
    Y2000S,
    Y1990S,
    Y1980S,
    EARLIER,
    ;

    /** The years, both ends included; null for [ANY]. [RECENT] is [currentYear] and the year before. */
    fun years(currentYear: Int): IntRange? =
        when (this) {
            ANY -> null
            RECENT -> currentYear - 1..currentYear
            Y2020S -> 2020..2029
            Y2010S -> 2010..2019
            Y2000S -> 2000..2009
            Y1990S -> 1990..1999
            Y1980S -> 1980..1989
            EARLIER -> Int.MIN_VALUE..1979
        }
}

@Serializable
enum class ReleaseKind { ALBUM, SINGLE }

/** One album, EP or single in the catalogue. [year] is null when the catalogue didn't say. */
@Serializable
data class Release(
    val id: String,
    val title: String,
    val year: Int?,
    val kind: ReleaseKind,
)

/** A catalogue artist page: its top songs (to tell namesakes apart) and its releases. */
@Serializable
data class CatalogArtist(
    val id: String,
    val name: String,
    val topSongs: List<String>,
    val releases: List<Release>,
)

/** Release years and playable tracks. Every method returns null when the lookup failed. */
interface ReleaseCatalog {
    /** Catalogue artists that may be [name], best guess first; the engine decides which, if any, it is. */
    suspend fun artists(name: String): List<CatalogArtist>?

    /** The tracks of [release], ready to play: no matching needed. */
    suspend fun tracks(release: Release): ReleaseTracks?
}

/** A release's own page: whose release it is, and its tracks. */
@Serializable
data class ReleaseTracks(
    /** The release's credited artists ("Various Artists" for a compilation). */
    val artists: List<String>,
    val tracks: List<MatchCandidate>,
)

/** An artist that passed the Released filter: its catalogue page, releases in range, Last.fm ranks. */
data class ArtistReleases(
    val artist: CatalogArtist,
    /** In range and not reissues, newest first. */
    val releases: List<Release>,
    /** Rank in the artist's Last.fm top tracks, for weighting the release tracks Last.fm knows (§4.5). */
    val lastfmRanks: Map<TrackKey, Int>,
)

/** The UTC calendar year of [epochMillis] (Howard Hinnant's civil-from-days; no date library needed). */
fun yearOf(epochMillis: Long): Int {
    val z = epochMillis.floorDiv(86_400_000L) + 719_468
    val era = (if (z >= 0) z else z - 146_096) / 146_097
    val dayOfEra = z - era * 146_097
    val yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
    val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
    val monthIndex = (5 * dayOfYear + 2) / 153
    // Years here start on 1 March, so January and February belong to the next one.
    return (yearOfEra + era * 400 + if (monthIndex >= 10) 1 else 0).toInt()
}

/**
 * The catalogue artist that is Last.fm's [name], or null when none can be shown to be (SPEC §3.3:
 * never guess). It must have the same name as far as the matcher can tell, and one of its top songs
 * must be among the artist's Last.fm top tracks ([lastfmTitles]): two bands called "Low" share a
 * name, not their songs.
 */
fun verifiedArtist(
    name: String,
    found: List<CatalogArtist>,
    lastfmTitles: List<String>,
): CatalogArtist? {
    val want = matchArtist(name)
    val known = lastfmTitles.mapTo(HashSet(), ::matchTitle).apply { remove("") }
    if (known.isEmpty()) return null
    return found.firstOrNull { artist -> matchArtist(artist.name) == want && artist.topSongs.any { matchTitle(it) in known } }
}

/** Whether a catalogue artist name could be Last.fm's [name]: the matcher's rules, for pre-filtering. */
fun sameArtistName(
    catalogName: String,
    name: String,
): Boolean = matchArtist(catalogName) == matchArtist(name)

/**
 * The releases dated within [years], newest first, without reissues and live albums: titles holding
 * one of [RadioTuning.releaseSkipWords] (a 1975 album remastered in 2023 isn't a 2023 release).
 */
fun releasesIn(
    releases: List<Release>,
    years: IntRange,
    tuning: RadioTuning = RadioTuning(),
): List<Release> =
    releases
        .filter { it.year != null && it.year in years && !isReissue(it.title, tuning) }
        .distinctBy { it.id }
        .sortedByDescending { it.year }

internal fun isReissue(
    title: String,
    tuning: RadioTuning,
): Boolean {
    // "Album (Live)", "Album [Live at X]", "Album - Live", or just "Live"; not "Live and Let Die".
    if (LIVE_MARK.containsMatchIn(title) || title.trim().equals("live", ignoreCase = true)) return true
    val padded = " " + title.lowercase().replace(NON_ALNUM, " ").replace(SPACES, " ").trim() + " "
    return tuning.releaseSkipWords.any { " $it " in padded }
}

private val LIVE_MARK = Regex("""(?:[(\[]|\s[-–—]\s)\s*live\b""", RegexOption.IGNORE_CASE)
private val NON_ALNUM = Regex("""[^\p{L}\p{N}]""")
private val SPACES = Regex("""\s+""")
