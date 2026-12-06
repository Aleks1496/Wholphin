package com.github.damontecres.wholphin.api.mediarium

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okio.Buffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.boolean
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
    fun sendsNativeMovieAndSeriesRequestsAndDistinguishesApproval() = runTest {
        val seen = mutableListOf<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("POST", request.method)
            assertEquals("member-key", request.header("X-Api-Key"))
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val payload = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            assertEquals(42, payload.getValue("tmdbId").jsonPrimitive.int)
            assertTrue(payload.getValue("searchNow").jsonPrimitive.boolean)
            seen.add(request.url.encodedPath)
            val movie = request.url.encodedPath == "/api/movies"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (movie) 201 else 202).message("OK")
                .body((if (movie) """{"id":7,"status":"missing"}""" else """{"requested":true}""").toResponseBody()).build()
        }.build()
        val api = MediariumApi("http://localhost:8264", "member-key", transport)
        assertEquals(7L, api.addTitle(MediariumTitle("movie", 42, "Test")).id)
        assertTrue(api.addTitle(MediariumTitle("tv", 42, "Test")).requested)
        assertEquals(listOf("/api/movies", "/api/series"), seen)
    }

    @Test
    fun rejectsDuplicateAndUnsupportedTitleLocally() = runTest {
        val transport = OkHttpClient.Builder().addInterceptor {
            error("Invalid title must not be sent")
        }.build()
        val api = MediariumApi("http://localhost:8264", "test", transport)
        for (title in listOf(
            MediariumTitle("movie", 42, "Test", inLibrary = true),
            MediariumTitle("person", 42, "Test"),
            MediariumTitle("movie", 0, "Test"),
        )) {
            try {
                api.addTitle(title)
                fail("Expected invalid title")
            } catch (_: IllegalArgumentException) {
                // rejected before network access
            }
        }
    }

    @Test
    fun onlyConfiguredHomeServerUsesJellyfinSession() {
        val api = MediariumApi.fromJellyfinSession("http://10.4.222.127:8096", "example-session")!!
        val request = api.request("auth", "me")
        assertEquals("10.4.222.127", request.url.host)
        assertEquals(8266, request.url.port)
        assertEquals("example-session", request.header("X-Emby-Token"))
        assertNull(request.header("X-Api-Key"))
        assertFalse(request.url.toString().contains("example-session"))
        for (url in listOf(
            "http://example.org:8096",
            "http://10.4.222.127.example.org:8096",
            "https://10.4.222.127:8096",
            "http://10.4.222.127:8097",
            "http://10.4.222.127:8096/other",
        )) assertNull(MediariumApi.fromJellyfinSession(url, "example-session"))
        assertNull(MediariumApi.fromJellyfinSession("http://10.4.222.127:8096", ""))
    }

    @Test
    fun artworkNeverSendsSessionToExternalHost() {
        val api = MediariumApi.fromJellyfinSession("http://10.4.222.127:8096", "example-session")!!
        val req = api.posterRequest("https://image.tmdb.org/t/p/w500/gf6DpDaOB8B84wYNIFlwCVALhKx.jpg")!!
        assertEquals("10.4.222.127", req.url.host)
        assertEquals(8266, req.url.port)
        assertEquals("/api/img/tmdb/w342/gf6DpDaOB8B84wYNIFlwCVALhKx.jpg", req.url.encodedPath)
        assertEquals("example-session", req.header("X-Emby-Token"))
        for (invalid in listOf(
            "https://example.org/t/p/w500/test.jpg",
            "http://image.tmdb.org/t/p/w500/test.jpg",
            "https://image.tmdb.org.evil.invalid/t/p/w500/test.jpg",
            "https://image.tmdb.org/t/p/w500/test.jpg?redirect=1",
            "https://image.tmdb.org/t/p/w500/test%2Ffile.jpg",
        )) assertNull(api.posterRequest(invalid))
    }

    @Test
    fun retriesReadTransportFailureAndParsesTrackedLibrary() = runTest {
        var calls = 0
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            assertEquals("GET", chain.request().method)
            assertEquals("/api/home/library", chain.request().url.encodedPath)
            assertEquals("close", chain.request().header("Connection"))
            if (calls == 1) throw java.io.IOException("unexpected end of stream")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""[{"id":7,"kind":"movie","tmdbId":42,"title":"Test","status":"missing"}]""".toResponseBody()).build()
        }.build()
        val api = MediariumApi("http://localhost:8264", "test", transport)
        assertEquals("missing", api.library().single().status)
        assertEquals(2, calls)
    }

    @Test
    fun neverRetriesTitleWriteAfterTransportFailure() = runTest {
        var calls = 0
        val transport = OkHttpClient.Builder().addInterceptor {
            calls++
            throw java.io.IOException("unexpected end of stream")
        }.build()
        val api = MediariumApi("http://localhost:8264", "test", transport)
        try {
            api.addTitle(MediariumTitle("movie", 42, "Test"))
            fail("Expected write failure")
        } catch (_: java.io.IOException) {
            assertEquals(1, calls)
        }
    }

    @Test
    fun trackedTitleRetainsArtworkAndRealProgress() {
        val waiting = MediariumLibraryItem(7, "movie", 42, "Test", "missing", 2020,
            "https://image.tmdb.org/t/p/w500/test.jpg", "Summary").asTitle()
        assertTrue(waiting.inLibrary)
        assertEquals("missing", waiting.status)
        assertEquals(2020, waiting.year)
        assertEquals("Summary", waiting.overview)
        assertEquals("https://image.tmdb.org/t/p/w500/test.jpg", waiting.posterUrl)
        assertNull(waiting.displayPercent)
        assertEquals(42, waiting.copy(status = "downloading", progressPct = 42.5).displayPercent)
        assertNull(waiting.copy(progressPct = 101.0).displayPercent)
        val show = MediariumLibraryItem(8, "tv", 42, "Show", "partial", episodeCount = 10, downloadedCount = 3).asTitle()
        assertEquals(10, show.episodeCount)
        assertEquals(3, show.downloadedCount)
        assertNull(show.displayPercent)
    }

    @Test
    fun doesNotInventProgress() {
        for (value in listOf(null, -1.0, 101.0, Double.NaN)) {
            assertNull(MediariumQueueItem(1, "Test", "queued", progressPct = value).displayPercent)
        }
        assertEquals(99, MediariumQueueItem(1, "Test", "downloading", progressPct = 99.9).displayPercent)
    }
}
