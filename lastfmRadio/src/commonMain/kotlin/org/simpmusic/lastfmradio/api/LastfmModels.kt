/*
 * Ported from Pano Scrobbler by kawaiiDango (https://github.com/kawaiiDango/pano-scrobbler), file
 * LastfmDataClasses.kt in composeApp/src/commonMain/kotlin/com/arn/scrobble/api/lastfm/.
 * Pano Scrobbler is licensed under the GNU General Public License v3, and so is this file.
 *
 * Changes for Last.fm Radio: trimmed to the artists and tracks of the methods in [LastfmMethod];
 * albums, images, wikis, users and all write-side types dropped, and tags cut to a name and count;
 * artist.getInfo's nested `stats` is flattened into [LfmArtist] by the client instead of through
 * constructor defaults.
 */
@file:OptIn(ExperimentalSerializationApi::class)

package org.simpmusic.lastfmradio.api

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * An artist as Last.fm lists it. Which fields are filled depends on the method, and [playcount]
 * means different things depending on where the artist came from:
 *
 * | Source               | [playcount]        | [listeners] | [userplaycount] | [match] | [rank] |
 * |----------------------|--------------------|-------------|-----------------|---------|--------|
 * | user.getTopArtists   | the user's plays   | –           | –               | –       | yes    |
 * | tag.getTopArtists    | –                  | –           | –               | –       | yes    |
 * | artist.getSimilar    | –                  | –           | –               | yes     | –      |
 * | artist.getInfo       | global plays       | global      | if `username`   | –       | –      |
 */
@Serializable
data class LfmArtist(
    // Non-extended recent tracks name the artist under "#text".
    @JsonNames("#text")
    val name: String,
    val url: String? = null,
    @Serializable(with = LenientLongSerializer::class)
    val playcount: Long? = null,
    @Serializable(with = LenientLongSerializer::class)
    val listeners: Long? = null,
    @Serializable(with = LenientLongSerializer::class)
    val userplaycount: Long? = null,
    /** artist.getSimilar: Last.fm's co-listening similarity to the queried artist, in [0, 1]. */
    @Serializable(with = LenientFloatSerializer::class)
    val match: Float? = null,
    @SerialName("@attr")
    val attr: LfmEntryAttr? = null,
) {
    /** 1-based position in a top list, when the list has one. */
    val rank: Int? get() = attr?.rank
}

/**
 * A track as Last.fm lists it.
 *
 * - user.getTopTracks: [playcount] is the user's plays, [duration] is filled, [rank] is set.
 * - artist.getTopTracks: [playcount] and [listeners] are global, [rank] is set.
 * - user.getRecentTracks: [date] is the scrobble time (null for the track playing right now, see
 *   [isNowPlaying]); with `extended=1`, [loved] is filled.
 * - user.getLovedTracks: [date] is when it was loved.
 */
@Serializable
data class LfmTrack(
    val name: String,
    @Serializable(with = ArtistOrNameSerializer::class)
    val artist: LfmArtist,
    val url: String? = null,
    /** Seconds as Last.fm sends them, 0 when unknown; use [durationSeconds]. */
    @Serializable(with = LenientIntSerializer::class)
    val duration: Int? = null,
    @Serializable(with = LenientLongSerializer::class)
    val playcount: Long? = null,
    @Serializable(with = LenientLongSerializer::class)
    val listeners: Long? = null,
    /** Epoch seconds. */
    @Serializable(with = LastfmDateSerializer::class)
    val date: Long? = null,
    @Serializable(with = LenientBooleanSerializer::class)
    val loved: Boolean? = null,
    @SerialName("@attr")
    val attr: LfmEntryAttr? = null,
) {
    val rank: Int? get() = attr?.rank
    val isNowPlaying: Boolean get() = attr?.nowplaying == true
    val durationSeconds: Int? get() = duration?.takeIf { it > 0 }
}

/** artist.getTopTags: a tag and how strongly listeners apply it, 0–100 relative to the artist's top tag. */
@Serializable
data class LfmTag(
    val name: String,
    @Serializable(with = LenientIntSerializer::class)
    val count: Int? = null,
)

/** Last.fm's per-entry `@attr`. */
@Serializable
data class LfmEntryAttr(
    @Serializable(with = LenientIntSerializer::class)
    val rank: Int? = null,
    @Serializable(with = LenientBooleanSerializer::class)
    val nowplaying: Boolean? = null,
)

/** One page of a paged list. Unpaged lists (artist.getSimilar) come back as a single page. */
data class LfmPage<T>(
    val items: List<T>,
    val page: Int,
    val totalPages: Int,
    val total: Int,
)

// Response envelopes. Internal: callers get the unwrapped lists and pages.

@Serializable
internal data class PageAttr(
    @Serializable(with = LenientIntSerializer::class)
    val page: Int? = null,
    @Serializable(with = LenientIntSerializer::class)
    val totalPages: Int? = null,
    @Serializable(with = LenientIntSerializer::class)
    val total: Int? = null,
)

@Serializable
internal data class ArtistList(
    @Serializable(with = ArtistListSerializer::class)
    val artist: List<LfmArtist> = emptyList(),
    @SerialName("@attr")
    val attr: PageAttr? = null,
) {
    fun toPage() = pageOf(artist, attr)
}

@Serializable
internal data class TrackList(
    @Serializable(with = TrackListSerializer::class)
    val track: List<LfmTrack> = emptyList(),
    @SerialName("@attr")
    val attr: PageAttr? = null,
) {
    fun toPage() = pageOf(track, attr)
}

private fun <T> pageOf(
    items: List<T>,
    attr: PageAttr?,
) = LfmPage(
    items = items,
    page = attr?.page ?: 1,
    totalPages = attr?.totalPages ?: 1,
    total = attr?.total ?: items.size,
)

@Serializable
internal data class TopArtistsResponse(
    val topartists: ArtistList,
)

@Serializable
internal data class TopTracksResponse(
    val toptracks: TrackList,
)

@Serializable
internal data class RecentTracksResponse(
    val recenttracks: TrackList,
)

@Serializable
internal data class LovedTracksResponse(
    val lovedtracks: TrackList,
)

@Serializable
internal data class TagList(
    @Serializable(with = TagListSerializer::class)
    val tag: List<LfmTag> = emptyList(),
)

@Serializable
internal data class TopTagsResponse(
    val toptags: TagList,
)

@Serializable
internal data class SimilarArtistsResponse(
    val similarartists: ArtistList,
)

@Serializable
internal data class ArtistInfoResponse(
    val artist: ArtistInfo,
) {
    fun toArtist() =
        LfmArtist(
            name = artist.name,
            url = artist.url,
            playcount = artist.stats?.playcount,
            listeners = artist.stats?.listeners,
            userplaycount = artist.stats?.userplaycount,
        )
}

@Serializable
internal data class ArtistInfo(
    val name: String,
    val url: String? = null,
    val stats: ArtistStats? = null,
)

@Serializable
internal data class ArtistStats(
    @Serializable(with = LenientLongSerializer::class)
    val listeners: Long? = null,
    @Serializable(with = LenientLongSerializer::class)
    val playcount: Long? = null,
    @Serializable(with = LenientLongSerializer::class)
    val userplaycount: Long? = null,
)
