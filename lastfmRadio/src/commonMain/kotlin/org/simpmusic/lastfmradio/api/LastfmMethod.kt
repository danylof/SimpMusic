package org.simpmusic.lastfmradio.api

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Every Last.fm method Last.fm Radio calls (SPEC §3.2), with how long its response stays fresh in
 * [ResponseCache]. A new call is added here first, so its cache lifetime is a decision, not a default.
 *
 * The lifetimes follow how fast the data moves: the similarity graph and artist stats drift over
 * months, the user's charts once a day, and recent scrobbles by the minute.
 */
enum class LastfmMethod(
    val apiName: String,
    val ttl: Duration,
) {
    USER_TOP_ARTISTS("user.getTopArtists", 24.hours),
    USER_TOP_TRACKS("user.getTopTracks", 24.hours),
    USER_RECENT_TRACKS("user.getRecentTracks", 5.minutes),
    USER_LOVED_TRACKS("user.getLovedTracks", 24.hours),
    ARTIST_SIMILAR("artist.getSimilar", 14.days),
    ARTIST_TOP_TRACKS("artist.getTopTracks", 14.days),
    ARTIST_INFO("artist.getInfo", 30.days),

    /** Not in the SPEC §3.2 TTL table; treated like the rest of the graph data. */
    TAG_TOP_ARTISTS("tag.getTopArtists", 14.days),

    /** The user's genres (SPEC §2, Tag). An artist's tags settle like its stats, over months. */
    ARTIST_TOP_TAGS("artist.getTopTags", 30.days),
}

/** Chart periods accepted by `user.getTopArtists` and `user.getTopTracks`. */
enum class LastfmPeriod(
    val apiValue: String,
) {
    WEEK("7day"),
    MONTH("1month"),
    QUARTER("3month"),
    HALF_YEAR("6month"),
    YEAR("12month"),
    OVERALL("overall"),
}
