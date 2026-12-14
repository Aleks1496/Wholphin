package com.github.damontecres.wholphin.api.mediarium

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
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
    fun groupedCatalogueRequestUsesReadOnlyContractAndDiscardsExtraFields() = runTest {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests.incrementAndGet()
            assertEquals("GET", req.method)
            assertEquals("/api/home-media/availability", req.url.encodedPath)
            assertEquals("Open example & Co", req.url.queryParameter("q"))
            assertEquals("1", req.url.queryParameter("grouped"))
            assertEquals("fixture-key", req.header("X-Api-Key"))
            assertFalse(req.url.toString().contains("fixture-key"))
            val body = """
                {"query":"Open example & Co","returnedCount":1,"eligibleCount":1,
                 "omittedCount":0,"truncated":false,"resolvedGroups":1,"unresolvedReleases":0,
                 "groups":[{"kind":"movie","tmdbId":42,"title":"Open example","year":2020,
                 "match":"exactTitleYear","releaseCount":1,"extra":"unneeded value"}]}
            """.trimIndent()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val api = MediariumApi("http://localhost:8264", "fixture-key", transport)
        val snapshot = api.groupedCatalog(" Open example & Co ")
        assertEquals(42, snapshot.titles.single().tmdbId)
        assertFalse(snapshot.toString().contains("unneeded value"))
        assertEquals(1, requests.get())
        for (invalid in listOf("", " ", "a".repeat(201), "a\nb")) {
            assertTrue(runCatching { api.groupedCatalog(invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(1, requests.get())
    }

    @Test
    fun groupedCatalogueAuthorizationFailureIsNotAnEmptySnapshot() = runTest {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(403).message("Forbidden").body("{}".toResponseBody()).build()
        }.build()
        val api = MediariumApi("http://localhost:8264", "fixture-key", transport)
        val error = runCatching { api.groupedCatalog("Open example") }.exceptionOrNull()
        assertTrue(error is MediariumHttpException)
        assertEquals(403, (error as MediariumHttpException).status)
        assertEquals(1, requests.get())
    }


    @Test
    fun groupedCatalogMetadataKeepsTypedIdentitiesAndUnresolvedCountSeparate() {
        val raw = """
            {"query":"Example","returnedCount":4,"eligibleCount":4,"omittedCount":0,"truncated":false,
             "searchCompleteness":"unknown","resolvedGroups":2,"unresolvedReleases":1,
             "groups":[
               {"kind":"movie","tmdbId":42,"title":"Example","year":2020,"match":"exactTitleYear","releaseCount":2},
               {"kind":"tv","tmdbId":42,"title":"Example","year":2020,"match":"exactTitleYear","releaseCount":1},
               {"kind":"unknown","title":"Unidentified example","match":"unresolved","releaseCount":1}
             ]}
        """.trimIndent()
        val snapshot = MediariumGroupedCatalog.decode(raw, "Example")
        assertEquals(listOf("movie", "tv"), snapshot.titles.map { it.kind })
        assertEquals(1, snapshot.unresolvedCount)
        assertEquals(4, snapshot.coverage.returnedCount)
        assertEquals("Определено произведений: 2", snapshot.summaryLines().takeLast(2).first())
        assertEquals("Записей без точного соответствия: 1", snapshot.summaryLines().last())
    }

    @Test
    fun groupedCatalogMetadataRejectsMismatchedCountsAndGuessedIdentities() {
        val raw = """
            {"query":"Example","returnedCount":1,"eligibleCount":1,"omittedCount":0,"truncated":false,
             "resolvedGroups":1,"unresolvedReleases":0,
             "groups":[{"kind":"movie","tmdbId":42,"title":"Example","year":2020,"match":"exactTitleYear","releaseCount":1}]}
        """.trimIndent()
        for (invalid in listOf(
            raw.replace("\"returnedCount\":1", "\"returnedCount\":2"),
            raw.replace("\"resolvedGroups\":1", "\"resolvedGroups\":0"),
            raw.replace("\"match\":\"exactTitleYear\"", "\"match\":\"guessed\""),
            raw.replace("\"tmdbId\":42", "\"tmdbId\":0"),
            raw.replace("\"kind\":\"movie\"", "\"kind\":\"unknown\""),
        )) {
            assertTrue(runCatching { MediariumGroupedCatalog.decode(invalid, "Example") }.isFailure)
        }
        assertTrue(runCatching { MediariumGroupedCatalog.decode(raw, "Different query") }.isFailure)
    }

    @Test
    fun groupedCatalogMetadataEmptyResultRetainsUnknownCoverage() {
        val snapshot = MediariumGroupedCatalog.decode(
            """{"query":"Example","returnedCount":0,"eligibleCount":0,"omittedCount":0,"truncated":false,"groups":[],"resolvedGroups":0,"unresolvedReleases":0}""",
            "Example",
        )
        assertTrue(snapshot.titles.isEmpty())
        assertEquals(0, snapshot.unresolvedCount)
        assertTrue(snapshot.summaryLines().contains("Полнота поисковой выдачи не подтверждена"))
    }


    @Test
    fun searchCoverageDistinguishesLocalLimitAndUnknownUpstreamCoverage() {
        val json = Json { ignoreUnknownKeys = true }
        val result = json.decodeFromString<MediariumSearchCoverage>(
            """{"eligibleCount":7,"returnedCount":5,"omittedCount":2,"truncated":true,"searchCompleteness":"unknown","sourceCounts":{"Fixture A":5,"Fixture B":2},"returnedSourceCounts":{"Fixture A":5},"extra":true}""",
        )
        assertTrue(result.countsConsistent())
        assertEquals(listOf("Получено записей: 5", "Не показано из-за лимита: 2", "Полнота поисковой выдачи не подтверждена"), result.displayLines())
        val full = result.copy(eligibleCount = 5, omittedCount = 0, truncated = false, sourceCounts = mapOf("Fixture A" to 5))
        assertTrue(full.countsConsistent())
        assertEquals(listOf("Получено записей: 5", "Полнота поисковой выдачи не подтверждена"), full.displayLines())
    }

    @Test
    fun searchCoverageNeverTreatsMissingEmptyOrContradictoryCountsAsVerifiedAbsence() {
        val json = Json { ignoreUnknownKeys = true }
        val empty = json.decodeFromString<MediariumSearchCoverage>(
            """{"returnedCount":0,"eligibleCount":0,"omittedCount":0,"truncated":false,"searchCompleteness":"unknown","sourceCounts":{},"returnedSourceCounts":{}}""",
        )
        assertTrue(empty.countsConsistent())
        assertEquals(listOf("В полученной выдаче записей нет", "Полнота поисковой выдачи не подтверждена"), empty.displayLines())
        val legacy = json.decodeFromString<MediariumSearchCoverage>("{}")
        assertNull(legacy.returnedCount)
        assertEquals("Количество полученных записей неизвестно", legacy.displayLines().first())
        for (invalid in listOf(
            empty.copy(returnedCount = -1),
            empty.copy(eligibleCount = 1),
            empty.copy(truncated = true),
            empty.copy(returnedSourceCounts = mapOf("Fixture A" to 1)),
            empty.copy(eligibleCount = Int.MAX_VALUE, returnedCount = Int.MAX_VALUE, omittedCount = 1, truncated = true, sourceCounts = null, returnedSourceCounts = null),
        )) {
            assertFalse(invalid.countsConsistent())
            assertEquals("Не удалось подтвердить количество результатов", invalid.displayLines().first())
        }
        assertEquals("Полнота поисковой выдачи не подтверждена", empty.copy(searchCompleteness = "future-unknown-status").displayLines().last())
    }

    @Test
    fun preservesBasePathAndEncodesQueryWithoutExposingKey() {
        val api = MediariumApi("http://localhost:8264/media/", "sample-key")
        val request = api.request("home-media", "availability", query = "Ёлки & Co")
        assertEquals("/media/api/home-media/availability", request.url.encodedPath)
        assertEquals("Ёлки & Co", request.url.queryParameter("q"))
        assertEquals("sample-key", request.header("X-Api-Key"))
        assertFalse(request.url.toString().contains("sample-key"))
        assertNull(api.request("version", authenticated = false).header("X-Api-Key"))
        assertEquals("/api/auth/me", MediariumApi("http://localhost:8264", "key").request("auth", "me").url.encodedPath)
    }

    @Test
    fun automaticCatalogUsesCurrentSessionOnlyAtConfiguredHomeOrigin() {
        val token = "synthetic-session-only"
        val api = MediariumApi.fromHomeMediaSession("http://10.4.222.127:8096", token)!!
        val req = api.request("auth", "me")
        assertEquals("10.4.222.127", req.url.host)
        assertEquals(8266, req.url.port)
        assertEquals("Bearer $token", req.header("Authorization"))
        assertNull(req.header("X-Api-Key"))
        assertFalse(req.url.toString().contains(token))
        assertEquals("Bearer $token", api.request("version", authenticated = false).header("Authorization"))
        val poster = api.posterRequest("https://image.tmdb.org/t/p/w500/example.jpg")!!
        assertEquals("10.4.222.127", poster.url.host)
        assertEquals("Bearer $token", poster.header("Authorization"))
        for (invalid in listOf(
            "https://10.4.222.127:8096",
            "http://10.4.222.127:8097",
            "http://10.4.222.127:8096/other",
            "http://10.4.222.127:8096/?x=1",
            "http://example.invalid:8096",
            "http://10.4.222.127:8096@example.invalid/",
        )) assertNull(MediariumApi.fromHomeMediaSession(invalid, token))
        assertNull(MediariumApi.fromHomeMediaSession("http://10.4.222.127:8096", ""))
        try {
            MediariumApi("http://example.invalid", token, useJellyfinSession = true)
            fail("Unexpected session destination accepted")
        } catch (_: IllegalArgumentException) {
            // rejected before network access
        }
    }

    @Test
    fun switchingProfilesDoesNotReusePreviousSession() {
        val one = MediariumApi.fromHomeMediaSession("http://10.4.222.127:8096", "synthetic-session-one")!!
        val two = MediariumApi.fromHomeMediaSession("http://10.4.222.127:8096", "synthetic-session-two")!!
        assertEquals("Bearer synthetic-session-one", one.request("queue").header("Authorization"))
        assertEquals("Bearer synthetic-session-two", two.request("queue").header("Authorization"))
    }

    @Test
    fun premiereDateDistinguishesFutureTodayPastAndUnknown() {
        val today = java.time.LocalDate.of(2026, 12, 9)
        val movie = MediariumTitle("movie", 42, "Test", releaseDate = "2026-12-18")
        assertTrue(movie.isUpcomingMovie(today))
        assertEquals("18.12.2026", movie.premiereLabel())
        assertFalse(movie.copy(releaseDate = "2026-12-09").isUpcomingMovie(today))
        assertFalse(movie.copy(releaseDate = "2026-12-08").isUpcomingMovie(today))
        for (date in listOf(null, "", "2026", "2026-02-30", "invalid")) {
            assertFalse(movie.copy(releaseDate = date).isUpcomingMovie(today))
            assertNull(movie.copy(releaseDate = date).premiereLabel())
        }
        assertFalse(movie.copy(kind = "tv").isUpcomingMovie(today))
        assertFalse(movie.copy(status = "downloaded").isUpcomingMovie(today))
        assertEquals(movie.releaseDate, movie.copy(releaseDate = null).withPreviousArtwork(movie).releaseDate)
    }

    @Test
    fun premiereLookupUsesTypedReadOnlyEndpointAndPreventsEarlyRegistration() = runTest {
        val calls = mutableListOf<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            calls.add(req.method + " " + req.url.encodedPath)
            assertEquals("GET", req.method)
            assertEquals("/api/tmdb/movies/42", req.url.encodedPath)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"tmdbId":42,"releaseDate":"2099-12-18","releaseStatus":"In Production"}""".toResponseBody()).build()
        }.build()
        val api = MediariumApi("http://localhost:8264", "test", transport)
        val future = api.moviePremiere(MediariumTitle("movie", 42, "Test", year = 2099))
        assertTrue(future.isUpcomingMovie())
        assertEquals("18.12.2099", future.premiereLabel())
        for (operation in listOf<suspend () -> Any>({ api.addTitle(future) }, { api.prepareTitle(future) })) {
            try {
                operation()
                fail("Future movie should not be registered")
            } catch (_: IllegalArgumentException) {
                // Refused before network access.
            }
        }
        assertEquals(listOf("GET /api/tmdb/movies/42"), calls)
        val show = MediariumTitle("tv", 42, "Show")
        assertEquals(show, api.moviePremiere(show))
        assertEquals(1, calls.size)
    }

    @Test
    fun parsesNativeReadEndpoints() = runTest {
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/api/version" -> """{"version":"4.1.4"}"""
                "/api/auth/me" -> """{"id":2,"username":"family","role":"member","extra":true}"""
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
            assertFalse(payload.getValue("searchNow").jsonPrimitive.boolean)
            assertFalse(payload.getValue("monitored").jsonPrimitive.boolean)
            assertEquals("none", payload.getValue("monitor").jsonPrimitive.content)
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
    fun manualSearchDoesNotGrabAndOnlyExplicitChoiceSendsNativeReference() = runTest {
        val refA = "rel_" + "a".repeat(32)
        val refB = "rel_" + "b".repeat(32)
        val seen = mutableListOf<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            seen += req.method + " " + req.url.encodedPath
            val response = when (req.url.encodedPath) {
                "/api/series/7/search" -> {
                    assertEquals("GET", req.method)
                    assertEquals("1", req.url.queryParameter("detail"))
                    assertEquals("Different title", req.url.queryParameter("q"))
                    assertEquals("2", req.url.queryParameter("season"))
                    assertEquals("3", req.url.queryParameter("episode"))
                    """{"results":[{"title":"Test A","protocol":"torrent","downloadUrl":"$refA","seeders":30,"sizeBytes":1000},{"title":"Test B","protocol":"torrent","downloadUrl":"$refB","seeders":2,"sizeBytes":2000,"best":true},{"title":"Unknown","protocol":"torrent","downloadUrl":"https://example.invalid/file"}],"sources":1,"ignored":2,"ignoredSamples":["Other title"],"searched":[{"name":"Test tracker","status":"empty","count":0,"queries":[{"query":"Different title","count":2}]}]}"""
                }
                "/api/series/7/grab" -> {
                    assertEquals("POST", req.method)
                    val buffer = Buffer()
                    req.body!!.writeTo(buffer)
                    val payload = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
                    assertEquals(refA, payload.getValue("downloadUrl").jsonPrimitive.content)
                    assertEquals("Test A", payload.getValue("releaseTitle").jsonPrimitive.content)
                    assertEquals(2, payload.getValue("season").jsonPrimitive.int)
                    assertEquals(3, payload.getValue("episode").jsonPrimitive.int)
                    assertNull(payload["replace"])
                    """{"queueId":9}"""
                }
                else -> error("Unexpected native path")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(if (req.method == "POST") 202 else 200).message("OK")
                .body(response.toResponseBody()).build()
        }.build()
        val api = MediariumApi("http://localhost:18265", "member-key", transport)
        val search = api.releases("tv", 7, 2, 3, query = "Different title")
        val releases = search.results
        assertEquals(1, search.sources)
        assertEquals(2, search.ignored)
        assertEquals("Other title", search.ignoredSamples.single())
        assertEquals(2, search.searched.single().queries.single().count)
        assertEquals(listOf("Test B", "Test A"), releases.map { it.title })
        assertEquals(listOf("GET /api/series/7/search"), seen)
        assertEquals(9L, api.grab("tv", 7, releases.last(), 2, 3).queueId)
        assertEquals(2, seen.size)
        try {
            api.grab("movie", 7, MediariumRelease("Bad", "http://example.invalid/", "torrent"))
            fail("Arbitrary download URL accepted")
        } catch (_: IllegalArgumentException) {
            assertEquals(2, seen.size)
        }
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
    fun parsesLiveReleaseSearchWhenOptionalDiagnosticsAreNull() = runTest {
        val reference = "rel_" + "a".repeat(32)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/api/movies/42/search", request.url.encodedPath)
            assertEquals("1", request.url.queryParameter("detail"))
            val body = """
                {
                  "results": [{
                    "title": "Из Парижа с любовью / From Paris with Love (2009) [1080p] BDRip",
                    "downloadUrl": "$reference",
                    "protocol": "torrent",
                    "indexerName": "NoNaMe Club",
                    "sizeBytes": 17078980803,
                    "seeders": 6,
                    "peers": 8
                  }],
                  "sources": 3,
                  "ignored": null,
                  "ignoredSamples": [],
                  "searched": [{
                    "name": "NoNaMe Club",
                    "status": "empty",
                    "count": 0,
                    "reason": null,
                    "queries": [{
                      "query": "From Paris with Love",
                      "count": 14,
                      "failed": null
                    }]
                  }]
                }
            """.trimIndent()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()

        val result = MediariumApi("http://localhost:18265", "member-key", transport)
            .releases("movie", 42)

        assertEquals(3, result.sources)
        assertNull(result.ignored)
        assertEquals(1, result.results.size)
        assertEquals(reference, result.results.single().downloadUrl)
        assertEquals(17078980803L, result.results.single().sizeBytes)
        assertEquals(6, result.results.single().seeders)
        assertNull(result.searched.single().queries.single().failed)
    }

    @Test
    fun artworkNeverSendsKeyToExternalHost() {
        val api = MediariumApi("http://localhost:18265", "member-key")
        val req = api.posterRequest("https://image.tmdb.org/t/p/w500/gf6DpDaOB8B84wYNIFlwCVALhKx.jpg")!!
        assertEquals("localhost", req.url.host)
        assertEquals(18265, req.url.port)
        assertEquals("/api/img/tmdb/w342/gf6DpDaOB8B84wYNIFlwCVALhKx.jpg", req.url.encodedPath)
        assertEquals("member-key", req.header("X-Api-Key"))
        assertNull(req.header("X-Emby-Token"))
        for (invalid in listOf(
            "https://example.org/t/p/w500/test.jpg",
            "http://image.tmdb.org/t/p/w500/test.jpg",
            "https://image.tmdb.org.evil.invalid/t/p/w500/test.jpg",
            "https://image.tmdb.org/t/p/w500/test.jpg?redirect=1",
            "https://image.tmdb.org/t/p/w500/test%2Ffile.jpg",
        )) assertNull(api.posterRequest(invalid))
    }

    @Test
    fun retriesReadAndCombinesNativeLibraryAndQueueByTypedLibraryId() = runTest {
        var moviesCalls = 0
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            assertEquals("close", request.header("Connection"))
            assertNull(request.header("X-Emby-Token"))
            val body = when (request.url.encodedPath) {
                "/api/movies" -> {
                    moviesCalls++
                    if (moviesCalls == 1) throw java.io.IOException("unexpected end of stream")
                    """[{"id":7,"tmdbId":42,"title":"Test","status":"missing","posterUrl":"https://image.tmdb.org/t/p/w500/test.jpg"}]"""
                }
                "/api/series" -> """[{"id":7,"tmdbId":43,"title":"Show","episodeCount":10,"downloadedCount":3}]"""
                "/api/queue" -> """[{"id":1,"movieId":7,"title":"Test","status":"downloading","progressPct":42.5,"seeds":2,"peers":5,"protocol":"torrent"}]"""
                else -> error("Unexpected native path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val rows = MediariumApi("http://localhost:18265", "test", transport).library()
        val movie = rows.single { it.kind == "movie" }
        val show = rows.single { it.kind == "tv" }
        assertEquals("downloading", movie.status)
        assertEquals(42, movie.asTitle().displayPercent)
        assertEquals("Сиды: 2 · Пиры: 5", movie.asTitle().swarmLabel())
        assertNull(movie.asTitle().downloadReason)
        assertNotNull(movie.posterUrl)
        assertEquals("partial", show.status)
        assertNull(show.progressPct)
        assertEquals(2, moviesCalls)
    }

    @Test
    fun unavailableQueueDoesNotEraseLibraryOrInventProgress() = runTest {
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val code = if (path == "/api/queue") 503 else 200
            val body = when (path) {
                "/api/movies" -> """[{"id":7,"tmdbId":42,"title":"Test","status":"missing"}]"""
                "/api/series" -> """[{"id":7,"tmdbId":43,"title":"Show","episodeCount":3,"downloadedCount":3}]"""
                "/api/queue" -> "{}"
                else -> error("Unexpected native path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Response").body(body.toResponseBody()).build()
        }.build()
        val rows = MediariumApi("http://localhost:18265", "test", transport).library()
        assertEquals("missing", rows.single { it.kind == "movie" }.status)
        assertEquals("downloaded", rows.single { it.kind == "tv" }.status)
        assertTrue(rows.all { it.progressPct == null })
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
    fun downloadDiagnosisUsesLiveCountersAndNeverDisplaysRawErrors() {
        val zero = MediariumQueueItem(1, "Fixture", "downloading", progressPct = 0.0, peers = 0, seeds = 0)
        assertEquals("Нет подключённых пиров", zero.diagnosticReason())
        assertEquals("Пиры подключены, данных пока нет", zero.copy(peers = 1).diagnosticReason())
        assertEquals("Данных пока нет, причина неизвестна", zero.copy(peers = null).diagnosticReason())
        assertEquals("Нет подключённых пиров", zero.copy(progressPct = 42.0).diagnosticReason())
        assertNull(zero.copy(progressPct = 42.0, peers = 1).diagnosticReason())
        assertEquals("Данные долго не поступают", zero.copy(status = "failed", error = "no data for 1 hour; https://example.invalid/secret").diagnosticReason())
        assertEquals("Причина ошибки не уточнена", zero.copy(status = "failed", error = "https://example.invalid/secret").diagnosticReason())
        assertEquals("Место в очереди: 2", zero.copy(status = "queued", queuePosition = 2).diagnosticReason())
        val title = MediariumLibraryItem(1, "movie", 42, "Fixture", "downloading", seeds = 0, peers = 0).asTitle()
        assertEquals("Сиды: 0 · Пиры: 0", title.swarmLabel())
        assertEquals("Сиды: — · Пиры: 0", title.copy(seeds = null).swarmLabel())
        assertNull(title.copy(seeds = null, peers = null).swarmLabel())
    }

    @Test
    fun doesNotInventProgress() {
        for (value in listOf(null, -1.0, 101.0, Double.NaN)) {
            assertNull(MediariumQueueItem(1, "Test", "queued", progressPct = value).displayPercent)
        }
        assertEquals(99, MediariumQueueItem(1, "Test", "downloading", progressPct = 99.9).displayPercent)
    }
    @Test
    fun sparseActivityRefreshKeepsMatchingPosterWithoutChangingProgress() {
        val known = MediariumTitle("movie", 42, "Test", year = 2020, posterUrl = "https://image.tmdb.org/t/p/w500/example.jpg")
        val fresh = MediariumTitle("movie", 42, "Test", inLibrary = true, status = "downloading", progressPct = 33.0)
        val merged = fresh.withPreviousArtwork(known)
        assertEquals("https://image.tmdb.org/t/p/w342/example.jpg", merged.posterUrl)
        assertEquals(33, merged.displayPercent)
        assertEquals("downloading", merged.status)
        assertNull(fresh.withPreviousArtwork(known.copy(kind = "tv")).posterUrl)
        assertNull(fresh.withPreviousArtwork(known.copy(tmdbId = 43)).posterUrl)
    }

    @Test
    fun posterFallbackUsesTypedLocalMetadataAndImageEndpoints() = runTest {
        val calls = mutableListOf<String>()
        var imageCalls = 0
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals("10.4.222.127", req.url.host)
            assertEquals("Bearer synthetic-session", req.header("Authorization"))
            assertEquals("GET", req.method)
            calls.add(req.url.encodedPath)
            val image = req.url.encodedPath.startsWith("/api/img/")
            if (image && ++imageCalls == 1) {
                return@addInterceptor Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(503).message("Temporary failure").body("{}".toResponseBody()).build()
            }
            val body = when (req.url.encodedPath) {
                "/api/tmdb/movies/42" -> """{"poster_path":"/example.jpg"}"""
                "/api/img/tmdb/w342/example.jpg" -> "synthetic image"
                else -> error("Unexpected native path")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody((if (image) "image/jpeg" else "application/json").toMediaType())).build()
        }.build()
        val api = MediariumApi("http://10.4.222.127:8266/", "synthetic-session", transport, useJellyfinSession = true)
        assertNotNull(api.posterForTitle(MediariumTitle("movie", 42, "Test")))
        assertEquals(listOf("/api/tmdb/movies/42", "/api/img/tmdb/w342/example.jpg", "/api/img/tmdb/w342/example.jpg"), calls)
        calls.clear()
        assertNotNull(api.posterForTitle(MediariumTitle("movie", 42, "Test", posterUrl = "/example.jpg")))
        assertEquals(listOf("/api/img/tmdb/w342/example.jpg"), calls)
        for (invalid in listOf("//example.com/example.jpg", "/../example.jpg", "https://example.com/example.jpg", "https://image.tmdb.org/t/p/w500/example.jpg?x=1"))
            assertNull(api.posterRequest(invalid))
    }

}
