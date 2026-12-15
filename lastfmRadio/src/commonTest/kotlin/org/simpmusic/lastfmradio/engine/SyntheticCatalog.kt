package org.simpmusic.lastfmradio.engine

import org.simpmusic.lastfmradio.match.MatchCandidate

/**
 * A made-up release catalogue over [SyntheticLibrary]'s artists, with the traps a real one has:
 *
 * - Artist i debuts in [debutYear] and releases an album every 4 years, six in all. Even-numbered
 *   artists also have a [LATEST_YEAR] single, so about half have something recent.
 * - Every artist has a remaster and a live album dated recently, which must never count, and a
 *   recent "appears on" sampler (Various Artists, one song of theirs), which must never play.
 * - [isNamesake] artists come back behind another artist of the same name, with other songs and
 *   only recent releases: picking it would be a guess.
 * - [isUnverifiable] artists are found, but their top songs share nothing with Last.fm's.
 *
 * A release's tracks mix two of the artist's Last.fm top tracks with songs Last.fm doesn't know.
 */
class SyntheticCatalog(
    private val lib: SyntheticLibrary,
    private val universeSize: Int = 800,
) : ReleaseCatalog {
    val calls = mutableMapOf<String, Int>()

    /** Every release by id, for checking picks: (artist index, release). */
    val releases: Map<String, Pair<Int, Release>> by lazy {
        buildMap {
            for (i in 0 until universeSize) for (artist in pagesOf(i)) for (r in artist.releases) put(r.id, i to r)
        }
    }

    fun debutYear(i: Int) = 1975 + (i * 7919) % 50

    fun isNamesake(i: Int) = i % 7 == 0

    fun isUnverifiable(i: Int) = i % 11 == 0

    override suspend fun artists(name: String): List<CatalogArtist> {
        calls["artists"] = (calls["artists"] ?: 0) + 1
        val i = (0 until universeSize).firstOrNull { ArtistKey.of(lib.name(it)) == ArtistKey.of(name) } ?: return emptyList()
        return pagesOf(i)
    }

    override suspend fun tracks(release: Release): ReleaseTracks? {
        calls["tracks"] = (calls["tracks"] ?: 0) + 1
        val (i, _) = releases[release.id] ?: return null
        val sampler = release.id.startsWith("ao-")
        val tracks =
            (0 until 5).map { k ->
                val title = if (k < 2) lib.title(i, (release.id.hashCode().mod(20) + k) % 50) else "Fresh ${release.id} $k"
                // The sampler's first track is the artist's own: only the release's credit gives it away.
                val by = if (sampler && k > 0) "Somebody Else $k" else lib.name(i)
                MatchCandidate(videoId = "${release.id}#$k", title = title, artists = listOf(by), durationSeconds = 200)
            }
        return ReleaseTracks(artists = listOf(if (sampler) "Various Artists" else lib.name(i)), tracks = tracks)
    }

    private fun pagesOf(i: Int): List<CatalogArtist> {
        val name = lib.name(i)
        val own =
            List(6) { j -> Release("r-$i-$j", "Album $i-$j", debutYear(i) + 4 * j, ReleaseKind.ALBUM) } +
                listOfNotNull(
                    if (i % 2 == 0) Release("s-$i", "Single $i", LATEST_YEAR, ReleaseKind.SINGLE) else null,
                    Release("re-$i", "Album $i-0 (Remastered)", LATEST_YEAR, ReleaseKind.ALBUM),
                    Release("live-$i", "Live at the Hall $i", LATEST_YEAR - 1, ReleaseKind.ALBUM),
                    Release("ao-$i", "Summer Sampler $i", LATEST_YEAR, ReleaseKind.ALBUM),
                )
        val songs = if (isUnverifiable(i)) listOf("Cover tune $i") else listOf(lib.title(i, 3), lib.title(i, 7))
        val real = CatalogArtist("UC-$i", name, songs, own)
        if (!isNamesake(i)) return listOf(real)
        val namesake =
            CatalogArtist("UC-ns-$i", name, listOf("Other band's hit $i"), listOf(Release("ns-$i", "Namesake $i", LATEST_YEAR, ReleaseKind.ALBUM)))
        return listOf(namesake, real)
    }

    companion object {
        /** The test clock's year (RadioSessionTest's 1 765 000 000 000 ms is December 2025). */
        const val LATEST_YEAR = 2025
    }
}
