package org.simpmusic.lastfmradio.engine

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Home panel's picks (SPEC §5.1): properties over many seeds, never exact names. */
class SuggestionsTest {
    // All-time: a0 … a599, plays falling from 600 to 1. The quarter has a0 … a99; the week a0 … a29.
    private val overall = List(600) { ArtistPlays("a$it", (600 - it).toLong()) }
    private val quarter = overall.take(100)
    private val week = overall.take(30)

    private fun suggest(
        seed: Int,
        avoid: Set<String> = emptySet(),
    ) = Random(seed).suggestArtists(week, quarter, overall, avoid.mapTo(HashSet()) { ArtistKey.of(it) })

    private fun index(name: String?) = name!!.removePrefix("a").toInt()

    @Test
    fun eachCardComesFromItsOwnChart() {
        repeat(200) { seed ->
            val s = suggest(seed)
            assertTrue(index(s.recent) < RadioTuning().suggestRecentPool, "recent ${s.recent} isn't a top-10 artist this week")
            val r = index(s.rediscover)
            assertTrue(r >= 100, "rediscover ${s.rediscover} was played in the last 3 months")
            assertTrue(600 - r >= RadioTuning().suggestRediscoverMinPlays, "rediscover ${s.rediscover} has too few plays")
            assertTrue(index(s.random) < RadioTuning().suggestRandomPool, "random ${s.random} is outside the top 500")
        }
    }

    @Test
    fun theThreeAreDistinct() {
        repeat(200) { seed ->
            val s = suggest(seed)
            assertEquals(3, s.artists.toSet().size, "duplicates in $s")
        }
    }

    @Test
    fun rediscoverFavoursHeavierOldArtists() {
        // a100 (500 plays) should come up far more often than a500 (100 plays): draws are ∝ plays.
        val counts = List(2000) { index(suggest(it).rediscover) }.groupingBy { it < 300 }.eachCount()
        assertTrue((counts[true] ?: 0) > (counts[false] ?: 0), "heavier half drawn ${counts[true]}, lighter half ${counts[false]}")
    }

    @Test
    fun aRefreshAvoidsThePreviousPanelWhilePossible() {
        repeat(100) { seed ->
            val before = suggest(seed)
            val after = suggest(seed + 1000, avoid = before.artists.toSet())
            for ((old, new) in before.artists.zip(after.artists)) assertNotEquals(old, new, "a refresh repeated $old")
        }
    }

    @Test
    fun emptyChartsGiveEmptyCards() {
        val s = Random(1).suggestArtists(emptyList(), emptyList(), emptyList())
        assertNull(s.recent)
        assertNull(s.rediscover)
        assertNull(s.random)
    }
}
