package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.SyntheticLibrary
import org.simpmusic.lastfmradio.engine.balanceReport
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Restart support (SPEC §3.4) and the skip rule behind session feedback (§4.7). */
class SavedStationTest {
    private val clock = WallClock { 1_765_000_000_000L }
    private val tuning = RadioTuning()

    private fun TestScope.session(
        station: StationConfig,
        lib: SyntheticLibrary,
        seed: Long,
        restored: List<RadioPick> = emptyList(),
    ) = RadioSession(station, lib, backgroundScope, tuning, Random(seed), clock, restored)

    private suspend fun RadioSession.draw(n: Int): List<RadioPick> {
        prepare()
        val picks = mutableListOf<RadioPick>()
        while (picks.size < n) picks += nextPicks().also { assertTrue(it.isNotEmpty(), "stalled") }
        return picks.take(n)
    }

    @Test
    fun aRestoredStationNeitherRepeatsTracksNorBreaksSpacingAcrossTheRestart() =
        runTest {
            val lib = SyntheticLibrary()
            val stations =
                listOf(
                    StationConfig(StationKind.MIX),
                    StationConfig(StationKind.DISCOVERY),
                    StationConfig(StationKind.TAG, seedTag = lib.tagName(1)),
                )
            for (station in stations) {
                val before = session(station, lib, seed = 1).draw(200)
                val saved = SavedStation.decode(SavedStation.of(station, before, tuning).encode())!!
                assertEquals(station, saved.config())
                // A different seed: after a restart the draws needn't continue the old sequence.
                val after = session(saved.config()!!, lib, seed = 2, restored = saved.picks()).draw(200)

                val report = balanceReport(before + after, null, tuning.artistSpacing)
                assertEquals(0, report.trackRepeats, "${station.kind}: a track repeated after the restart")
                assertEquals(0, report.spacingViolations, "${station.kind}: an artist repeated across the restart")
            }
        }

    @Test
    fun onlyTheMostRecentPicksAreSaved() {
        val many = List(tuning.savedHistoryLimit + 50) { i -> SavedPick("Artist $i", "Song $i", org.simpmusic.lastfmradio.engine.Familiarity.NEW) }
        val station = SavedStation(StationKind.DISCOVERY, 0.8, 0.25, 1.0, history = many)
        val resaved = SavedStation.of(station.config()!!, station.picks(), tuning)
        assertEquals(tuning.savedHistoryLimit, resaved.history.size)
        assertEquals("Artist ${many.size - 1}", resaved.history.last().artist)
    }

    @Test
    fun unreadableOrOutOfRangeStateIsDropped() {
        assertNull(SavedStation.decode(null))
        assertNull(SavedStation.decode("{not json"))
        // Library must have a zero new-artist share; a hand-edited 0.5 no longer passes.
        assertNull(SavedStation(StationKind.LIBRARY, 0.5, 0.25, 1.0).config())
    }

    @Test
    fun aTrackLeftBeforeItsEndIsAnEarlyExit() {
        assertTrue(isEarlyExit(12_000, 240, tuning))
        assertTrue(isEarlyExit(200_000, 240, tuning)) // left early, though after 30 s: onSkipped ignores it
        assertFalse(isEarlyExit(238_000, 240, tuning)) // within the 3 s end slack: it finished
        assertFalse(isEarlyExit(20_000, 20, tuning)) // a 20 s track that played out
        assertTrue(isEarlyExit(5_000, null, tuning))
    }
}
