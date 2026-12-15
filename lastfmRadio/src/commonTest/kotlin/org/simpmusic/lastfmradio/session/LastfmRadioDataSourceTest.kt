package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.api.FakeLastfmServer
import org.simpmusic.lastfmradio.api.SampleResponses
import org.simpmusic.lastfmradio.api.testClient
import kotlin.test.Test
import kotlin.test.assertEquals

class LastfmRadioDataSourceTest {
    @Test
    fun `the library is read page by page, up to the page limit`() =
        runTest {
            // The sample says 12 pages of 2 artists.
            val server = FakeLastfmServer().reply(SampleResponses.USER_TOP_ARTISTS)
            val artists = LastfmRadioDataSource(testClient(server), "test-user").libraryArtists(pageSize = 2, maxPages = 5)
            assertEquals(listOf("1", "2", "3", "4", "5"), server.requests.map { it.url.parameters["page"] }.sortedBy { it?.toInt() })
            assertEquals(10, artists?.size)
        }

    @Test
    fun `a short library stops at its last page`() =
        runTest {
            val threePages = SampleResponses.USER_TOP_ARTISTS.replace("\"totalPages\":\"12\"", "\"totalPages\":\"3\"")
            val server = FakeLastfmServer().reply(threePages)
            LastfmRadioDataSource(testClient(server), "test-user").libraryArtists(pageSize = 2, maxPages = 10)
            assertEquals(3, server.requests.size)
        }
}
