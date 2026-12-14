package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.simpmusic.lastfmradio.engine.ArtistPlays
import org.simpmusic.lastfmradio.engine.RadioDataSource
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.TaggedArtist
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
