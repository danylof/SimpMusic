@file:OptIn(ExperimentalCoroutinesApi::class)

package org.simpmusic.lastfmradio.api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

/**
 * The request path every Last.fm read takes (SPEC §3.2, CLAUDE.md "API etiquette"): what goes on the
 * wire, which failures are retried and how long it waits, and when the cache answers instead.
 *
 * Waits are measured in the test's virtual time, so "retried after 1 s, then 2 s" is checked exactly
 * without the test taking 3 seconds.
 */
class LastfmReadClientTest {
    @Test
    fun `sends an unsigned GET with key, format, autocorrect and the identifying User-Agent`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.SIMILAR_MIXED_NUMBERS)
            testClient(server).artistSimilar("Burial", limit = 50)

            val request = server.requests.single()
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("ws.audioscrobbler.com", request.url.host)
            val params = request.url.parameters
            assertEquals("artist.getSimilar", params["method"])
            assertEquals("Burial", params["artist"])
            assertEquals("50", params["limit"])
            assertEquals("1", params["autocorrect"])
            assertEquals("test-key", params["api_key"])
            assertEquals("json", params["format"])
            assertNull(params["api_sig"])
            assertEquals("LfmRadioTest/1.0", request.headers[HttpHeaders.UserAgent])
        }

    @Test
    fun `double-encodes plus signs in artist names, because Last-fm decodes them twice`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.ARTIST_TOP_TRACKS)
            testClient(server).artistTopTracks("Mumford + Sons")

            val url = server.requests.single().url
            assertEquals("Mumford %2B Sons", url.parameters["artist"])
            assertTrue("%252B" in url.encodedQuery, url.encodedQuery)
        }

    @Test
    fun `an error body with HTTP 200 is an error, and is not cached`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.ERROR_NOT_FOUND)
            val client = testClient(server)

            val result = client.artistInfo("Nobody")
            assertEquals(LastfmResult.ApiError(6, "The artist you supplied could not be found"), result)

            client.artistInfo("Nobody")
            assertEquals(2, server.requests.size)
        }

    @Test
    fun `transient errors are retried with doubling waits, each through the rate limiter`() =
        runTest {
            val server =
                FakeLastfmServer()
                    .reply(SampleResponses.ERROR_RATE_LIMIT)
                    .reply(SampleResponses.ERROR_TEMPORARY)
                    .reply(SampleResponses.SIMILAR_SINGLE)
            val limiter = CountingRateLimiter()

            val result = testClient(server, limiter = limiter).artistSimilar("Cher")

            assertEquals(listOf("Sonny & Cher"), assertIs<LastfmResult.Success<List<LfmArtist>>>(result).value.map { it.name })
            assertEquals(3, server.requests.size)
            assertEquals(3, limiter.acquired)
            assertEquals(1_000L + 2_000L, currentTime)
        }

    @Test
    fun `gives up after three retries`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.ERROR_RATE_LIMIT)

            val result = testClient(server).artistSimilar("Cher")

            assertEquals(LastfmResult.ApiError(29, "Rate Limit Exceeded"), result)
            assertEquals(4, server.requests.size)
            assertEquals(1_000L + 2_000L + 4_000L, currentTime)
        }

    @Test
    fun `errors that won't go away are not retried`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.ERROR_NOT_FOUND)

            testClient(server).artistSimilar("Nobody")

            assertEquals(1, server.requests.size)
            assertEquals(0L, currentTime)
        }

    @Test
    fun `a bare 503 page is retried`() =
        runTest {
            val server =
                FakeLastfmServer()
                    .reply(SampleResponses.HTML_503, HttpStatusCode.ServiceUnavailable)
                    .reply(SampleResponses.SIMILAR_SINGLE)

            assertIs<LastfmResult.Success<*>>(testClient(server).artistSimilar("Cher"))
            assertEquals(2, server.requests.size)
        }

    @Test
    fun `a fresh cache entry answers without the network, whatever the name's case`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.SIMILAR_SINGLE)
            val client = testClient(server)

            client.artistSimilar("Cher")
            val second = client.artistSimilar("CHER")

            assertEquals(1, server.requests.size)
            assertFalse(assertIs<LastfmResult.Success<*>>(second).stale)
        }

    @Test
    fun `an entry is refetched once it is older than its method's TTL`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.SIMILAR_SINGLE)
            val clock = ManualClock()
            val client = testClient(server, clock = clock)

            client.artistSimilar("Cher")
            clock.millis += 13.days.inWholeMilliseconds
            client.artistSimilar("Cher")
            assertEquals(1, server.requests.size, "artist.getSimilar is fresh for 14 days")

            clock.millis += 1.days.inWholeMilliseconds
            client.artistSimilar("Cher")
            assertEquals(2, server.requests.size)
        }

    @Test
    fun `recent tracks go stale after five minutes`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.RECENT_TRACKS_EXTENDED)
            val clock = ManualClock()
            val client = testClient(server, clock = clock)

            client.userRecentTracks("test-user")
            clock.millis += 5 * 60_000 - 1
            client.userRecentTracks("test-user")
            clock.millis += 1.milliseconds.inWholeMilliseconds
            client.userRecentTracks("test-user")

            assertEquals(2, server.requests.size)
        }

    @Test
    fun `when the network fails, an expired copy is served and marked stale`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.SIMILAR_SINGLE)
            val clock = ManualClock()
            val client = testClient(server, clock = clock)
            val fresh = assertIs<LastfmResult.Success<List<LfmArtist>>>(client.artistSimilar("Cher"))

            clock.millis += 30.days.inWholeMilliseconds
            server.failWith = IOException("offline")
            val stale = assertIs<LastfmResult.Success<List<LfmArtist>>>(client.artistSimilar("Cher"))

            assertTrue(stale.stale)
            assertEquals(fresh.value, stale.value)
        }

    @Test
    fun `with nothing cached, a network failure is reported once, without retries`() =
        runTest {
            val server = FakeLastfmServer().apply { failWith = IOException("offline") }

            assertIs<LastfmResult.NetworkError>(testClient(server).artistSimilar("Cher"))
            assertEquals(1, server.requests.size)
        }

    @Test
    fun `without an API key nothing is sent`() =
        runTest {
            val server = FakeLastfmServer().reply(SampleResponses.SIMILAR_SINGLE)

            val result = testClient(server, apiKey = "").artistSimilar("Cher")

            assertEquals(LastfmErrorCode.INVALID_API_KEY, assertIs<LastfmResult.ApiError>(result).code)
            assertTrue(server.requests.isEmpty())
        }

    @Test
    fun `the API key never reaches the disk cache`() =
        runTest {
            val fileSystem = FakeFileSystem()
            val directory = "/cache/lastfm".toPath()
            val clock = ManualClock()
            val cache = ResponseCache(directory, fileSystem, clock, ioDispatcher = StandardTestDispatcher(testScheduler))
            val server = FakeLastfmServer().reply(SampleResponses.USER_TOP_ARTISTS)

            testClient(server, clock = clock, cache = cache).userTopArtists("test-user", LastfmPeriod.MONTH)

            val files = fileSystem.list(directory)
            assertEquals(1, files.size)
            assertFalse("test-key" in fileSystem.read(files.single()) { readUtf8() })
            fileSystem.checkNoOpenFiles()
        }

    @Test
    fun `cache keys sort parameters and ignore case`() {
        assertEquals(
            LastfmReadClient.cacheKey(LastfmMethod.ARTIST_SIMILAR, mapOf("limit" to "100", "artist" to "Cher")),
            LastfmReadClient.cacheKey(LastfmMethod.ARTIST_SIMILAR, mapOf("artist" to "cher", "limit" to "100")),
        )
        assertEquals(
            "artist.getsimilar?artist=cher&limit=100",
            LastfmReadClient.cacheKey(LastfmMethod.ARTIST_SIMILAR, mapOf("artist" to "Cher", "limit" to "100")),
        )
    }
}
