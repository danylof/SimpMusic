package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.Familiarity
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.SyntheticLibrary
import org.simpmusic.lastfmradio.engine.TrackKey
import org.simpmusic.lastfmradio.engine.balanceReport
import org.simpmusic.lastfmradio.engine.referenceListeners
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * Property tests from SPEC §6.1 on a synthetic graph with a seeded Random. They assert properties of
 * the output (spacing, shares, monotonicity), never exact sequences, so retuning doesn't break them.
 */
class RadioSessionTest {
    private val clock = WallClock { 1_765_000_000_000L }
    private val library = StationConfig(StationKind.LIBRARY)
    private val mix = StationConfig(StationKind.MIX)
    private val discovery = StationConfig(StationKind.DISCOVERY)

    private fun similarTo(lib: SyntheticLibrary) = StationConfig(StationKind.SIMILAR_ARTIST, seedArtist = lib.name(lib.profile.first()))

    /** Tag 1 is artists 100–199: a mix of profile artists and artists the user never played. */
    private fun tag(
        lib: SyntheticLibrary,
        alpha: Double = StationConfig.DEFAULT_ALPHA,
    ) = StationConfig(StationKind.TAG, popularityAlpha = alpha, seedTag = lib.tagName(1))

    private fun TestScope.session(
        station: StationConfig,
        lib: SyntheticLibrary,
        seed: Long = 42,
        tuning: RadioTuning = RadioTuning(),
    ) = RadioSession(station, lib, backgroundScope, tuning, Random(seed), clock)

    private suspend fun RadioSession.draw(n: Int): List<RadioPick> {
        prepare()
        val picks = mutableListOf<RadioPick>()
        while (picks.size < n) {
            val batch = nextPicks()
            assertTrue(batch.isNotEmpty(), "${station.kind} stalled after ${picks.size} picks")
            picks += batch
        }
        return picks.take(n)
    }

    @Test
    fun noArtistRepeatsWithinTheSpacingWindow() =
        runTest {
            val lib = SyntheticLibrary()
            for (station in listOf(library, mix, discovery, similarTo(lib), tag(lib))) {
                val report = balanceReport(session(station, lib).draw(500), null, RadioTuning().artistSpacing)
                assertEquals(0, report.spacingViolations, "${station.kind}: artist repeated within 12 tracks")
                assertEquals(0, report.trackRepeats, "${station.kind}: a track repeated")
            }
        }

    @Test
    fun libraryPlaysOnlyKnownArtists() =
        runTest {
            val lib = SyntheticLibrary()
            val picks = session(library, lib).draw(300)
            assertTrue(picks.all { it.familiarity == Familiarity.KNOWN })
            assertTrue(picks.all { lib.isKnown(it.artistKey) }, "a Library pick is an artist the user never played")
            assertNull(lib.calls["similarArtists"], "Library doesn't need the similarity graph")
        }

    @Test
    fun discoveryIsMostlyNewArtists() =
        runTest {
            // One library page leaves some played artists to artist.getInfo, which must still catch them.
            for (tuning in listOf(RadioTuning(), RadioTuning(libraryChartPages = 1))) {
                val lib = SyntheticLibrary()
                val picks = session(discovery, lib, tuning = tuning).draw(300)
                val newShare = picks.count { it.familiarity == Familiarity.NEW } / picks.size.toDouble()
                assertTrue(newShare >= 0.70, "new share $newShare < 0.70")
                val mislabelled = picks.filter { it.familiarity == Familiarity.NEW && lib.isKnown(it.artistKey) }
                assertTrue(mislabelled.isEmpty(), "artists the user has played were labelled new: $mislabelled")
            }
        }

    @Test
    fun noArtistDominatesTwoHundredPicks() =
        runTest {
            val lib = SyntheticLibrary(profileSize = 60)
            for (station in listOf(library, mix, discovery)) {
                val report = balanceReport(session(station, lib).draw(200), null, RadioTuning().artistSpacing)
                assertTrue(report.topArtistShare <= 0.05, "${station.kind}: top artist share ${report.topArtistShare}")
            }
        }

    @Test
    fun raisingAlphaLowersMedianListeners() =
        runTest {
            val lib = SyntheticLibrary()
            for (kind in listOf(StationKind.MIX, StationKind.DISCOVERY)) {
                val medians =
                    listOf(0.0, 0.3, 0.6).map { alpha ->
                        val picks = session(StationConfig(kind, popularityAlpha = alpha), lib).draw(300)
                        referenceListeners(picks.mapNotNull { it.listeners })!!
                    }
                assertTrue(medians[0] > medians[1] && medians[1] > medians[2], "$kind medians by α: $medians")
            }
        }

    @Test
    fun recentlyScrobbledTracksNeverPlay() =
        runTest {
            val lib = SyntheticLibrary()
            val recent = lib.recent.map { TrackKey.of(it.artist, it.title) }.toSet()
            for (station in listOf(library, mix, discovery, similarTo(lib), tag(lib))) {
                val hits = session(station, lib).draw(300).filter { it.trackKey in recent }
                assertTrue(hits.isEmpty(), "${station.kind} played recent scrobbles: $hits")
            }
        }

    @Test
    fun sameSeedGivesTheSameStation() =
        runTest {
            val lib = SyntheticLibrary()
            val first = session(discovery, lib, seed = 9).draw(100)
            val second = session(discovery, lib, seed = 9).draw(100)
            assertEquals(first, second)
        }

    @Test
    fun similarToStaysInTheSeedsNeighbourhood() =
        runTest {
            val lib = SyntheticLibrary()
            val seed = lib.profile.first()
            val firstHop = lib.similarOf(seed)
            val reachable =
                buildSet {
                    add(ArtistKey.of(lib.name(seed)))
                    for (n in firstHop) {
                        add(ArtistKey.of(n.name))
                        val index = n.name.removePrefix("Artist ").toInt()
                        lib.similarOf(index).forEach { add(ArtistKey.of(it.name)) }
                    }
                }
            val outside = session(similarTo(lib), lib).draw(200).filter { it.artistKey !in reachable }
            assertTrue(outside.isEmpty(), "picks outside two hops of the seed: $outside")
        }

    @Test
    fun aTagStationStaysOnItsTag() =
        runTest {
            val lib = SyntheticLibrary()
            val picks = session(tag(lib), lib).draw(300)
            val offTag = picks.filter { lib.tagOf(it.artist.removePrefix("Artist ").toInt()) != 1 }
            assertTrue(offTag.isEmpty(), "picks off the tag: $offTag")
            assertNull(lib.calls["similarArtists"], "a Tag station doesn't need the similarity graph")
        }

    @Test
    fun aTagStationKeepsItsNewArtistShare() =
        runTest {
            val lib = SyntheticLibrary()
            for (d in listOf(0.3, 0.7)) {
                val station = StationConfig(StationKind.TAG, newShare = d, seedTag = lib.tagName(1))
                val picks = session(station, lib).draw(300)
                val newShare = picks.count { it.familiarity == Familiarity.NEW } / picks.size.toDouble()
                assertTrue(newShare in (d - 0.1)..(d + 0.1), "d = $d: new share $newShare")
                val mislabelled = picks.filter { (it.familiarity == Familiarity.NEW) == lib.isKnown(it.artistKey) }
                assertTrue(mislabelled.isEmpty(), "d = $d: known/new mislabelled: $mislabelled")
            }
        }

    @Test
    fun raisingAlphaLowersMedianListenersOnATagStation() =
        runTest {
            val lib = SyntheticLibrary()
            val medians =
                listOf(0.0, 0.3, 0.6).map { alpha ->
                    referenceListeners(session(tag(lib, alpha), lib).draw(300).mapNotNull { it.listeners })!!
                }
            assertTrue(medians[0] > medians[1] && medians[1] > medians[2], "TAG medians by α: $medians")
        }

    @Test
    fun anUnknownTagEndsEmptyInsteadOfStalling() =
        runTest {
            val lib = SyntheticLibrary()
            val session = session(StationConfig(StationKind.TAG, seedTag = "no such tag"), lib)
            assertTrue(session.nextPicks().isEmpty())
        }

    @Test
    fun aTagStationStartsQuickly() =
        runTest {
            val lib = SyntheticLibrary(callDelay = 250.milliseconds)
            val session = session(tag(lib), lib)
            assertEquals(1, session.nextPicks(1).size)
            assertTrue(testScheduler.currentTime <= 3_000, "first track after ${testScheduler.currentTime} ms")
        }

    @Test
    fun firstTrackArrivesBeforeTheExpansionFinishes() =
        runTest {
            // 250 ms per call is roughly what the 4 req/s limiter allows.
            val lib = SyntheticLibrary(callDelay = 250.milliseconds)
            val session = session(discovery, lib)
            val first = session.nextPicks(1)
            assertEquals(1, first.size)
            assertTrue(testScheduler.currentTime <= 3_000, "first track after ${testScheduler.currentTime} ms")
            assertTrue(!session.isExpanded, "expected the expansion to still be running")
        }

    @Test
    fun laterBatchesDoNotWaitForTheWholeExpansion() =
        runTest {
            // The first live run's bug: every batch after the first waited for the full expansion
            // (minutes against the real API), so a song radio ran dry after one pick.
            val lib = SyntheticLibrary(callDelay = 250.milliseconds)
            val session = session(similarTo(lib), lib)
            assertTrue(session.nextPicks(1).isNotEmpty())
            assertTrue(session.nextPicks().isNotEmpty(), "second batch came back empty")
            assertTrue(!session.isExpanded, "second batch waited for the whole expansion (${testScheduler.currentTime} ms)")
        }

    /**
     * A user who has played a little of most artists near their taste, as real libraries do: 600 of
     * the 740 artists outside the profile, 500 of them visible only in a deep all-time chart. 250 ms
     * per call keeps the expansion running while the first picks are drawn, as in the app.
     */
    private fun dabbler() =
        SyntheticLibrary(callDelay = 250.milliseconds, lightlyPlayedCount = 600, chartedLightly = 500)

    /** Draws the way the app does: straight away, while the expansion is still running. */
    private suspend fun RadioSession.drawLive(
        n: Int,
        resolve: (RadioPick) -> Boolean = { true },
    ): List<RadioPick> {
        val picks = mutableListOf<RadioPick>()
        while (picks.size < n) {
            val batch = nextBatch { pick -> pick.takeIf(resolve) }.map { it.pick }
            assertTrue(batch.isNotEmpty(), "${station.kind} stalled after ${picks.size} picks")
            picks += batch
        }
        return picks.take(n)
    }

    @Test
    fun aDiscoveryOpenerIsNewWithProbabilityD() =
        runTest {
            val station = StationConfig(StationKind.DISCOVERY, newShare = 0.8)
            val openers = (1L..40L).map { seed -> session(station, dabbler(), seed).nextPicks(1).single() }
            val newShare = openers.count { it.familiarity == Familiarity.NEW } / openers.size.toDouble()
            assertTrue(newShare in 0.6..0.95, "new share of 40 openers at d = 0.8: $newShare")
        }

    @Test
    fun theWarmUpKeepsSpacingAndTheNewShare() =
        runTest {
            val station = StationConfig(StationKind.DISCOVERY, newShare = 0.9, temperature = 2.0)
            val picks =
                (1L..5L).flatMap { seed ->
                    val lib = dabbler()
                    val drawn = session(station, lib, seed).drawLive(30)
                    val report = balanceReport(drawn, null, RadioTuning().artistSpacing)
                    assertEquals(0, report.spacingViolations, "seed $seed: artist repeated within 12 tracks")
                    val mislabelled = drawn.filter { (it.familiarity == Familiarity.NEW) == lib.isKnown(it.artistKey) }
                    assertTrue(mislabelled.isEmpty(), "seed $seed: known/new mislabelled: $mislabelled")
                    drawn
                }
            val knownShare = picks.count { it.familiarity == Familiarity.KNOWN } / picks.size.toDouble()
            assertTrue(knownShare <= 0.25, "known share of the first 30 picks at d = 0.9: $knownShare")
        }

    @Test
    fun anAllNewDiscoveryStartsQuicklyDespitePoorMatches() =
        runTest {
            val station = StationConfig(StationKind.DISCOVERY, newShare = 1.0, temperature = 2.0)
            // Two in three picks find no acceptable YouTube Music match, as with very obscure artists.
            val matches = { pick: RadioPick -> pick.title.hashCode().mod(3) == 0 }
            for (seed in 1L..5L) {
                val session = session(station, dabbler(), seed)
                val started = testScheduler.currentTime
                assertEquals(1, session.drawLive(1, matches).size)
                val waited = testScheduler.currentTime - started
                assertTrue(waited <= 3_000, "seed $seed: first track after $waited ms")
                val picks = session.drawLive(50, matches)
                assertTrue(picks.all { it.familiarity == Familiarity.NEW }, "seed $seed: a known artist at d = 1")
                assertEquals(0, balanceReport(picks, null, RadioTuning().artistSpacing).spacingViolations, "seed $seed")
            }
        }

    @Test
    fun rejectedMatchesAreRedrawnAndNeverQueued() =
        runTest {
            val lib = SyntheticLibrary()
            val session = session(mix, lib)
            session.prepare()
            // Pretend YouTube Music has no acceptable match for any artist's most popular track.
            val batches = List(20) { session.nextBatch { pick -> if (pick.title.endsWith("-0")) null else pick.title } }
            assertTrue(batches.all { it.size == RadioTuning().batchSize }, "batches came back short")
            assertTrue(batches.flatten().none { it.pick.title.endsWith("-0") })
        }

    @Test
    fun quickSkipsMakeAnArtistRarer() =
        runTest {
            val lib = SyntheticLibrary()
            val control = session(mix, lib).draw(300)
            val (topArtist, count) = control.groupingBy { it.artistKey }.eachCount().maxBy { it.value }
            val skipped = session(mix, lib)
            skipped.prepare()
            val pick = control.first { it.artistKey == topArtist }
            repeat(3) { skipped.onSkipped(pick, listenedSeconds = 5) }
            val after = skipped.draw(300).count { it.artistKey == topArtist }
            assertTrue(after * 2 < count, "$topArtist: $count picks before three quick skips, $after after")
        }

    @Test
    fun slowSkipsChangeNothing() =
        runTest {
            val lib = SyntheticLibrary()
            val control = session(mix, lib).draw(100)
            val skipped = session(mix, lib)
            skipped.prepare()
            skipped.onSkipped(control.first(), listenedSeconds = 90)
            assertEquals(control, skipped.draw(100))
        }

    @Test
    fun aTinyLibraryNeverStalls() =
        runTest {
            val lib = SyntheticLibrary(profileSize = 3, tracksPerArtist = 50)
            val session = session(library, lib)
            session.prepare()
            repeat(15) { assertTrue(session.nextPicks().isNotEmpty(), "batch ${it + 1} was empty") }
        }
}
