package com.github.damontecres.wholphin.api.homemedia

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okio.Buffer

class HomeMediaApiTest {
    @Test
    fun searchUsesFixedTlsRouteAndBearerHeader() {
        val api = HomeMediaApi("https://core.example.invalid", "fixture-token")
        val request = api.searchRequest("  Маша и Медведь  ", "tv")
        assertEquals("POST", request.method)
        assertEquals("https://core.example.invalid/api/home-media/catalogue/search", request.url.toString())
        assertEquals("Bearer fixture-token", request.header("Authorization"))
        val buffer = Buffer()
        requireNotNull(request.body).writeTo(buffer)
        assertEquals("""{"query":"Маша и Медведь","kind":"tv"}""", buffer.readUtf8())
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesCleartextOrigin() {
        HomeMediaApi("http://core.example.invalid", "fixture-token")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesCredentialsInOrigin() {
        HomeMediaApi("https://user:pass@core.example.invalid", "fixture-token")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesInvalidKind() {
        HomeMediaApi("https://core.example.invalid", "fixture-token")
            .searchRequest("Fixture", "other")
    }

    @Test
    fun preservesUnknownAndZeroSeedersAndLargeSizes() {
        val result = decodeCatalogue(
            """
            {
              "metadataStatus":"answered",
              "groups":[{"identity":{"kind":"tv","tmdbId":46080,"title":"Fixture","year":2009},
                "releases":[{"releaseRef":"hm_fixture","sourceId":"s1","sourceName":"Fixture",
                  "title":"Episode","sizeBytes":5000000000,"seeders":null}]}],
              "unresolved":[{"release":{"releaseRef":"hm_other","sourceId":"s1","sourceName":"Fixture",
                "title":"Other","sizeBytes":100,"seeders":0},"reason":"no_exact_identity"}],
              "sources":[{"sourceId":"s1","status":"partial","count":2,"coverage":"unknown"}],
              "referenceTtlSeconds":600,
              "futureField":true
            }
            """.trimIndent(),
        )
        assertEquals(46080L, result.groups.single().identity.tmdbId)
        assertEquals(5000000000L, result.groups.single().releases.single().sizeBytes)
        assertNull(result.groups.single().releases.single().seeders)
        assertEquals(0, result.unresolved.single().release.seeders)
        assertEquals("partial", result.sources.single().status)
        assertEquals(600, result.referenceTtlSeconds)
    }

    @Test
    fun metadataOutageIsNotAnEmptySuccessfulCatalogue() {
        val result = decodeCatalogue(
            """{"metadataStatus":"unavailable","groups":[],"unresolved":[],"sources":[],"referenceTtlSeconds":600}""",
        )
        assertEquals("unavailable", result.metadataStatus)
        assertTrue(result.groups.isEmpty())
    }

    @Test
    fun streamRequestsUseOnlyOpaqueReferencesAndFixedRoutes() {
        val api = HomeMediaApi("https://core.example.invalid", "fixture-token")
        val ref = "hm_" + "a".repeat(48)
        val session = "hs_" + "b".repeat(48)
        val open = api.openRequest(ref)
        assertEquals("POST", open.method)
        assertEquals("/api/home-media/streams", open.url.encodedPath)
        val buffer = Buffer()
        requireNotNull(open.body).writeTo(buffer)
        assertEquals("""{"releaseRef":"$ref"}""", buffer.readUtf8())
        val select = api.selectRequest(session, 3)
        assertEquals("/api/home-media/streams/$session/file", select.url.encodedPath)
        requireNotNull(select.body).writeTo(buffer)
        assertEquals("""{"fileId":3}""", buffer.readUtf8())
        val close = api.streamRequest("DELETE", session)
        assertEquals("/api/home-media/streams/$session", close.url.encodedPath)
        assertEquals("Bearer fixture-token", close.header("Authorization"))
        assertNull(close.body)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesArbitraryTorrentUrl() {
        HomeMediaApi("https://core.example.invalid", "fixture-token")
            .openRequest("https://example.invalid/torrent")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesPathInjectionInSessionId() {
        HomeMediaApi("https://core.example.invalid", "fixture-token")
            .streamRequest("GET", "../history")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesUnselectedFileId() {
        HomeMediaApi("https://core.example.invalid", "fixture-token")
            .selectRequest("hs_" + "a".repeat(48), 0)
    }
}
