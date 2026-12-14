package org.simpmusic.lastfmradio.api

import com.maxrave.ktorext.getEngine
import com.maxrave.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okio.FileSystem
import okio.Path
import org.simpmusic.lastfmradio.WallClock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val TAG = "LfmRadio"
private const val ENDPOINT = "https://ws.audioscrobbler.com/2.0/"

/**
 * Last.fm double-decodes `+` in these parameters, so "Mumford + Sons" must go out as `%252B`.
 * Found and worked around in Pano Scrobbler (LastFmUnauthedRequester.doubleEncodePlusParam).
 */
private val PLUS_DOUBLE_DECODED_PARAMS = setOf("artist", "track")

data class LastfmReadConfig(
    /** Requires an active Last.fm Pro subscription on the key's account since 2026-12-01 (SPEC §7). */
    val apiKey: String,
    /** Last.fm asks API clients to identify themselves. */
    val userAgent: String = "SimpMusic-LastfmRadio/dev (personal build)",
    /** Retries after a transient failure (see [LastfmErrorCode.RETRYABLE], HTTP 429 and 5xx). */
    val maxRetries: Int = 3,
    /** First retry waits this long; each further one waits twice as long. */
    val initialBackoff: Duration = 1.seconds,
)

/**
 * Unsigned, read-only Last.fm client (SPEC §3.2). Separate from upstream's signed `LastfmClient` in
 * `lastfm/`, which stays scrobble/love only.
 *
 * Every request goes through the same path, in this order: a fresh cache entry if there is one, else
 * the shared [RateLimiter], the HTTP call with the identifying User-Agent, an error-body check that
 * ignores the HTTP status (Last.fm sends errors with 200), retries with exponential backoff for
 * transient errors, and finally the cache. If all of that fails, an expired cache entry is served and
 * marked [LastfmResult.Success.stale].
 *
 * Methods take plain names; Last.fm matches artist names case-insensitively, and so does the cache.
 */
class LastfmReadClient(
    private val config: LastfmReadConfig,
    private val httpClient: HttpClient,
    private val cache: ResponseCache,
    private val rateLimiter: RateLimiter = LastfmRateLimit.shared,
    private val clock: WallClock = WallClock.System,
) {
    /** The user's top artists for [period]; [LfmArtist.playcount] is the user's plays. */
    suspend fun userTopArtists(
        user: String,
        period: LastfmPeriod,
        limit: Int = 100,
        page: Int = 1,
    ): LastfmResult<LfmPage<LfmArtist>> =
        fetch(
            LastfmMethod.USER_TOP_ARTISTS,
            mapOf("user" to user, "period" to period.apiValue, "limit" to "$limit", "page" to "$page"),
            TopArtistsResponse.serializer(),
        ) { it.topartists.toPage() }

    /** The user's top tracks; [LfmTrack.playcount] is the user's plays (deep-cut weighting, SPEC §4.5). */
    suspend fun userTopTracks(
        user: String,
        period: LastfmPeriod = LastfmPeriod.OVERALL,
        limit: Int = 1000,
        page: Int = 1,
    ): LastfmResult<LfmPage<LfmTrack>> =
        fetch(
            LastfmMethod.USER_TOP_TRACKS,
            mapOf("user" to user, "period" to period.apiValue, "limit" to "$limit", "page" to "$page"),
            TopTracksResponse.serializer(),
        ) { it.toptracks.toPage() }

    /**
     * Scrobbles since [fromEpochSeconds], newest first, including the track playing right now.
     *
     * [fromEpochSeconds] is part of the cache key: round it (e.g. to the hour) or the 5-minute cache
     * never hits.
     */
    suspend fun userRecentTracks(
        user: String,
        fromEpochSeconds: Long? = null,
        limit: Int = 200,
        page: Int = 1,
    ): LastfmResult<LfmPage<LfmTrack>> =
        fetch(
            LastfmMethod.USER_RECENT_TRACKS,
            buildMap {
                put("user", user)
                put("limit", "$limit")
                put("page", "$page")
                put("extended", "1")
                if (fromEpochSeconds != null) put("from", "$fromEpochSeconds")
            },
            RecentTracksResponse.serializer(),
        ) { it.recenttracks.toPage() }

    suspend fun userLovedTracks(
        user: String,
        limit: Int = 1000,
        page: Int = 1,
    ): LastfmResult<LfmPage<LfmTrack>> =
        fetch(
            LastfmMethod.USER_LOVED_TRACKS,
            mapOf("user" to user, "limit" to "$limit", "page" to "$page"),
            LovedTracksResponse.serializer(),
        ) { it.lovedtracks.toPage() }

    /** Artists similar to [artist], each with [LfmArtist.match] in [0, 1]. */
    suspend fun artistSimilar(
        artist: String,
        limit: Int = 100,
    ): LastfmResult<List<LfmArtist>> =
        fetch(
            LastfmMethod.ARTIST_SIMILAR,
            mapOf("artist" to artist, "limit" to "$limit", "autocorrect" to "1"),
            SimilarArtistsResponse.serializer(),
        ) { it.similarartists.artist }

    suspend fun artistTopTracks(
        artist: String,
        limit: Int = 50,
    ): LastfmResult<List<LfmTrack>> =
        fetch(
            LastfmMethod.ARTIST_TOP_TRACKS,
            mapOf("artist" to artist, "limit" to "$limit", "autocorrect" to "1"),
            TopTracksResponse.serializer(),
        ) { it.toptracks.track }

    /**
     * Global [LfmArtist.listeners] and [LfmArtist.playcount]; with [username], also that user's
     * [LfmArtist.userplaycount] (known vs. new, SPEC §4.4).
     */
    suspend fun artistInfo(
        artist: String,
        username: String? = null,
    ): LastfmResult<LfmArtist> =
        fetch(
            LastfmMethod.ARTIST_INFO,
            buildMap {
                put("artist", artist)
                put("autocorrect", "1")
                if (username != null) put("username", username)
            },
            ArtistInfoResponse.serializer(),
        ) { it.toArtist() }

    suspend fun tagTopArtists(
        tag: String,
        limit: Int = 100,
        page: Int = 1,
    ): LastfmResult<LfmPage<LfmArtist>> =
        fetch(
            LastfmMethod.TAG_TOP_ARTISTS,
            mapOf("tag" to tag, "limit" to "$limit", "page" to "$page"),
            TopArtistsResponse.serializer(),
        ) { it.topartists.toPage() }

    /** The tags listeners give [artist], strongest first, with [LfmTag.count] relative to the top tag (100). */
    suspend fun artistTopTags(artist: String): LastfmResult<List<LfmTag>> =
        fetch(
            LastfmMethod.ARTIST_TOP_TAGS,
            mapOf("artist" to artist, "autocorrect" to "1"),
            TopTagsResponse.serializer(),
        ) { it.toptags.tag }

    private suspend fun <W, T> fetch(
        method: LastfmMethod,
        params: Map<String, String>,
        envelope: KSerializer<W>,
        unwrap: (W) -> T,
    ): LastfmResult<T> {
        val key = cacheKey(method, params)
        val cached = cache.get(key)
        if (cached != null && clock.nowMillis() - cached.storedAtMillis < method.ttl.inWholeMilliseconds) {
            decodeOrNull(cached.body, envelope)?.let { return LastfmResult.Success(unwrap(it)) }
        }

        return when (val attempt = requestWithRetries(method, params, envelope)) {
            is Attempt.Fetched -> {
                cache.put(key, attempt.body)
                LastfmResult.Success(unwrap(attempt.value))
            }
            is Attempt.Failed -> {
                if (cached != null) {
                    decodeOrNull(cached.body, envelope)?.let { stale ->
                        val ageMinutes = (clock.nowMillis() - cached.storedAtMillis) / 60_000
                        Logger.w(TAG, "${method.apiName} failed (${attempt.failure}); serving cached copy from $ageMinutes min ago")
                        return LastfmResult.Success(unwrap(stale), stale = true)
                    }
                }
                Logger.w(TAG, "${method.apiName} failed: ${attempt.failure}")
                attempt.failure
            }
        }
    }

    private suspend fun <W> requestWithRetries(
        method: LastfmMethod,
        params: Map<String, String>,
        envelope: KSerializer<W>,
    ): Attempt<W> {
        if (config.apiKey.isBlank()) {
            return Attempt.Failed(
                LastfmResult.ApiError(LastfmErrorCode.INVALID_API_KEY, "No Last.fm API key configured"),
                retryable = false,
            )
        }
        var retry = 0
        while (true) {
            rateLimiter.acquire()
            val attempt = requestOnce(method, params, envelope)
            if (attempt !is Attempt.Failed || !attempt.retryable || retry >= config.maxRetries) return attempt
            val wait = config.initialBackoff * (1 shl retry)
            Logger.w(TAG, "${method.apiName}: ${attempt.failure}; retry ${retry + 1}/${config.maxRetries} in $wait")
            delay(wait)
            retry++
        }
    }

    private suspend fun <W> requestOnce(
        method: LastfmMethod,
        params: Map<String, String>,
        envelope: KSerializer<W>,
    ): Attempt<W> {
        val (response, body) =
            try {
                val response: HttpResponse =
                    httpClient.get(ENDPOINT) {
                        parameter("method", method.apiName)
                        params.forEach { (name, value) ->
                            parameter(name, if (name in PLUS_DOUBLE_DECODED_PARAMS) value.replace("+", "%2B") else value)
                        }
                        parameter("api_key", config.apiKey)
                        parameter("format", "json")
                        header(HttpHeaders.UserAgent, config.userAgent)
                    }
                response to response.bodyAsText()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not retried: offline is better answered at once with a stale cache entry.
                return Attempt.Failed(LastfmResult.NetworkError(e), retryable = false)
            }

        val json =
            try {
                LastfmJson.parseToJsonElement(body) as? JsonObject
            } catch (_: SerializationException) {
                null
            }
        // Checked before the status: Last.fm reports errors with HTTP 200 as often as with 4xx.
        json?.apiErrorOrNull()?.let { error ->
            return Attempt.Failed(error, retryable = error.code in LastfmErrorCode.RETRYABLE)
        }
        val status = response.status.value
        if (!response.status.isSuccess()) {
            return Attempt.Failed(LastfmResult.HttpError(status), retryable = status == 429 || status >= 500)
        }
        if (json == null) {
            return Attempt.Failed(LastfmResult.ParseError(SerializationException("Body is not a JSON object")), retryable = false)
        }
        return try {
            Attempt.Fetched(body, LastfmJson.decodeFromJsonElement(envelope, json))
        } catch (e: IllegalArgumentException) { // SerializationException is one
            Attempt.Failed(LastfmResult.ParseError(e), retryable = false)
        }
    }

    private fun <W> decodeOrNull(
        body: String,
        envelope: KSerializer<W>,
    ): W? =
        try {
            LastfmJson.decodeFromString(envelope, body)
        } catch (_: IllegalArgumentException) {
            null
        }

    private sealed interface Attempt<out W> {
        data class Fetched<W>(
            val body: String,
            val value: W,
        ) : Attempt<W>

        data class Failed(
            val failure: LastfmResult.Failure,
            val retryable: Boolean,
        ) : Attempt<Nothing>
    }

    companion object {
        /** Production wiring: the platform's HTTP engine, the shared rate limiter, a file-backed cache. */
        fun create(
            config: LastfmReadConfig,
            cacheDirectory: Path?,
            fileSystem: FileSystem = FileSystem.SYSTEM,
        ): LastfmReadClient =
            LastfmReadClient(
                config = config,
                httpClient =
                    HttpClient(getEngine()) {
                        install(HttpTimeout) {
                            connectTimeoutMillis = 15_000
                            requestTimeoutMillis = 20_000
                            socketTimeoutMillis = 15_000
                        }
                    },
                cache = ResponseCache(cacheDirectory, fileSystem),
            )

        /**
         * `method?name=value&…` with parameters sorted by name and lower-cased. Last.fm treats names,
         * users and tags case-insensitively, so "Cher" and "cher" share one entry. The API key isn't
         * part of it, so it never lands on disk.
         */
        internal fun cacheKey(
            method: LastfmMethod,
            params: Map<String, String>,
        ): String =
            params.entries
                .sortedBy { it.key }
                .joinToString(separator = "&", prefix = "${method.apiName}?") { "${it.key}=${it.value}" }
                .lowercase()
    }
}

private fun JsonObject.apiErrorOrNull(): LastfmResult.ApiError? {
    val code = (this["error"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return null
    val message = (this["message"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    return LastfmResult.ApiError(code, message)
}
