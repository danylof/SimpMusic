package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.Release
import org.simpmusic.lastfmradio.engine.ReleaseCatalog
import org.simpmusic.lastfmradio.engine.Released
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.SyntheticCatalog
import org.simpmusic.lastfmradio.engine.SyntheticLibrary
import org.simpmusic.lastfmradio.engine.balanceReport
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Released filter end to end (SPEC §2 "Released"), on [SyntheticCatalog]'s traps. */
class ReleasedStationTest {
    private val clock = WallClock { 1_765_000_000_000L } // December 2025: Recent is 2024–2025

    private fun TestScope.session(
        station: StationConfig,
        lib: SyntheticLibrary,
        catalog: ReleaseCatalog?,
        seed: Long = 42,
    ) = RadioSession(station, lib, backgroundScope, RadioTuning(), Random(seed), clock, catalog = catalog)

    private suspend fun RadioSession.draw(n: Int): List<RadioPick> {
        prepare()
        val picks = mutableListOf<RadioPick>()
        while (picks.size < n) {
            val batch = nextPicks()
            assertTrue(batch.isNotEmpty(), "${station.kind} ${station.released} stalled after ${picks.size} picks")
            picks += batch
        }
        return picks.take(n)
    }

    private fun stations(lib: SyntheticLibrary) =
        listOf(
            StationConfig(StationKind.TAG, seedTag = lib.tagName(1), released = Released.RECENT),
            StationConfig(StationKind.DISCOVERY, released = Released.RECENT),
            StationConfig(StationKind.SIMILAR_ARTIST, seedArtist = lib.name(lib.profile.first()), released = Released.RECENT),
            StationConfig(StationKind.MIX, released = Released.Y1990S),
            StationConfig(StationKind.TAG, seedTag = lib.tagName(2), released = Released.Y2000S),
        )

    @Test
    fun everyPickIsFromAVerifiedOriginalReleaseInRange() =
        runTest {
            val lib = SyntheticLibrary()
            for (station in stations(lib)) {
                val catalog = SyntheticCatalog(lib)
                val years = station.released.years(2025)!!
                for (pick in session(station, lib, catalog).draw(80)) {
                    val match = assertNotNull(pick.match, "${station.kind}: a filtered pick must come with its recording")
                    val releaseId = match.videoId.substringBefore('#')
                    val (artist, release) = assertNotNull(catalog.releases[releaseId], "unknown release $releaseId")
                    val where = "${station.kind} ${station.released}: ${pick.artist} from ${release.title}"
                    assertEquals(ArtistKey.of(lib.name(artist)), pick.artistKey, "$where is another artist's")
                    assertTrue(release.year!! in years, "$where (${release.year})")
                    assertTrue(releaseId.startsWith("r-") || releaseId.startsWith("s-"), "$where is a reissue, live or a namesake's")
                    assertTrue(!catalog.isUnverifiable(artist), "$where: the artist couldn't be verified")
                }
            }
        }

    @Test
    fun theFilterKeepsSpacing() =
        runTest {
            val lib = SyntheticLibrary()
            for (station in stations(lib)) {
                val picks = session(station, lib, SyntheticCatalog(lib)).draw(80)
                val report = balanceReport(picks, null, RadioTuning().artistSpacing)
                assertEquals(0, report.spacingViolations, "${station.kind} ${station.released}: artist repeated within 12 tracks")
                assertEquals(0, report.trackRepeats, "${station.kind} ${station.released}: a track repeated")
            }
        }

    @Test
    fun anyNeverAsksTheCatalog() =
        runTest {
            val lib = SyntheticLibrary()
            val catalog = SyntheticCatalog(lib)
            val picks = session(StationConfig(StationKind.TAG, seedTag = lib.tagName(1)), lib, catalog).draw(60)
            assertTrue(catalog.calls.isEmpty(), "Any asked the catalogue: ${catalog.calls}")
            assertTrue(picks.all { it.match == null }, "Any picks go through the matcher")
        }

    @Test
    fun withoutACatalogAFilteredStationEndsInsteadOfGuessing() =
        runTest {
            val lib = SyntheticLibrary()
            val station = session(StationConfig(StationKind.DISCOVERY, released = Released.RECENT), lib, catalog = null)
            station.prepare()
            assertTrue(station.nextPicks().isEmpty())
        }

    @Test
    fun aFailedLookupLeavesTheArtistOut() =
        runTest {
            val lib = SyntheticLibrary()
            val failing =
                object : ReleaseCatalog {
                    override suspend fun artists(name: String) = null

                    override suspend fun tracks(release: Release) = null
                }
            val station = session(StationConfig(StationKind.TAG, seedTag = lib.tagName(1), released = Released.RECENT), lib, failing)
            station.prepare()
            assertNull(station.nextPicks().firstOrNull())
        }
}
