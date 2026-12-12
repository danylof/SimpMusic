package org.simpmusic.lastfmradio.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import org.simpmusic.lastfmradio.WallClock

internal class ManualClock(
    var millis: Long = 1_700_000_000_000,
) : WallClock {
    override fun nowMillis() = millis
}

internal class CountingRateLimiter : RateLimiter {
    var acquired = 0
        private set

    override suspend fun acquire() {
        acquired++
    }
}

/** Stands in for ws.audioscrobbler.com: records every request and replies from a queue. */
internal class FakeLastfmServer {
    val requests = mutableListOf<HttpRequestData>()

    /** When set, every request fails with this instead of getting a reply. */
    var failWith: Throwable? = null

    // Replies are used in order; the last one repeats.
    private val replies = ArrayDeque<Pair<HttpStatusCode, String>>()

    fun reply(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = apply { replies.addLast(status to body) }

    val engine =
        MockEngine { request ->
            requests += request
            failWith?.let { throw it }
            val (status, body) = if (replies.size > 1) replies.removeFirst() else replies.first()
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        }
}

internal fun testClient(
    server: FakeLastfmServer,
    clock: ManualClock = ManualClock(),
    limiter: RateLimiter = CountingRateLimiter(),
    cache: ResponseCache = ResponseCache(directory = null, clock = clock),
    apiKey: String = "test-key",
) = LastfmReadClient(
    config = LastfmReadConfig(apiKey = apiKey, userAgent = "LfmRadioTest/1.0"),
    httpClient = HttpClient(server.engine),
    cache = cache,
    rateLimiter = limiter,
    clock = clock,
)
