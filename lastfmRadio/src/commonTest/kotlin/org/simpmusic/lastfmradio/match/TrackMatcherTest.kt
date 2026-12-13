package org.simpmusic.lastfmradio.match

import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.api.ResponseCache
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.Familiarity
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.TrackKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackMatcherTest {
    private val tuning = RadioTuning()

    @Test
    fun officialAudioBeatsVideoBeatsUpload() {
        val upload = candidate("ugc", "Get Lucky", "Daft Punk", type = "MUSIC_VIDEO_TYPE_UGC")
        val video = candidate("omv", "Get Lucky (Official Video)", "Daft Punk", type = "MUSIC_VIDEO_TYPE_OMV")
        val audio = candidate("atv", "Get Lucky", "Daft Punk", type = "MUSIC_VIDEO_TYPE_ATV")
        assertEquals(audio, bestMatch("Daft Punk", "Get Lucky", null, listOf(upload, video, audio)))
        assertEquals(video, bestMatch("Daft Punk", "Get Lucky", null, listOf(upload, video)))
    }

    @Test
    fun neverFallsBackToTheFirstResult() {
        val results =
            listOf(
                candidate("a", "Get Lucky", "A Cover Band"),
                candidate("b", "Lose Yourself to Dance", "Daft Punk"),
            )
        assertNull(bestMatch("Daft Punk", "Get Lucky", null, results))
    }

    @Test
    fun otherVersionsAreRejectedUnlessAskedFor() {
        val live = candidate("live", "Creep (Live)", "Radiohead")
        val acousticRemix = candidate("remix", "Creep - Remix", "Radiohead")
        val slowed = candidate("slowed", "Creep (slowed + reverb)", "Radiohead")
        assertNull(bestMatch("Radiohead", "Creep", null, listOf(live, acousticRemix, slowed)))
        assertEquals(live, bestMatch("Radiohead", "Creep - Live", null, listOf(acousticRemix, live)))
        // A word that only contains a reject word is not one.
        val olive = candidate("olive", "Olive Tree", "Radiohead")
        assertEquals(olive, bestMatch("Radiohead", "Olive Tree", null, listOf(olive)))
    }

    @Test
    fun remasterSuffixesAndFeaturedArtistsDoNotBlockAMatch() {
        val remaster = candidate("r", "Heroes (2017 Remaster)", "David Bowie")
        assertEquals(remaster, bestMatch("David Bowie", "\"Heroes\" - 2017 Remaster", null, listOf(remaster)))
        val featured = candidate("f", "Get Lucky (feat. Pharrell Williams & Nile Rodgers)", "Daft Punk")
        assertEquals(featured, bestMatch("Daft Punk", "Get Lucky feat. Pharrell Williams", null, listOf(featured)))
    }

    @Test
    fun artistsAreComparedNormalised() {
        val beyonce = candidate("b", "Halo", "Beyoncé")
        assertEquals(beyonce, bestMatch("Beyonce", "Halo", null, listOf(beyonce)))
        val duo = candidate("d", "The Boxer", "Simon & Garfunkel")
        assertEquals(duo, bestMatch("Simon and Garfunkel", "The Boxer", null, listOf(duo)))
        val beatles = candidate("t", "Help!", "Beatles")
        assertEquals(beatles, bestMatch("The Beatles", "Help!", null, listOf(beatles)))
        // A joint credit in one string still names the primary artist.
        val joint = candidate("j", "Under Pressure", "Queen & David Bowie")
        assertEquals(joint, bestMatch("Queen", "Under Pressure", null, listOf(joint)))
    }

    @Test
    fun durationMustFitWhenBothAreKnown() {
        // 200 s: tolerance max(20, 15) = 20 s. 400 s: max(40, 15) = 40 s.
        assertTrue(durationFits(200, 219, tuning))
        assertTrue(!durationFits(200, 225, tuning))
        assertTrue(durationFits(400, 435, tuning))
        assertTrue(!durationFits(400, 445, tuning))
        assertTrue(durationFits(100, 114, tuning)) // 10 % is 10 s, so the 15 s floor applies
        assertTrue(durationFits(null, 999, tuning))
        val long = candidate("x", "Halo", "Beyoncé", seconds = 600)
        assertNull(bestMatch("Beyoncé", "Halo", 261, listOf(long)))
    }

    @Test
    fun tokenSetRatioScoresSubsetsAsEqualAndDifferentTitlesLow() {
        assertEquals(1.0, tokenSetRatio("around the world", "world around the"))
        assertEquals(1.0, tokenSetRatio("get lucky", "get lucky radio"))
        assertTrue(tokenSetRatio("one more time", "one last time") < tuning.matchTitleSimilarity)
        assertEquals(0.0, tokenSetRatio("", "x"))
    }

    @Test
    fun matchesAreCachedButFailedSearchesAreNot() =
        runTest {
            var now = 0L
            var calls = 0
            var answer: List<MatchCandidate>? = null
            val matcher =
                CachingTrackMatcher(
                    search = { calls++; answer },
                    cache = ResponseCache(directory = null, clock = { now }),
                    tuning = tuning,
                    clock = WallClock { now },
                )
            val lucky = pick("Daft Punk", "Get Lucky")

            assertNull(matcher.match(lucky)) // search failed: not cached
            answer = listOf(candidate("v", "Get Lucky", "Daft Punk"))
            assertEquals("v", matcher.match(lucky)?.videoId)
            answer = null
            assertEquals("v", matcher.match(lucky)?.videoId) // served from the cache
            assertEquals(2, calls)

            val unknown = pick("Daft Punk", "Nonexistent Song")
            answer = listOf(candidate("w", "Get Lucky", "Daft Punk"))
            assertNull(matcher.match(unknown))
            assertNull(matcher.match(unknown)) // a definite miss is cached too
            assertEquals(3, calls)

            now += tuning.matchCacheDays * 24L * 60 * 60 * 1000
            answer = listOf(candidate("v2", "Get Lucky", "Daft Punk"))
            assertEquals("v2", matcher.match(lucky)?.videoId) // expired: searched again
            assertEquals(4, calls)
        }

    private fun candidate(
        id: String,
        title: String,
        artist: String,
        type: String? = null,
        seconds: Int? = null,
    ) = MatchCandidate(videoId = id, title = title, artists = listOf(artist), durationSeconds = seconds, videoType = type)

    private fun pick(
        artist: String,
        title: String,
    ) = RadioPick(
        artist = artist,
        title = title,
        durationSeconds = null,
        artistKey = ArtistKey.of(artist),
        trackKey = TrackKey.of(artist, title),
        familiarity = Familiarity.KNOWN,
        score = 1.0,
        listeners = null,
    )
}
