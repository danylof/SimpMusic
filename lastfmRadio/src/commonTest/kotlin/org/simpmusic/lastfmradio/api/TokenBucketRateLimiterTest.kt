@file:OptIn(ExperimentalCoroutinesApi::class)

package org.simpmusic.lastfmradio.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The limiter is the only thing between the engine's bursts of expansion calls and Last.fm's
 * per-IP limit, so its timing is checked exactly, in virtual time.
 */
class TokenBucketRateLimiterTest {
    private fun TestScope.fourPerSecond() =
        TokenBucketRateLimiter(permitsPerSecond = 4.0, burst = 4, timeSource = testScheduler.timeSource)

    @Test
    fun `lets a burst through, then spaces requests at the rate`() =
        runTest {
            val limiter = fourPerSecond()
            val times = (1..8).map { limiter.acquire(); currentTime }
            assertEquals(listOf(0L, 0, 0, 0, 250, 500, 750, 1000), times)
        }

    @Test
    fun `concurrent callers share one budget and no second ever exceeds burst plus rate`() =
        runTest {
            val limiter = fourPerSecond()
            val times = mutableListOf<Long>()
            coroutineScope {
                repeat(24) {
                    launch {
                        limiter.acquire()
                        times += currentTime
                    }
                }
            }
            // 4 at once, the other 20 at 4/s.
            assertEquals(5_000L, times.max())
            for (start in times) {
                val inWindow = times.count { it >= start && it < start + 1_000 }
                assertTrue(inWindow <= 4 + 4, "$inWindow requests in the second from $start ms")
            }
        }

    @Test
    fun `an idle limiter refills to the burst, not beyond`() =
        runTest {
            val limiter = fourPerSecond()
            repeat(4) { limiter.acquire() }
            delay(60_000)

            val start = currentTime
            val times = (1..6).map { limiter.acquire(); currentTime - start }
            assertEquals(listOf(0L, 0, 0, 0, 250, 500), times)
        }

    @Test
    fun `the long-run rate is the configured rate`() =
        runTest {
            val limiter = fourPerSecond()
            repeat(4 + 4 * 60) { limiter.acquire() }
            assertEquals(60_000L, currentTime)
        }
}
