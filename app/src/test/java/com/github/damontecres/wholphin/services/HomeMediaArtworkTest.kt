package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.SeerrItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeMediaArtworkTest {
    private val server = "http://example.test:5055"

    @Test
    fun optInOnly() {
        assertNull(homeMediaPosterUrl(server, false, SeerrItemType.MOVIE, 550, "/poster.jpg"))
        assertNull(homeMediaPosterUrl(server, true, SeerrItemType.PERSON, 550, "/profile.jpg"))
    }

    @Test
    fun typedIdsAndLocalServer() {
        assertEquals("$server/imageproxy/home-media/movie/550/poster.jpg", homeMediaPosterUrl("$server/", true, SeerrItemType.MOVIE, 550, "/poster.jpg"))
        assertEquals("$server/imageproxy/home-media/tv/550/poster.jpg", homeMediaPosterUrl(server, true, SeerrItemType.TV, 550, "/poster.jpg"))
        assertNull(homeMediaPosterUrl(server, true, SeerrItemType.TV, -1, null))
        assertNull(homeMediaPosterUrl(server, true, SeerrItemType.TV, null, null))
    }

    @Test
    fun noArbitraryRemoteUrlsOrTraversal() {
        for (invalid in listOf(null, "https://evil.test/poster.jpg", "/../poster.jpg", "/p.jpg?key=secret", "/p.svg")) {
            assertEquals("$server/imageproxy/home-media/movie/550/none", homeMediaPosterUrl(server, true, SeerrItemType.MOVIE, 550, invalid))
        }
    }
}
