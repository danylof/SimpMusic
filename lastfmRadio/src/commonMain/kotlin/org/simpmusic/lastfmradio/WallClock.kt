package org.simpmusic.lastfmradio

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Wall-clock time as epoch milliseconds.
 *
 * Injected wherever a timestamp has to outlive the process (cache entries) so tests can move time by
 * hand. Elapsed-time measurement inside one process (rate limiting, backoff) uses a monotonic
 * `TimeSource` instead, which a changed system clock can't disturb.
 */
fun interface WallClock {
    fun nowMillis(): Long

    companion object {
        @OptIn(ExperimentalTime::class)
        val System: WallClock = WallClock { Clock.System.now().toEpochMilliseconds() }
    }
}
