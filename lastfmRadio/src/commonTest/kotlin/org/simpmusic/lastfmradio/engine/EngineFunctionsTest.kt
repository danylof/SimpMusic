package org.simpmusic.lastfmradio.engine

import org.simpmusic.lastfmradio.api.LastfmPeriod
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngineFunctionsTest {
    private val tuning = RadioTuning()
    private val a = ArtistKey.of("A")
    private val b = ArtistKey.of("B")
    private val c = ArtistKey.of("C")
    private val d = ArtistKey.of("D")

    private fun assertClose(
        expected: Double,
        actual: Double?,
        tolerance: Double = 1e-9,
    ) = assertTrue(actual != null && abs(expected - actual) <= tolerance, "expected $expected, got $actual")

    // §4.1

    @Test
    fun profileWeightsAreLogPlaysMixedOverPeriodsAndNormalised() {
        val charts =
            mapOf(
                LastfmPeriod.OVERALL to listOf(ArtistPlays("A", 99), ArtistPlays("b", 9)),
                LastfmPeriod.WEEK to listOf(ArtistPlays("B", 9)),
            )
        val lambdas = mapOf(LastfmPeriod.OVERALL to 0.3, LastfmPeriod.WEEK to 0.15)
        val profile = buildProfile(charts, lambdas)
        val rawA = 0.3 * ln(100.0)
        val rawB = 0.3 * ln(10.0) + 0.15 * ln(10.0)
        assertClose(rawA / (rawA + rawB), profile.weights[a])
        assertClose(rawB / (rawA + rawB), profile.weights[b])
        assertEquals(99L, profile.plays[a])
        assertEquals("B", profile.names[b], "periods are read in a fixed order, week first")
    }

    @Test
    fun aMissingPeriodStillGivesADistribution() {
        val profile = buildProfile(mapOf(LastfmPeriod.MONTH to listOf(ArtistPlays("A", 5))), tuning.periodWeights)
        assertClose(1.0, profile.weights[a])
        assertTrue(buildProfile(emptyMap(), tuning.periodWeights).isEmpty)
    }

    @Test
    fun mixBlendsLovedArtistsIntoTheSeeds() {
        val profile = TasteProfile(mapOf(a to 1.0), mapOf(a to 10L), mapOf(a to "A"))
        val seeds = mixSeedWeights(profile, listOf(TrackRef("B", "x"), TrackRef("B", "y")), lovedShare = 0.4)
        assertClose(0.6, seeds[a])
        assertClose(0.4, seeds[b])
        assertEquals(profile.weights, mixSeedWeights(profile, emptyList(), 0.4))
    }

    // §4.2

    @Test
    fun candidateScoresFollowTheSpecFormula() {
        val seeds = linkedMapOf(a to 0.6, b to 0.4)
        val firstHop =
            linkedMapOf(
                a to listOf(SimilarArtist("C", 1.0), SimilarArtist("B", 0.5)),
                b to listOf(SimilarArtist("C", 0.25)),
            )
        val secondHop = linkedMapOf(c to listOf(SimilarArtist("D", 0.8)))
        val s = candidateScores(seeds, firstHop, secondHop, gamma = 1.5, secondHopDamping = 0.35)
        assertClose(0.6, s[a])
        assertClose(0.4 + 0.6 * 0.5.pow(1.5), s[b])
        val sC = 0.6 * 1.0 + 0.4 * 0.25.pow(1.5)
        assertClose(sC, s[c])
        assertClose(0.35 * sC * 0.8.pow(1.5), s[d])
    }

    @Test
    fun secondHopExpandsTheBestUnexpandedFirstHopArtists() {
        val scores = mapOf(a to 1.0, b to 0.9, c to 0.5, d to 0.7)
        val firstHop = mapOf(a to listOf(SimilarArtist("B", 1.0), SimilarArtist("C", 1.0), SimilarArtist("D", 1.0)))
        assertEquals(listOf(b, d), secondHopSources(scores, firstHop, alreadyExpanded = setOf(a), count = 2))
    }

    // §4.3

    @Test
    fun popularityPenaltyIsRelativeToTheUsersBaseline() {
        assertEquals(1.0, popularityFactor(1_000_000, 1_000_000.0, alpha = 0.6, minRatio = 0.01))
        assertClose(0.5, popularityFactor(4_000_000, 1_000_000.0, alpha = 0.5, minRatio = 0.01))
        assertEquals(1.0, popularityFactor(5, 1_000_000.0, alpha = 0.0, minRatio = 0.01))
        assertEquals(1.0, popularityFactor(null, 1_000_000.0, alpha = 0.5, minRatio = 0.01))
        // The floor caps the boost for near-empty artist pages at (1 / 0.01)^α.
        assertClose(10.0, popularityFactor(1, 1_000_000.0, alpha = 0.5, minRatio = 0.01))
    }

    @Test
    fun referenceListenersIsTheMedian() {
        assertEquals(3.0, referenceListeners(listOf(5, 1, 3)))
        assertEquals(2.5, referenceListeners(listOf(4, 1, 3, 2)))
        assertNull(referenceListeners(emptyList()))
    }

    // §4.4

    @Test
    fun familiarityComesFromChartsOrUserPlaycount() {
        assertEquals(Familiarity.KNOWN, familiarityOf(chartPlays = 3, stats = null, minPlays = 1))
        assertEquals(Familiarity.KNOWN, familiarityOf(null, ArtistStats(100, 2), minPlays = 1))
        assertEquals(Familiarity.NEW, familiarityOf(null, ArtistStats(100, 0), minPlays = 1))
        assertEquals(Familiarity.NEW, familiarityOf(null, ArtistStats(100, 2), minPlays = 3))
        assertNull(familiarityOf(null, null, minPlays = 1), "unknown until artist.getInfo answers")
    }

    @Test
    fun precutSplitsTheBudgetByNewShare() {
        val scores = (0 until 20).associate { ArtistKey.of("k$it") to 20.0 - it } + (0 until 20).associate { ArtistKey.of("n$it") to 10.0 - it / 2.0 }
        val plays = (0 until 20).associate { ArtistKey.of("k$it") to 5L }
        val picked = precut(scores, plays, minPlays = 1, budget = 10, newShare = 0.8)
        assertEquals(2, picked.count { it.value.startsWith("k") })
        assertEquals(8, picked.count { it.value.startsWith("n") })
        // Fewer new candidates than their share: the rest of the budget goes to known ones.
        val fewNew = scores.filterKeys { it.value.startsWith("k") || it.value == "n0" }
        assertEquals(10, precut(fewNew, plays, minPlays = 1, budget = 10, newShare = 0.8).size)
    }

    @Test
    fun temperatureFlattensOrSharpensTheDraw() {
        fun candidate(score: Double) = Candidate(a, "A", score, null, Familiarity.KNOWN, score)
        val strong = candidate(0.8)
        val weak = candidate(0.2)
        fun ratio(tau: Double) = samplingWeight(strong, tau, 1.0) / samplingWeight(weak, tau, 1.0)
        assertClose(16.0, ratio(0.5))
        assertClose(4.0, ratio(1.0))
        assertClose(2.0, ratio(2.0))
        assertClose(0.5 * samplingWeight(strong, 2.0, 1.0), samplingWeight(strong, 2.0, 0.5))
    }

    // §4.5

    @Test
    fun trackWeightsFollowRankPlaysAndLoves() {
        val top = trackWeight(0, 0, false, StationKind.DISCOVERY, tuning)
        val tenth = trackWeight(9, 0, false, StationKind.DISCOVERY, tuning)
        assertClose(10.0.pow(-tuning.trackRankExponent), tenth / top)
        assertTrue(
            trackWeight(0, 500, false, StationKind.LIBRARY, tuning) < trackWeight(0, 2, false, StationKind.LIBRARY, tuning),
            "Library favours tracks played less",
        )
        assertEquals(top, trackWeight(0, 500, false, StationKind.DISCOVERY, tuning), "only Library looks at my plays")
        assertClose(tuning.lovedTrackBoost, trackWeight(3, 0, true, StationKind.MIX, tuning) / trackWeight(3, 0, false, StationKind.MIX, tuning))
    }

    @Test
    fun trackKeysMergeVersionsOfOneSong() {
        val plain = TrackKey.of("Boards of Canada", "Roygbiv")
        assertEquals(plain, TrackKey.of("boards  of canada", "Roygbiv (Remastered 2013)"))
        assertEquals(plain, TrackKey.of("Boards of Canada", "ROYGBIV - Live"))
        assertEquals(plain, TrackKey.of("Boards of Canada", "Roygbiv [Bonus]"))
        assertNotEquals(plain, TrackKey.of("Boards of Canada", "Olson"))
        assertEquals("пісня", TrackKey.of("Океан Ельзи", "Пісня!").title, "non-Latin titles survive normalisation")
    }

    // Sampling helpers

    @Test
    fun weightedSamplingMatchesTheWeights() {
        val random = Random(1)
        val weights = mapOf(a to 1.0, b to 2.0, c to 7.0, d to 0.0)
        val firsts = List(20_000) { random.weightedSampleWithoutReplacement(weights, 1).single() }
        assertClose(0.7, firsts.count { it == c } / 20_000.0, tolerance = 0.02)
        assertTrue(d !in firsts, "zero weight is never drawn")
        assertEquals(setOf(a, b, c), random.weightedSampleWithoutReplacement(weights, 5).toSet())
        assertEquals(-1, random.weightedIndex(doubleArrayOf(0.0, 0.0)))
    }

    // §4.6

    @Test
    fun libraryNeverFallsBackToNewArtists() {
        val rules = Random(1).slotRules(StationConfig(StationKind.LIBRARY), emptyList(), tuning)
        assertEquals(listOf(SlotRule(Familiarity.KNOWN, 12), SlotRule(Familiarity.KNOWN, 6)), rules)
    }

    @Test
    fun mixAllowsAtMostTwoNewTracksInARow() {
        val random = Random(1)
        val afterTwoNew = listOf(Familiarity.KNOWN, Familiarity.NEW, Familiarity.NEW)
        repeat(100) {
            assertEquals(Familiarity.KNOWN, random.slotRules(StationConfig(StationKind.MIX, newShare = 0.95), afterTwoNew, tuning).first().pool)
        }
        // Discovery has no such limit.
        val discoveryFirst = List(100) { random.slotRules(StationConfig(StationKind.DISCOVERY, newShare = 0.95), afterTwoNew, tuning).first().pool }
        assertTrue(discoveryFirst.count { it == Familiarity.NEW } > 80)
    }

    @Test
    fun slotsGoToTheNewPoolWithProbabilityD() {
        val random = Random(3)
        val station = StationConfig(StationKind.DISCOVERY, newShare = 0.8)
        val firsts = List(10_000) { random.slotRules(station, emptyList(), tuning).first() }
        assertClose(0.8, firsts.count { it.pool == Familiarity.NEW } / 10_000.0, tolerance = 0.02)
        // Relax spacing before switching pools.
        val rules = random.slotRules(station, emptyList(), tuning)
        assertEquals(listOf(12, 6, 12, 6), rules.map { it.spacing })
        assertEquals(rules[0].pool, rules[1].pool)
        assertNotEquals(rules[1].pool, rules[2].pool)
    }

    @Test
    fun withTheReleasedFilterTheOtherPoolComesBeforeRelaxedSpacing() {
        val station = StationConfig(StationKind.TAG, seedTag = "shoegaze", released = Released.RECENT)
        val rules = Random(3).slotRules(station, emptyList(), tuning)
        assertEquals(listOf(12, 12, 6, 6), rules.map { it.spacing })
        assertNotEquals(rules[0].pool, rules[1].pool)
        // d = 0 or 1 still never crosses pools.
        val library = Random(3).slotRules(StationConfig(StationKind.LIBRARY, released = Released.Y1990S), emptyList(), tuning)
        assertEquals(listOf(SlotRule(Familiarity.KNOWN, 12), SlotRule(Familiarity.KNOWN, 6)), library)
    }

    @Test
    fun spacingLooksBackExactlyTheWindow() {
        val history = listOf(a, b, c, d)
        assertTrue(!isSpaced(a, history, 4))
        assertTrue(isSpaced(a, history, 3))
        assertTrue(isSpaced(a, emptyList(), 12))
    }

    @Test
    fun balanceReportCountsWhatTheSpecAsksFor() {
        fun pick(
            artist: ArtistKey,
            title: String,
            familiarity: Familiarity,
            listeners: Long,
        ) = RadioPick(artist.value, title, null, artist, TrackKey(artist, title), familiarity, 1.0, listeners)
        val picks =
            listOf(
                pick(a, "1", Familiarity.KNOWN, 100),
                pick(b, "1", Familiarity.NEW, 200),
                pick(a, "2", Familiarity.KNOWN, 100),
                pick(a, "2", Familiarity.KNOWN, 100),
            )
        val report = balanceReport(picks, referenceListeners = 200.0, spacing = 2)
        assertEquals(2, report.distinctArtists)
        assertClose(0.25, report.newShare)
        assertClose(0.75, report.topArtistShare)
        assertClose(0.5, report.medianListenersRatio)
        assertEquals(2, report.spacingViolations)
        assertEquals(1, report.trackRepeats)
        assertClose(-(0.75 * ln(0.75) + 0.25 * ln(0.25)) / ln(2.0), report.artistEntropyBits)
    }
}
