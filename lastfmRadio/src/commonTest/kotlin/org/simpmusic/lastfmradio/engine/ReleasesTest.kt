package org.simpmusic.lastfmradio.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Released filter's pure parts (SPEC §2 "Released"). */
class ReleasesTest {
    private val tuning = RadioTuning()
    private val dayMillis = 86_400_000L

    @Test
    fun yearOfAgreesWithCountingDays() {
        // Independent of the civil-from-days arithmetic: walk the calendar a year at a time.
        var jan1 = -70L * 365 - 17 // 1900-01-01: 70 years before 1970, 17 of them leap (1904 … 1968)
        for (year in 1900..2100) {
            val length = if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 366 else 365
            assertEquals(year, yearOf(jan1 * dayMillis), "1 January $year")
            assertEquals(year, yearOf((jan1 + length) * dayMillis - 1), "last millisecond of $year")
            jan1 += length
        }
    }

    @Test
    fun yearOfKnownInstants() {
        assertEquals(1970, yearOf(0))
        assertEquals(1969, yearOf(-1))
        assertEquals(2000, yearOf(951_782_400_000)) // 2000-02-29T00:00Z
        assertEquals(1999, yearOf(946_684_799_999)) // 1999-12-31T23:59:59.999Z
    }

    @Test
    fun presetsCoverTheirYears() {
        assertNull(Released.ANY.years(2026))
        assertEquals(2025..2026, Released.RECENT.years(2026))
        assertEquals(2010..2019, Released.Y2010S.years(2026))
        assertTrue(1979 in Released.EARLIER.years(2026)!!)
        assertFalse(1980 in Released.EARLIER.years(2026)!!)
        // The decades and Earlier tile the years without gaps or overlaps.
        val decades = Released.entries - Released.ANY - Released.RECENT
        for (year in 1900..2029) assertEquals(1, decades.count { year in it.years(2026)!! }, "year $year")
    }

    @Test
    fun reissuesCompilationsAndLiveAlbumsAreSkipped() {
        for (title in listOf(
            "Abbey Road (Remastered 2019)", "Rumours (Super Deluxe Edition)", "Greatest Hits", "The Best Of",
            "Live at Leeds", "Hits (Live)", "Album [Live in Berlin]", "Tour - Live", "Live", "MTV Unplugged",
            "B-Sides and Rarities", "iTunes Session (2010)", "kisses (Remixes)", "Song (Someone's Remix)",
        )) {
            assertTrue(isReissue(title, tuning), "\"$title\" should be skipped")
        }
        for (title in listOf("Alive at Last", "Live and Let Die", "Deliverance", "Olive", "Remain in Light")) {
            assertFalse(isReissue(title, tuning), "\"$title\" is a release of its own")
        }
    }

    @Test
    fun releasesInKeepsDatedOriginalsInRangeNewestFirst() {
        val releases =
            listOf(
                Release("a", "First", 2019, ReleaseKind.ALBUM),
                Release("b", "Second", 2024, ReleaseKind.ALBUM),
                Release("c", "First (Remastered)", 2025, ReleaseKind.ALBUM),
                Release("d", "Undated", null, ReleaseKind.SINGLE),
                Release("e", "Single", 2025, ReleaseKind.SINGLE),
                Release("e", "Single", 2025, ReleaseKind.SINGLE),
            )
        assertEquals(listOf("e", "b"), releasesIn(releases, 2024..2025, tuning).map { it.id })
    }

    @Test
    fun theArtistMustShareASongNotJustAName() {
        val lastfm = listOf("Words", "Monument")
        val namesake = CatalogArtist("x", "Low", topSongs = listOf("Something Else"), releases = emptyList())
        val real = CatalogArtist("y", "Low", topSongs = listOf("Monument (Official Audio)", "Lullaby"), releases = emptyList())
        val other = CatalogArtist("z", "Lowe", topSongs = listOf("Words"), releases = emptyList())

        assertEquals("y", verifiedArtist("Low", listOf(namesake, real), lastfm)?.id)
        assertNull(verifiedArtist("Low", listOf(namesake, other), lastfm), "nothing verifiable: no guess")
        assertNull(verifiedArtist("Low", listOf(real), emptyList()), "no Last.fm titles to check against")
    }
}
