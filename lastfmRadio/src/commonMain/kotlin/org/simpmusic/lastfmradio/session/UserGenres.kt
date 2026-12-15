package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.ArtistPlays
import org.simpmusic.lastfmradio.engine.RadioDataSource
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.TaggedArtist
import org.simpmusic.lastfmradio.engine.nearbyArtists
import org.simpmusic.lastfmradio.engine.nearbyGenres
import org.simpmusic.lastfmradio.engine.topGenres

/**
 * The user's genres (SPEC §2 Tag) from the tags of the top [RadioTuning.genreArtists] artists of
 * [chart], their all-time chart: one artist.getTopTags call each, cached for a month. The calls go
 * out together; the shared rate limiter still spaces them. Artists whose tags didn't load are left
 * out rather than failing the lot.
 */
suspend fun RadioDataSource.genresOf(
    chart: List<ArtistPlays>,
    tuning: RadioTuning = RadioTuning(),
): List<String> {
    val tagged =
        coroutineScope {
            chart.take(tuning.genreArtists).map { artist ->
                async { artistTopTags(artist.name)?.let { TaggedArtist(artist.name, artist.plays, it) } }
            }.awaitAll()
        }
    return topGenres(tagged.filterNotNull(), tuning)
}

/**
 * Genres next to the user's (SPEC §2 Tag): the tags of artists near their taste that they haven't
 * played, leaving out [own], their genres from [genresOf].
 *
 * [library] is the user's whole library heaviest first ([RadioDataSource.libraryArtists]): its top
 * [RadioTuning.nearbySeedArtists] find the neighbours, all of it marks what's played. One
 * artist.getSimilar per seed (the stations' own requests, so mostly cached) and one artist.getTopTags
 * per neighbour (cached for a month). Calls that fail are left out.
 */
suspend fun RadioDataSource.nearbyGenresOf(
    library: List<ArtistPlays>,
    own: Collection<String>,
    tuning: RadioTuning = RadioTuning(),
): List<String> {
    val similar =
        coroutineScope {
            library.take(tuning.nearbySeedArtists).map { artist ->
                async { similarArtists(artist.name, tuning.similarPerArtist)?.let { artist to it } }
            }.awaitAll()
        }
    val played = library.mapTo(HashSet()) { ArtistKey.of(it.name) }
    val neighbours = nearbyArtists(similar.filterNotNull(), played, tuning)
    val tagged =
        coroutineScope {
            neighbours.map { n -> async { artistTopTags(n.name)?.let { n to it } } }.awaitAll()
        }
    return nearbyGenres(tagged.filterNotNull(), own, tuning)
}
