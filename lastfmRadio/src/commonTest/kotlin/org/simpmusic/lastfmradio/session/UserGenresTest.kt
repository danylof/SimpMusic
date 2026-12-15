package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.api.LastfmPeriod
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.SyntheticLibrary
import org.simpmusic.lastfmradio.engine.tagKey
import kotlin.test.Test
import kotlin.test.assertTrue

/** The user's genres and the genres next to them, on the synthetic library's ring of tag arcs. */
class UserGenresTest {
    /**
     * Synthetic artists carry only their own arc's tag and the next one, so the neighbours inside the
     * user's arc add nothing new; real artists carry many tags. A wider neighbourhood reaches the
     * arcs on either side.
     */
    private val tuning = RadioTuning(nearbyArtists = 150)

    @Test
    fun nearbyGenresAreTheArcsBesideTheUsersOwn() =
        runTest {
            // The profile lies on artists 0–265, so the user's genres are tags 0–3 (tag 3 as artists
            // 200–265's second tag). The ring wraps, so the arcs beside them are tags 7 and 4.
            val lib = SyntheticLibrary()
            val own = lib.genresOf(lib.topArtists(LastfmPeriod.OVERALL, tuning.topArtistsPerPeriod), tuning)
            val nearby = lib.nearbyGenresOf(lib.libraryArtists(tuning.libraryChartLimit, tuning.libraryChartPages), own, tuning)
            assertTrue(own.toSet() == (0..3).map(lib::tagName).toSet(), "own genres: $own")
            assertTrue(nearby.isNotEmpty() && nearby.none { tagKey(it) in own.map(::tagKey) }, "nearby $nearby, own $own")
            assertTrue(nearby.first() in listOf(lib.tagName(7), lib.tagName(4)), "strongest nearby genre ${nearby.first()} of $nearby")
        }
}
