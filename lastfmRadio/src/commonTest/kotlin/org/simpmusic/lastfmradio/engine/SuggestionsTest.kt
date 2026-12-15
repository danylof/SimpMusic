package org.simpmusic.lastfmradio.engine

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Home panel's picks (SPEC §5.1): properties over many seeds, never exact names. */
class SuggestionsTest {
    private val tuning = RadioTuning()

    // All-time: a0 … a599, plays falling from 600 to 1. The quarter has a0 … a149; the week a0 … a29.
    private val overall = List(600) { ArtistPlays("a$it", (600 - it).toLong()) }
    private val quarter = overall.take(150)
    private val week = overall.take(30)

    private fun suggest(
        seed: Int,
        avoid: Collection<String> = emptySet(),
    ) = Random(seed).suggestArtists(week, quarter, overall, avoid.mapTo(HashSet()) { ArtistKey.of(it) })

    private fun index(name: String) = name.removePrefix("a").toInt()

    @Test
    fun eachKindGetsItsCountFromItsOwnChart() {
        repeat(200) { seed ->
            val s = suggest(seed)
            for (kind in listOf(s.recent, s.rediscover, s.random)) assertEquals(tuning.suggestPerKind, kind.size, "short kind in $s")
            for (a in s.recent) assertTrue(index(a) < tuning.suggestRecentPool, "recent $a isn't in the 3-month top 100")
            for (a in s.rediscover) {
                assertTrue(index(a) >= 150, "rediscover $a was played in the last 3 months")
                assertTrue(600 - index(a) >= tuning.suggestRediscoverMinPlays, "rediscover $a has too few plays")
            }
            for (a in s.random) assertTrue(index(a) < tuning.suggestRandomPool, "random $a is outside the top 500")
        }
    }

    @Test
    fun noArtistAppearsTwiceOnThePanel() {
        repeat(200) { seed ->
            val s = suggest(seed)
            assertEquals(s.artists.size, s.artists.toSet().size, "duplicates in $s")
        }
    }

    @Test
    fun rediscoverFavoursHeavierOldArtists() {
        // a150 (450 plays) should come up far more often than a500 (100 plays): draws are ∝ plays.
        val counts = List(2000) { index(suggest(it).rediscover.first()) }.groupingBy { it < 300 }.eachCount()
        assertTrue((counts[true] ?: 0) > (counts[false] ?: 0), "heavier half drawn ${counts[true]}, lighter half ${counts[false]}")
    }

    @Test
    fun recentReachesPastTheHeavyRotation() {
        // A steep quarter, plays ∝ 1/rank. ∝ √plays puts ~27% of draws on the top 10 (∝ plays would put ~56%).
        val steep = List(150) { ArtistPlays("a$it", 10_000L / (it + 1)) }
        val draws = List(2000) { index(Random(it).suggestArtists(emptyList(), steep, overall).recent.first()) }
        val topTen = draws.count { it < 10 }.toDouble() / draws.size
        assertTrue(topTen < 0.4, "top 10 took ${(topTen * 100).toInt()}% of Recent draws")
        assertTrue(draws.any { it >= 90 }, "Recent never reached the bottom of the pool")
    }

    @Test
    fun aRefreshAvoidsThePreviousPanelWhilePossible() {
        repeat(100) { seed ->
            val before = suggest(seed)
            val after = suggest(seed + 1000, avoid = before.artists)
            val repeated = after.artists.intersect(before.artists.toSet())
            assertTrue(repeated.isEmpty(), "a refresh repeated $repeated")
        }
    }

    @Test
    fun aShortChartGivesFewerCards() {
        val s = Random(1).suggestArtists(overall.take(2), overall.take(2), overall)
        assertEquals(setOf("a0", "a1"), s.recent.toSet())
        assertEquals(tuning.suggestPerKind, s.random.size)
    }

    @Test
    fun emptyChartsGiveNoCards() {
        val s = Random(1).suggestArtists(emptyList(), emptyList(), emptyList())
        assertTrue(s.artists.isEmpty())
    }
}
