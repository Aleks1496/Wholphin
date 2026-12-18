package com.github.damontecres.wholphin.api.homemedia

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okio.Buffer
import com.github.damontecres.wholphin.ui.discover.coreReferenceExpired
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import okhttp3.Request
import java.io.IOException

class HomeMediaApiTest {
    @Test
    fun currentJellyfinSessionUsesOnlyItsExactTlsOrigin() {
        val token = "fixture-session-token-123"
        val api = requireNotNull(HomeMediaApi.fromJellyfinSession("https://jellyfin.example.invalid:8443/", token))
        val request = api.searchRequest("Fixture", "movie")
        assertEquals("https://jellyfin.example.invalid:8443/api/home-media/catalogue/search", request.url.toString())
        assertEquals("Bearer $token", request.header("Authorization"))
        for (invalid in listOf(
            "http://jellyfin.example.invalid/",
            "https://jellyfin.example.invalid/jellyfin/",
            "https://user:pass@jellyfin.example.invalid/",
            "https://jellyfin.example.invalid/?other=1",
            "https://jellyfin.example.invalid/#fragment",
        )) assertNull(HomeMediaApi.fromJellyfinSession(invalid, token))
        assertNull(HomeMediaApi.fromJellyfinSession("https://jellyfin.example.invalid/", "short"))
    }

    @Test
    fun savedHomeJellyfinProfileAutomaticallyUsesOnlyFixedLanCore() {
        val token = "fixture-session-token-123"
        val api = requireNotNull(HomeMediaApi.fromJellyfinSession("http://10.4.222.127:8096", token))
        val req = api.searchRequest("Fixture", "movie")
        assertEquals("http://10.4.222.127:8097/api/home-media/catalogue/search", req.url.toString())
        assertEquals("Bearer $token", req.header("Authorization"))
        val session = "hs_" + "b".repeat(48)
        val media = api.mediaUrl(session)
        assertEquals("http://10.4.222.127:8097/api/home-media/streams/$session/media", media.toString())
        val range = api.authorizeMediaRequest(session, Request.Builder().url(media).header("Range", "bytes=2-5").build())
        assertEquals("Bearer $token", range.header("Authorization"))
        assertEquals("bytes=2-5", range.header("Range"))
        for (invalid in listOf(
            "http://10.4.222.128:8096/", "http://10.4.222.127:8097/",
            "http://10.4.222.127:8096/jellyfin/", "http://10.4.222.127:8096/?x=1",
            "http://user:pass@10.4.222.127:8096/", "http://193.47.33.48:8096/",
            "http://media.moyakoptilnya.ru:8096/"
        )) assertNull(HomeMediaApi.fromJellyfinSession(invalid, token))
        assertNull(HomeMediaApi.fromJellyfinSession("http://10.4.222.127:8096/", "short"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun directConstructorCannotBypassExistingProfile() {
        HomeMediaApi("http://10.4.222.127:8097/", "fixture-token")
    }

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

    @Test
    fun mediaAuthorizationPreservesRangeAndKeepsTokenOutOfUrl() {
        val api = HomeMediaApi("https://core.example.invalid", "fixture-token")
        val session = "hs_" + "b".repeat(48)
        val url = api.mediaUrl(session)
        assertEquals("/api/home-media/streams/$session/media", url.encodedPath)
        assertNull(url.query)
        val request = Request.Builder().url(url)
            .header("Range", "bytes=1048576-2097151")
            .header("Cookie", "unrelated=secret")
            .build()
        val authorized = api.authorizeMediaRequest(session, request)
        assertEquals("bytes=1048576-2097151", authorized.header("Range"))
        assertEquals("Bearer fixture-token", authorized.header("Authorization"))
        assertEquals("identity", authorized.header("Accept-Encoding"))
        assertNull(authorized.header("Cookie"))
        assertNull(request.header("Authorization"))
        assertTrue(!authorized.url.toString().contains("fixture-token"))
    }

    @Test(expected = IOException::class)
    fun mediaRejectsForeignOrigin() {
        val api = HomeMediaApi("https://core.example.invalid", "fixture-token")
        api.authorizeMediaRequest("hs_" + "b".repeat(48),
            Request.Builder().url("https://other.example.invalid/video").build())
    }

    @Test(expected = IOException::class)
    fun mediaRejectsDifferentSession() {
        val api = HomeMediaApi("https://core.example.invalid", "fixture-token")
        api.authorizeMediaRequest("hs_" + "b".repeat(48),
            Request.Builder().url(api.mediaUrl("hs_" + "a".repeat(48))).build())
    }

    @Test(expected = IOException::class)
    fun mediaRejectsQueryParameter() {
        val api = HomeMediaApi("https://core.example.invalid", "fixture-token")
        val session = "hs_" + "b".repeat(48)
        val url = api.mediaUrl(session).newBuilder().addQueryParameter("token", "untrusted").build()
        api.authorizeMediaRequest(session, Request.Builder().url(url).build())
    }

    @Test
    fun progressCarriesExactRevisionAndAllowsRewind() {
        val api = HomeMediaApi("https://core.example.invalid", "fixture-token")
        val session = "hs_" + "b".repeat(48)
        val request = api.progressRequest(session, 2, 1000, 90000, false, ULong.MAX_VALUE)
        assertEquals("PUT", request.method)
        assertEquals("/api/home-media/streams/$session/progress", request.url.encodedPath)
        val buffer = Buffer()
        requireNotNull(request.body).writeTo(buffer)
        assertEquals(
            """{"fileId":2,"positionMs":1000,"durationMs":90000,"completed":false,"revision":18446744073709551615}""",
            buffer.readUtf8(),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun progressRejectsUnknownDuration() {
        HomeMediaApi("https://core.example.invalid", "fixture-token")
            .progressRequest("hs_" + "b".repeat(48), 2, 0, 0, false, 0uL)
    }

    @Test
    fun playbackKeepsSessionAliveThenCloses() = runTest {
        val events = mutableListOf<String>()
        val result = runCorePlayback(
            heartbeat = { events += "heartbeat" },
            close = { events += "close" },
        ) {
            try {
                delay(65_000)
                "finished"
            } finally {
                events += "release"
            }
        }
        assertEquals("finished", result)
        assertEquals(listOf("heartbeat", "heartbeat", "heartbeat", "release", "close"), events)
    }

    @Test
    fun cancellingPlaybackStillReleasesThenCloses() = runTest {
        val events = mutableListOf<String>()
        val job = launch {
            runCorePlayback(
                heartbeat = { events += "heartbeat" },
                close = { delay(100); events += "close" },
            ) {
                try {
                    delay(100_000)
                } finally {
                    events += "release"
                }
            }
        }
        delay(1)
        job.cancelAndJoin()
        assertEquals(listOf("heartbeat", "release", "close"), events)
    }

    @Test
    fun failedHeartbeatEndsPlaybackAndCloses() = runTest {
        val events = mutableListOf<String>()
        var count = 0
        try {
            runCorePlayback(
                heartbeat = { if (++count == 2) throw IOException("fixture"); events += "heartbeat" },
                close = { events += "close" },
            ) {
                try {
                    delay(100_000)
                } finally {
                    events += "release"
                }
            }
            throw AssertionError("Expected heartbeat failure")
        } catch (_: IOException) {
            assertEquals(listOf("heartbeat", "release", "close"), events)
        }
    }

    private fun progressFixture() = CoreProgress(
        fileId = 2,
        key = "a".repeat(64),
        fileName = "fixture.mkv",
        positionMs = 20_000,
        durationMs = 90_000,
        completed = false,
        revision = 7uL,
        updatedAt = "2026-12-15T00:00:00Z",
    )

    @Test
    fun trackerResumesAndSerializesRewindWithAcknowledgedRevision() = runTest {
        val initial = progressFixture()
        val revisions = mutableListOf<ULong>()
        val tracker = CoreProgressTracker(initial) { position, duration, completed, revision ->
            revisions += revision
            initial.copy(positionMs = position, durationMs = duration,
                completed = completed, revision = revision + 1uL)
        }
        assertEquals(20_000L, tracker.resumePositionMs)
        tracker.record(20_000, 90_000, false)
        tracker.record(5_000, 90_000, false)
        tracker.record(5_000, 90_000, false)
        tracker.record(90_000, 90_000, true)
        assertEquals(listOf(7uL, 8uL), revisions)
    }

    @Test
    fun trackerDoesNotReplayUncertainWrite() = runTest {
        var attempts = 0
        val tracker = CoreProgressTracker(progressFixture()) { _, _, _, _ ->
            attempts++
            throw IOException("fixture")
        }
        try {
            tracker.record(30_000, 90_000, false)
            throw AssertionError("Expected failed write")
        } catch (_: IOException) {
            tracker.record(40_000, 90_000, false)
        }
        assertEquals(1, attempts)
    }

    @Test
    fun completedPlaybackRestartsAndUnknownDurationDoesNotWrite() = runTest {
        var attempts = 0
        val initial = progressFixture().copy(completed = true)
        val tracker = CoreProgressTracker(initial) { _, _, _, _ ->
            attempts++
            initial
        }
        assertEquals(0L, tracker.resumePositionMs)
        tracker.record(0, -1, false)
        assertEquals(0, attempts)
    }

    @Test
    fun catalogueReferenceExpiryUsesMonotonicSearchStart() {
        assertTrue(!coreReferenceExpired(1_000L, 600_999L, 600))
        assertTrue(coreReferenceExpired(1_000L, 601_000L, 600))
        assertTrue(coreReferenceExpired(1_000L, 999L, 600))
        assertTrue(coreReferenceExpired(1_000L, 1_000L, 0))
    }
}
