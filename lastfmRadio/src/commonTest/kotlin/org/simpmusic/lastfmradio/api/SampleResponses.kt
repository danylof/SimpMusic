package org.simpmusic.lastfmradio.api

/**
 * Hand-written responses in the shapes Last.fm documents and actually sends, including its quirks.
 * Synthetic on purpose: recorded responses are personal listening data and live in the gitignored
 * fixtures folder (SPEC §6.3).
 */
internal object SampleResponses {
    const val USER_TOP_ARTISTS =
        """{"topartists":{"artist":[
        {"streamable":"0","image":[{"size":"small","#text":""}],"mbid":"","url":"https://www.last.fm/music/Boards+of+Canada","playcount":"1520","@attr":{"rank":"1"},"name":"Boards of Canada"},
        {"streamable":"0","image":[],"mbid":"","url":"https://www.last.fm/music/Burial","playcount":"987","@attr":{"rank":"2"},"name":"Burial"}],
        "@attr":{"user":"test-user","totalPages":"12","page":"1","perPage":"2","total":"24"}}}"""

    /** One similar artist: Last.fm sends the bare object, not a one-element array. */
    const val SIMILAR_SINGLE =
        """{"similarartists":{"artist":{"name":"Sonny & Cher","mbid":"","match":"1","url":"https://www.last.fm/music/Sonny+&+Cher","image":[],"streamable":"0"},
        "@attr":{"artist":"Cher"}}}"""

    /** `match` as a string, as a number, and as garbage. */
    const val SIMILAR_MIXED_NUMBERS =
        """{"similarartists":{"artist":[{"name":"Four Tet","match":"0.85"},{"name":"Jon Hopkins","match":0.42},{"name":"Mystery","match":"n/a"}],
        "@attr":{"artist":"Burial"}}}"""

    const val SIMILAR_EMPTY = """{"similarartists":{"artist":[],"@attr":{"artist":"Nobody"}}}"""

    /** What an empty chart looks like: the list key is missing and a text node sits in its place. */
    const val TOP_TRACKS_PLACEHOLDER =
        """{"toptracks":{"#text":"\n","@attr":{"artist":"Nobody","page":"1","perPage":"50","totalPages":"0","total":"0"}}}"""

    const val USER_TOP_TRACKS =
        """{"toptracks":{"track":[
        {"streamable":{"fulltrack":"0","#text":"0"},"mbid":"","name":"Roygbiv","image":[],"artist":{"url":"https://www.last.fm/music/Boards+of+Canada","name":"Boards of Canada","mbid":""},"url":"https://www.last.fm/music/Boards+of+Canada/_/Roygbiv","duration":"151","@attr":{"rank":"1"},"playcount":"57"},
        {"name":"Untitled","artist":{"name":"Burial"},"duration":"0","@attr":{"rank":"2"},"playcount":"12"}],
        "@attr":{"user":"test-user","totalPages":"1","page":"1","perPage":"1000","total":"2"}}}"""

    const val ARTIST_TOP_TRACKS =
        """{"toptracks":{"track":[
        {"name":"Archangel","playcount":"9876543","listeners":"876543","mbid":"","url":"https://www.last.fm/music/Burial/_/Archangel","streamable":"0","artist":{"name":"Burial","mbid":"","url":"https://www.last.fm/music/Burial"},"image":[],"@attr":{"rank":"1"}},
        {"name":"Near Dark","playcount":"3456789","listeners":"456789","artist":{"name":"Burial"},"@attr":{"rank":"2"}}],
        "@attr":{"artist":"Burial","page":"1","perPage":"50","totalPages":"1","total":"2"}}}"""

    /** extended=1: artists as objects with `name`, `loved` flags, and the now-playing entry first (no date). */
    const val RECENT_TRACKS_EXTENDED =
        """{"recenttracks":{"track":[
        {"artist":{"url":"https://www.last.fm/music/Burial","name":"Burial","image":[],"mbid":""},"mbid":"","name":"Archangel","image":[],"streamable":"0","album":{"mbid":"","#text":"Untrue"},"url":"https://www.last.fm/music/Burial/_/Archangel","@attr":{"nowplaying":"true"},"loved":"0"},
        {"artist":{"url":"https://www.last.fm/music/Four+Tet","name":"Four Tet","image":[],"mbid":""},"date":{"uts":"1700000000","#text":"14 Nov 2023, 22:13"},"mbid":"","name":"Baby","image":[],"streamable":"0","album":{"mbid":"","#text":"Sixteen Oceans"},"url":"https://www.last.fm/music/Four+Tet/_/Baby","loved":"1"}],
        "@attr":{"user":"test-user","totalPages":"3","page":"1","perPage":"2","total":"6"}}}"""

    /** Without extended=1 the artist name sits under "#text"; one track arrives as a bare object. */
    const val RECENT_TRACKS_PLAIN_SINGLE =
        """{"recenttracks":{"track":{"artist":{"mbid":"","#text":"Burial"},"name":"Archangel","date":{"uts":"1700000000","#text":"14 Nov 2023, 22:13"},"url":"https://www.last.fm/music/Burial/_/Archangel"},
        "@attr":{"user":"test-user","totalPages":"1","page":"1","perPage":"50","total":"1"}}}"""

    const val LOVED_TRACKS =
        """{"lovedtracks":{"track":[{"artist":{"url":"https://www.last.fm/music/Burial","name":"Burial","mbid":""},"date":{"uts":"1690000000","#text":"22 Jul 2023, 04:26"},"mbid":"","url":"https://www.last.fm/music/Burial/_/Archangel","name":"Archangel","image":[],"streamable":{"fulltrack":"0","#text":"0"}}],
        "@attr":{"user":"test-user","totalPages":"1","page":"1","perPage":"1000","total":"1"}}}"""

    /** artist.getInfo with username: counts are nested under `stats`. */
    const val ARTIST_INFO =
        """{"artist":{"name":"Burial","mbid":"","url":"https://www.last.fm/music/Burial","image":[],"streamable":"0","ontour":"0",
        "stats":{"listeners":"1234567","playcount":"98765432","userplaycount":"321"},
        "similar":{"artist":[{"name":"Four Tet","url":"https://www.last.fm/music/Four+Tet","image":[]}]},
        "tags":{"tag":[{"name":"dubstep","url":"https://www.last.fm/tag/dubstep"}]},
        "bio":{"published":"01 Jan 2006","summary":"…","content":"…"}}}"""

    /** artist.getTopTags: counts are 0–100, relative to the top tag. */
    const val ARTIST_TOP_TAGS =
        """{"toptags":{"tag":[{"count":100,"name":"dubstep","url":"https://www.last.fm/tag/dubstep"},
        {"count":"61","name":"electronic","url":"https://www.last.fm/tag/electronic"},
        {"count":0,"name":"seen live","url":"https://www.last.fm/tag/seen+live"}],"@attr":{"artist":"Burial"}}}"""

    /** An artist with a single tag gets an object, not a one-element list. */
    const val ARTIST_TOP_TAGS_SINGLE =
        """{"toptags":{"tag":{"count":100,"name":"ambient","url":"https://www.last.fm/tag/ambient"},"@attr":{"artist":"Nobody"}}}"""

    const val ERROR_NOT_FOUND ="""{"error":6,"message":"The artist you supplied could not be found","links":[]}"""

    const val ERROR_RATE_LIMIT = """{"error":29,"message":"Rate Limit Exceeded"}"""

    /** Same shape, code as a string. */
    const val ERROR_TEMPORARY = """{"error":"16","message":"There was a temporary error processing your request. Please try again"}"""

    const val HTML_503 = "<html><body><h1>503 Service Unavailable</h1></body></html>"
}
