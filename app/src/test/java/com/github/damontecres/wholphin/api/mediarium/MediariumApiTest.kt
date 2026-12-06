package com.github.damontecres.wholphin.api.mediarium

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class MediariumApiTest {
    @Test
    fun preservesBasePathAndEncodesQueryWithoutExposingKey() {
        val api = MediariumApi("http://localhost:8264/media/", "sample-key")
        val request = api.request("discover", "search", query = "Ёлки & Co")
        assertEquals("/media/api/discover/search", request.url.encodedPath)
        assertEquals("Ёлки & Co", request.url.queryParameter("q"))
        assertEquals("sample-key", request.header("X-Api-Key"))
        assertFalse(request.url.toString().contains("sample-key"))
        assertNull(api.request("version", authenticated = false).header("X-Api-Key"))
        assertEquals("/api/auth/me", MediariumApi("http://localhost:8264", "key").request("auth", "me").url.encodedPath)
    }

    @Test
    fun parsesNativeReadEndpoints() = runTest {
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/api/version" -> """{"version":"4.1.4"}"""
                "/api/auth/me" -> """{"id":2,"username":"family","role":"member","extra":true}"""
                "/api/discover/search" -> """[{"kind":"movie","tmdbId":1,"title":"Test","year":2024,"inLibrary":false}]"""
                "/api/requests" -> """{"requests":null,"pending":0}"""
                "/api/queue" -> """[{"id":1,"title":"Test","status":"importing","progressPct":100.0}]"""
                else -> error("Unexpected path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val api = MediariumApi("http://localhost:8264", "test", transport)
        assertEquals("4.1.4", api.version().version)
        assertEquals("member", api.me().role)
        assertEquals(1, api.search("test").single().tmdbId)
        assertTrue(api.requests().requests.orEmpty().isEmpty())
        val queued = api.queue().single()
        assertEquals(100, queued.displayPercent)
        assertEquals("importing", queued.status)
    }

    @Test
    fun failedAuthorizationRemainsAnError() = runTest {
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(401).message("Unauthorized").body("{}".toResponseBody()).build()
        }.build()
        try {
            MediariumApi("http://localhost:8264", "wrong", transport).me()
            fail("Expected authentication failure")
        } catch (e: MediariumHttpException) {
            assertEquals(401, e.status)
        }
    }

    @Test
    fun doesNotInventProgress() {
        for (value in listOf(null, -1.0, 101.0, Double.NaN)) {
            assertNull(MediariumQueueItem(1, "Test", "queued", progressPct = value).displayPercent)
        }
        assertEquals(99, MediariumQueueItem(1, "Test", "downloading", progressPct = 99.9).displayPercent)
    }
}
