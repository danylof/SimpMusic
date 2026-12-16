package org.simpmusic.lastfmradio.match

import com.maxrave.logger.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.Json
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.api.ResponseCache
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.normalizeTitle
import kotlin.math.abs
import kotlin.math.max

private const val TAG = "LfmRadio"
internal const val DAY_MILLIS = 24L * 60 * 60 * 1000

/**
 * One YouTube Music search result, reduced to what matching and the queue need.
 *
 * Lives here rather than as upstream's `Track`, so this module stays free of core types. `core/data`
 * converts in both directions.
 */
@Serializable
data class MatchCandidate(
    val videoId: String,
    val title: String,
    val artists: List<String>,
    /** YouTube channel ids parallel to [artists]; "" where unknown. */
    val artistIds: List<String> = emptyList(),
    val durationSeconds: Int? = null,
    /** `MUSIC_VIDEO_TYPE_ATV` (official audio), `_OMV` (official video), `_UGC` (upload), or unknown. */
    val videoType: String? = null,
    val album: String? = null,
    val thumbnailUrl: String? = null,
)

/** Finds the YouTube Music recording of a pick, or null to skip it (SPEC §3.3). */
fun interface TrackMatcher {
    suspend fun match(pick: RadioPick): MatchCandidate?
}

/** A YouTube Music song search. Null means the search did not complete, which is never cached. */
fun interface CandidateSearch {
    suspend fun search(query: String): List<MatchCandidate>?
}

/**
 * [bestMatch] over one search per pick, with resolved and definitely-unmatched picks cached for
 * [RadioTuning.matchCacheDays], so a repeat pick costs nothing.
 *
 * [cache] must be its own instance on its own directory, not the Last.fm response cache: the cache
 * locks per instance, and the two key spaces should never mix.
 */
class CachingTrackMatcher(
    private val search: CandidateSearch,
    private val cache: ResponseCache,
    private val tuning: RadioTuning = RadioTuning(),
    private val clock: WallClock = WallClock.System,
) : TrackMatcher {
    override suspend fun match(pick: RadioPick): MatchCandidate? {
        val key = "match|${pick.trackKey.artist.value}|${pick.trackKey.title}"
        val ttl = tuning.matchCacheDays * DAY_MILLIS
        cache.get(key)?.takeIf { clock.nowMillis() - it.storedAtMillis < ttl }?.let { cached ->
            runCatching { return json.decodeFromString(NULLABLE, cached.body) }
        }
        // A failed search is not an answer: skip the pick now and search again next time.
        val candidates = search.search("${pick.title} ${pick.artist}") ?: return null
        val best = bestMatch(pick.artist, pick.title, pick.durationSeconds, candidates, tuning)
        if (best == null) Logger.d(TAG, "No safe YouTube match for ${pick.artist} – ${pick.title}")
        cache.put(key, json.encodeToString(NULLABLE, best))
        return best
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val NULLABLE = MatchCandidate.serializer().nullable
    }
}

/**
 * The candidate that is the pick's recording, or null; never the top result by default (SPEC §3.3).
 *
 * A candidate must pass all four rules:
 * - the pick's artist is one of its artists;
 * - the titles are close;
 * - it names no version that the Last.fm title doesn't;
 * - its length fits, when both lengths are known.
 *
 * Among those that pass, official audio beats official video beats uploads, then the closer title
 * wins, then YouTube's own order.
 */
fun bestMatch(
    artist: String,
    title: String,
    durationSeconds: Int?,
    candidates: List<MatchCandidate>,
    tuning: RadioTuning = RadioTuning(),
): MatchCandidate? {
    val wantTitle = matchTitle(title)
    val allowedVersions = versionWords(title, tuning)
    return candidates
        .withIndex()
        .mapNotNull { (index, candidate) ->
            if (!isCredited(artist, candidate)) return@mapNotNull null
            val similarity = tokenSetRatio(wantTitle, matchTitle(candidate.title))
            if (similarity < tuning.matchTitleSimilarity) return@mapNotNull null
            if (!allowedVersions.containsAll(versionWords(candidate.title, tuning))) return@mapNotNull null
            if (!durationFits(durationSeconds, candidate.durationSeconds, tuning)) return@mapNotNull null
            Ranked(candidate, typeRank(candidate.videoType), similarity, index)
        }.minWithOrNull(compareBy<Ranked>({ it.typeRank }, { -it.similarity }, { it.index }))
        ?.candidate
}

private class Ranked(
    val candidate: MatchCandidate,
    val typeRank: Int,
    val similarity: Double,
    val index: Int,
)

private fun typeRank(videoType: String?): Int =
    when (videoType) {
        "MUSIC_VIDEO_TYPE_ATV" -> 0
        "MUSIC_VIDEO_TYPE_OMV" -> 1
        "MUSIC_VIDEO_TYPE_UGC" -> 3
        else -> 2
    }

internal fun durationFits(
    wanted: Int?,
    actual: Int?,
    tuning: RadioTuning,
): Boolean {
    if (wanted == null || actual == null || wanted <= 0 || actual <= 0) return true
    return abs(wanted - actual) <= max(wanted * tuning.matchDurationRatio, tuning.matchDurationSeconds.toDouble())
}

/** The reject words a title contains, matched as whole words ("live" is not in "olive"). */
internal fun versionWords(
    title: String,
    tuning: RadioTuning,
): Set<String> {
    val padded = " " + title.lowercase().replace(NON_ALNUM, " ").replace(SPACES, " ").trim() + " "
    return tuning.matchRejectWords.filter { " $it " in padded }.toSet()
}

/** The base title as words: brackets, " - …" suffixes and a featured-artist part removed. */
internal fun matchTitle(title: String): String =
    foldDiacritics(normalizeTitle(title))
        .split(' ')
        .filter { it.isNotEmpty() }
        .takeWhile { it !in FEATURING }
        .joinToString(" ")

/** One artist name in comparable form: case, diacritics, "&"/"and", "feat." and a leading "the". */
internal fun matchArtist(name: String): String {
    val words =
        foldDiacritics(name.lowercase())
            .replace("&", " and ")
            .replace(NON_ALNUM, " ")
            .split(' ')
            .filter { it.isNotEmpty() }
            .takeWhile { it !in FEATURING }
    return (if (words.size > 1 && words.first() == "the") words.drop(1) else words).joinToString(" ")
}

/**
 * The names a YouTube credit stands for: the whole credit, and its parts when it joins several
 * artists in one string ("Daft Punk & Pharrell Williams").
 */
internal fun creditNames(credit: String): Set<String> =
    (listOf(credit) + credit.split(CREDIT_SEPARATORS)).map(::matchArtist).filter { it.isNotEmpty() }.toSet()

/** Whether [artist] is among [candidate]'s credits, by the matcher's first rule. */
fun isCredited(
    artist: String,
    candidate: MatchCandidate,
): Boolean = isCredited(artist, candidate.artists)

/** Whether [artist] is among [credits] (each one a name, or several joined: "A & B"). */
fun isCredited(
    artist: String,
    credits: List<String>,
): Boolean {
    val want = matchArtist(artist)
    return credits.any { credit -> want in creditNames(credit) }
}

/**
 * Token-set ratio, the fuzzywuzzy measure SPEC §3.3 names. Shared words are compared once, and
 * each title's extra words are compared on their own. One title being a subset of the other scores 1,
 * which is why version words are checked separately.
 */
internal fun tokenSetRatio(
    a: String,
    b: String,
): Double {
    val left = a.split(' ').filter { it.isNotEmpty() }.toSet()
    val right = b.split(' ').filter { it.isNotEmpty() }.toSet()
    if (left.isEmpty() || right.isEmpty()) return 0.0
    val shared = (left intersect right).sorted().joinToString(" ")
    val withLeft = (shared + " " + (left - right).sorted().joinToString(" ")).trim()
    val withRight = (shared + " " + (right - left).sorted().joinToString(" ")).trim()
    return maxOf(similarity(shared, withLeft), similarity(shared, withRight), similarity(withLeft, withRight))
}

/** 1 − Levenshtein distance / longer length. */
private fun similarity(
    a: String,
    b: String,
): Double {
    if (a.isEmpty() && b.isEmpty()) return 1.0
    if (a.isEmpty() || b.isEmpty()) return 0.0
    var previous = IntArray(b.length + 1) { it }
    var current = IntArray(b.length + 1)
    for (i in 1..a.length) {
        current[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
        }
        val swap = previous
        previous = current
        current = swap
    }
    return 1.0 - previous[b.length].toDouble() / max(a.length, b.length)
}

// Common-module code has no java.text.Normalizer, so Latin letters are folded by table: the first
// letter of each group is what the others become. Other scripts pass through unchanged.
private val DIACRITICS: Map<Char, Char> =
    listOf(
        "aàáâãäåāăą",
        "cçćč",
        "dďđ",
        "eèéêëēėęě",
        "iìíîïīįı",
        "lł",
        "nñńň",
        "oòóôõöøōő",
        "rř",
        "sśšşß",
        "tť",
        "uùúûüūůűų",
        "yýÿ",
        "zžźż",
    ).flatMap { group -> group.drop(1).map { it to group[0] } }.toMap()

private fun foldDiacritics(text: String): String = buildString(text.length) { text.forEach { append(DIACRITICS[it] ?: it) } }

private val FEATURING = setOf("feat", "ft", "featuring")
private val NON_ALNUM = Regex("""[^\p{L}\p{N}]""")
private val SPACES = Regex("""\s+""")
private val CREDIT_SEPARATORS = Regex("""\s*(?:,|&|\band\b|\bx\b|\bwith\b)\s*""", RegexOption.IGNORE_CASE)
