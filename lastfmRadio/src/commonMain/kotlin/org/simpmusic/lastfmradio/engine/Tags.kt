package org.simpmusic.lastfmradio.engine

import kotlin.math.pow
import kotlin.random.Random

// Tag stations and the user's genres (SPEC §2 Tag).

/** Folds the spellings of one tag together: "Post-Rock", "post rock" and "postrock" are one genre. */
fun tagKey(tag: String): String = tag.lowercase().filter { it.isLetterOrDigit() }

/**
 * A Tag station's seed weights: the k-th distinct artist of tag.getTopArtists (k from 1) gets k^(−ρ),
 * ρ = [exponent]. With no graph expansion these are the station's scores s(c), before the
 * popularity penalty.
 */
fun tagSeedWeights(
    artists: List<String>,
    exponent: Double,
): Map<ArtistKey, Double> {
    val weights = LinkedHashMap<ArtistKey, Double>()
    for (name in artists) {
        val key = ArtistKey.of(name)
        if (name.isNotBlank() && key !in weights) weights[key] = (weights.size + 1.0).pow(-exponent)
    }
    return weights
}

/** One of the user's top artists with its Last.fm tags, for [topGenres]. */
data class TaggedArtist(
    val name: String,
    val plays: Long,
    val tags: List<TagWeight>,
)

/**
 * The user's genres, strongest first, at most [RadioTuning.genreCount]:
 *
 *     g(t) = Σ_a plays(a)^η · c(a, t) / 100
 *
 * over the user's top artists a, where c(a, t) ∈ [0, 100] is how strongly listeners tag a with t
 * and η = [RadioTuning.genrePlaysExponent].
 *
 * Left out: tags below [RadioTuning.genreMinTagWeight], tags on [RadioTuning.genreStoplist], an
 * artist's tag that is its own name, and tags held by fewer than [RadioTuning.genreMinArtists]
 * artists. Spellings that [tagKey] folds together count as one tag, shown in lower case in the
 * spelling that contributed most.
 */
fun topGenres(
    artists: List<TaggedArtist>,
    tuning: RadioTuning = RadioTuning(),
): List<String> =
    rankTags(
        artists.map { WeightedTags(it.name, it.plays.coerceAtLeast(0L).toDouble().pow(tuning.genrePlaysExponent), it.tags) },
        tuning,
    ).take(tuning.genreCount)

/** An artist near the user's taste that they haven't played, with m(n) from [nearbyArtists]. */
data class NearbyArtist(
    val name: String,
    val weight: Double,
)

/**
 * Artists near the user's taste that they haven't played, strongest first, at most
 * [RadioTuning.nearbyArtists]:
 *
 *     m(n) = Σ_a plays(a)^η · match(a, n)^γ
 *
 * over the user's top artists a with their artist.getSimilar lists ([similar]), for n not in
 * [played]. η and γ are the genre and graph exponents ([RadioTuning.genrePlaysExponent],
 * [RadioTuning.similarityExponent]).
 */
fun nearbyArtists(
    similar: List<Pair<ArtistPlays, List<SimilarArtist>>>,
    played: Set<ArtistKey>,
    tuning: RadioTuning = RadioTuning(),
): List<NearbyArtist> {
    val weights = LinkedHashMap<ArtistKey, Double>()
    val names = HashMap<ArtistKey, String>()
    for ((artist, neighbours) in similar) {
        val seed = artist.plays.coerceAtLeast(0L).toDouble().pow(tuning.genrePlaysExponent)
        for (n in neighbours) {
            val key = ArtistKey.of(n.name)
            if (key in played || n.match <= 0.0) continue
            weights[key] = (weights[key] ?: 0.0) + seed * n.match.coerceAtMost(1.0).pow(tuning.similarityExponent)
            names.getOrPut(key) { n.name }
        }
    }
    return weights.keys
        .sortedWith(byScoreDescending(weights))
        .take(tuning.nearbyArtists)
        .map { NearbyArtist(names.getValue(it), weights.getValue(it)) }
}

/**
 * Genres next to the user's, strongest first, at most [RadioTuning.genreCount]: the tags of
 * [neighbours] (from [nearbyArtists]) ranked by
 *
 *     h(t) = Σ_n m(n) · c(n, t) / 100
 *
 * with the filters of [topGenres], leaving out the user's own genres [own].
 */
fun nearbyGenres(
    neighbours: List<Pair<NearbyArtist, List<TagWeight>>>,
    own: Collection<String>,
    tuning: RadioTuning = RadioTuning(),
): List<String> {
    val ownKeys = own.mapTo(HashSet(), ::tagKey)
    return rankTags(neighbours.map { (n, tags) -> WeightedTags(n.name, n.weight, tags) }, tuning)
        .filter { tagKey(it) !in ownKeys }
        .take(tuning.genreCount)
}

private class WeightedTags(
    val name: String,
    val weight: Double,
    val tags: List<TagWeight>,
)

/** Every tag that passes the genre filters, by Σ weight · c / 100, strongest first. */
private fun rankTags(
    artists: List<WeightedTags>,
    tuning: RadioTuning,
): List<String> {
    val stop = tuning.genreStoplist.mapTo(HashSet(), ::tagKey)
    // All keyed by tagKey, in first-seen order so ties resolve the same way every run.
    val scores = LinkedHashMap<String, Double>()
    val holders = HashMap<String, MutableSet<ArtistKey>>()
    val spellings = HashMap<String, LinkedHashMap<String, Double>>()
    for (artist in artists) {
        val weight = artist.weight
        val ownName = tagKey(artist.name)
        val counted = HashSet<String>()
        for (tag in artist.tags) {
            if (tag.weight < tuning.genreMinTagWeight) continue
            val key = tagKey(tag.name)
            // `counted.add` is false for a second spelling of a tag this artist already gave.
            if (key.isEmpty() || key in stop || key == ownName || !counted.add(key)) continue
            val contribution = weight * tag.weight / 100.0
            scores[key] = (scores[key] ?: 0.0) + contribution
            holders.getOrPut(key) { HashSet() } += ArtistKey.of(artist.name)
            val variants = spellings.getOrPut(key) { LinkedHashMap() }
            // Lower case like most Last.fm tags (which ignore case), so "Lo-Fi" sits well beside "post-rock".
            val spelling = tag.name.trim().lowercase()
            variants[spelling] = (variants[spelling] ?: 0.0) + contribution
        }
    }
    return scores.entries
        .filter { (holders[it.key]?.size ?: 0) >= tuning.genreMinArtists }
        .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .map { (key, _) -> spellings.getValue(key).entries.maxBy { it.value }.key }
}

/**
 * The Home panel's genres: [count] of [genres] (the user's top genres), uniform and distinct. Those in
 * [avoid] (the previous panel's, folded by [tagKey]) come last, so they're used only when too few
 * others remain.
 */
fun Random.suggestGenres(
    genres: List<String>,
    count: Int,
    avoid: Collection<String> = emptyList(),
): List<String> {
    val avoidKeys = avoid.mapTo(HashSet(), ::tagKey)
    val (fresh, previous) = genres.partition { tagKey(it) !in avoidKeys }
    return (fresh.shuffled(this) + previous.shuffled(this)).take(count)
}
