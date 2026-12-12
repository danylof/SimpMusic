package org.simpmusic.lastfmradio.api

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/** Suspends the caller until it may send one request. */
interface RateLimiter {
    suspend fun acquire()
}

/**
 * Token bucket: holds at most [burst] tokens and refills at [permitsPerSecond]; each request spends
 * one. Over any window of length T at most `burst + permitsPerSecond·T` requests go out, so the
 * long-run rate converges to [permitsPerSecond] and the burst only matters on a cold start.
 *
 * Callers reserve their token immediately (the balance may go negative) and then sleep off the
 * deficit outside the lock. That serves concurrent callers in arrival order without a retry loop.
 * A caller cancelled while sleeping forfeits its token, which errs on the side of fewer requests.
 */
class TokenBucketRateLimiter(
    private val permitsPerSecond: Double,
    private val burst: Int,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : RateLimiter {
    init {
        require(permitsPerSecond > 0.0) { "permitsPerSecond must be positive" }
        require(burst >= 1) { "burst must be at least 1" }
    }

    private val mutex = Mutex()
    private var tokens = burst.toDouble()
    private var lastRefill: ComparableTimeMark = timeSource.markNow()

    override suspend fun acquire() {
        val wait =
            mutex.withLock {
                val now = timeSource.markNow()
                val elapsed = (now - lastRefill).toDouble(DurationUnit.SECONDS)
                tokens = minOf(burst.toDouble(), tokens + elapsed * permitsPerSecond)
                lastRefill = now
                tokens -= 1.0
                if (tokens >= 0.0) Duration.ZERO else (-tokens / permitsPerSecond).seconds
            }
        if (wait.isPositive()) delay(wait)
    }
}

/**
 * The limiter every Last.fm read in the process shares.
 *
 * Last.fm's limit is per IP (5 req/s averaged over 5 minutes), so it has to be per process, not per
 * client instance. This is the one piece of global state in the module, on purpose.
 */
object LastfmRateLimit {
    /** SPEC §3.2: stay at 4 req/s, under Last.fm's 5. */
    const val REQUESTS_PER_SECOND = 4.0
    const val BURST = 4

    val shared: RateLimiter = TokenBucketRateLimiter(REQUESTS_PER_SECOND, BURST)
}
