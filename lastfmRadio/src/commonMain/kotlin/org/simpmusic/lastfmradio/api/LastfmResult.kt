package org.simpmusic.lastfmradio.api

/**
 * The outcome of one Last.fm read.
 *
 * A sealed type rather than exceptions: the engine fires many reads in parallel and skips the ones
 * that fail, and a returned failure can't cancel its siblings the way a thrown exception inside
 * `coroutineScope` would.
 */
sealed interface LastfmResult<out T> {
    /**
     * @property stale true when the network or Last.fm failed and this is an expired cached copy
     *   (SPEC §3.2: "a stale cache entry is served if the network fails").
     */
    data class Success<out T>(
        val value: T,
        val stale: Boolean = false,
    ) : LastfmResult<T>

    sealed interface Failure : LastfmResult<Nothing>

    /** Last.fm answered with an error body, whatever the HTTP status. See [LastfmErrorCode]. */
    data class ApiError(
        val code: Int,
        val message: String,
    ) : Failure

    /** A non-2xx status without a Last.fm error body (a proxy page, a bare 503). */
    data class HttpError(
        val status: Int,
    ) : Failure

    /** No usable response: offline, DNS, timeout. */
    data class NetworkError(
        val cause: Throwable,
    ) : Failure

    /** The body wasn't the JSON shape we expect. */
    data class ParseError(
        val cause: Throwable,
    ) : Failure
}

fun <T> LastfmResult<T>.getOrNull(): T? = (this as? LastfmResult.Success)?.value

/** Last.fm error codes this module reacts to (https://www.last.fm/api/errorcodes). */
object LastfmErrorCode {
    /** Bad parameters; also how Last.fm says "artist not found". */
    const val INVALID_PARAMETERS = 6
    const val OPERATION_FAILED = 8
    const val INVALID_API_KEY = 10
    const val SERVICE_OFFLINE = 11
    const val TEMPORARILY_UNAVAILABLE = 16

    /** The profile hides its data (e.g. recent tracks set to private). */
    const val LOGIN_REQUIRED = 17
    const val SUSPENDED_API_KEY = 26
    const val RATE_LIMIT_EXCEEDED = 29

    /**
     * Worth retrying with backoff. SPEC §3.2 names 29, 11 and 16; 8 is added because Last.fm documents
     * it as "the backend service failed, please try again".
     */
    val RETRYABLE: Set<Int> =
        setOf(OPERATION_FAILED, SERVICE_OFFLINE, TEMPORARILY_UNAVAILABLE, RATE_LIMIT_EXCEEDED)
}
