package org.simpmusic.lastfmradio.engine

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Tag-station seeding and the user's genres (SPEC §2 Tag). */
class TagsTest {
    private val tuning = RadioTuning()

    private fun artist(
        name: String,
        plays: Long,
        vararg tags: Pair<String, Int>,
    ) = TaggedArtist(name, plays, tags.map { (tag, weight) -> TagWeight(tag, weight) })

    @Test
    fun tagSeedWeightsFallWithRankAndKeepTheFirstOfADuplicate() {
        val weights = tagSeedWeights(listOf("A", "B", "a ", "C", ""), exponent = 0.5)
        assertEquals(listOf("a", "b", "c"), weights.keys.map { it.value })
        assertEquals(1.0, weights.getValue(ArtistKey.of("A")))
        assertEquals(1 / kotlin.math.sqrt(3.0), weights.getValue(ArtistKey.of("C")), 1e-12)
    }

    @Test
    fun genresAreRankedByPlayWeightedTagStrength() {
        val genres =
            topGenres(
                listOf(
                    // 400 plays → weight 20; 100 plays → 10; 25 plays → 5.
                    artist("Heavy", 400, "shoegaze" to 100, "dream pop" to 40),
                    artist("Middle", 100, "dream pop" to 100, "shoegaze" to 50),
                    artist("Light", 25, "dream pop" to 100, "ambient" to 100),
                    artist("Other", 25, "ambient" to 100),
                ),
                tuning,
            )
        // shoegaze 20 + 5 = 25; dream pop 8 + 10 + 5 = 23; ambient 5 + 5 = 10.
        assertEquals(listOf("shoegaze", "dream pop", "ambient"), genres)
    }

    @Test
    fun noiseIsLeftOut() {
        val genres =
            topGenres(
                listOf(
                    artist("Radiohead", 900, "seen live" to 100, "Radiohead" to 90, "alternative" to 80, "weak" to 5),
                    artist("Muse", 400, "Seen-Live" to 100, "alternative" to 70, "weak" to 5, "one-off" to 60),
                ),
                tuning,
            )
        // Stoplist (in any spelling), the artist's own name, weak tags and single-artist tags are gone.
        assertEquals(listOf("alternative"), genres)
    }

    @Test
    fun spellingsOfOneTagMergeAndShowTheStrongest() {
        val genres =
            topGenres(
                listOf(
                    artist("A", 100, "Post-Rock" to 100),
                    artist("B", 100, "post rock" to 100),
                    artist("C", 100, "post-rock" to 100, "postrock" to 90),
                ),
                tuning,
            )
        // "Post-Rock" and "post-rock" are one spelling (20) and beat "post rock" (10).
        assertEquals(listOf("post-rock"), genres)
    }

    @Test
    fun atMostGenreCountGenres() {
        val tags = (0 until 30).map { "genre $it" to 100 - it }.toTypedArray()
        val genres = topGenres(listOf(artist("A", 100, *tags), artist("B", 100, *tags)), tuning)
        assertEquals(tuning.genreCount, genres.size)
        assertEquals("genre 0", genres.first())
    }

    @Test
    fun nearbyArtistsAreUnplayedAndRankedBySummedSimilarity() {
        val t = tuning.copy(similarityExponent = 1.0)
        val neighbours =
            nearbyArtists(
                listOf(
                    // 400 plays → weight 20; 100 plays → 10.
                    ArtistPlays("Heavy", 400) to listOf(SimilarArtist("Near", 0.5), SimilarArtist("Light", 1.0), SimilarArtist("Both", 0.2)),
                    ArtistPlays("Light", 100) to listOf(SimilarArtist("Both", 0.8), SimilarArtist("heavy", 1.0)),
                ),
                played = setOf(ArtistKey.of("Heavy"), ArtistKey.of("Light")),
                tuning = t,
            )
        // Near 20·0.5 = 10; Both 20·0.2 + 10·0.8 = 12. The user's own artists are left out.
        assertEquals(listOf("Both", "Near"), neighbours.map { it.name })
        assertEquals(12.0, neighbours.first().weight, 1e-12)
    }

    @Test
    fun nearbyGenresLeaveOutTheUsersOwnInAnySpelling() {
        val tagged =
            listOf(
                NearbyArtist("N1", 10.0) to listOf(TagWeight("Shoegaze", 100), TagWeight("slowcore", 80), TagWeight("seen live", 100)),
                NearbyArtist("N2", 5.0) to listOf(TagWeight("shoegaze", 100), TagWeight("slowcore", 100), TagWeight("sadcore", 90)),
                NearbyArtist("N3", 1.0) to listOf(TagWeight("sadcore", 100), TagWeight("one-off", 100)),
            )
        // slowcore 8 + 5 = 13 beats sadcore 4.5 + 1 = 5.5; shoegaze is the user's own, one-off has one artist.
        assertEquals(listOf("slowcore", "sadcore"), nearbyGenres(tagged, own = listOf("shoe-gaze", "dream pop"), tuning))
    }

    @Test
    fun theHomeGenresAreDistinctAndAvoidThePreviousOnesWhileOthersRemain() {
        val genres = listOf("shoegaze", "dream pop", "ambient", "noise", "post-rock")
        repeat(50) { seed ->
            val picks = Random(seed).suggestGenres(genres, 3, avoid = listOf("Shoegaze", "noise"))
            assertEquals(3, picks.toSet().size, "seed $seed: $picks")
            assertTrue("shoegaze" !in picks && "noise" !in picks, "seed $seed repeated a previous genre: $picks")
        }
        // Too few others: the previous ones fill in.
        val few = Random(1).suggestGenres(listOf("shoegaze", "ambient"), 3, avoid = listOf("shoegaze"))
        assertEquals(listOf("ambient", "shoegaze"), few)
        assertTrue(Random(1).suggestGenres(emptyList(), 3).isEmpty())
    }
}
