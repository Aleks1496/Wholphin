package com.github.damontecres.wholphin.api.mediarium

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ConnectionPool
import okhttp3.Protocol
import java.net.Proxy
import timber.log.Timber
import com.github.damontecres.wholphin.util.HomeMediaDiagnostics
import com.github.damontecres.wholphin.util.HomeMediaDiagnosticJournal.Event
import com.github.damontecres.wholphin.util.HomeMediaDiagnosticJournal.Outcome
import com.github.damontecres.wholphin.util.HomeMediaDiagnosticJournal.Method
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Native Mediarium v4 API. Independent of Seerr and its generated models.
 * Read endpoints and explicitly confirmed title requests.
 * The caller owns the credential; do not log it or put it in a URL.
 */
class MediariumApi(
    serverUrl: String,
    private val apiKey: String,
    httpClient: OkHttpClient = OkHttpClient(),
    private val useJellyfinSession: Boolean = false,
) {
    private val base = requireNotNull(serverUrl.trim().toHttpUrlOrNull()) {
        "Enter an HTTP or HTTPS server URL"
    }.also {
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null) {
            "Server URL must not contain credentials, query or fragment"
        }
        require(!useJellyfinSession || it.toString() == HOME_MEDIA_ADAPTER) {
            "Jellyfin sessions may only be used with the configured Home-media adapter"
        }
    }

    private val client = httpClient.newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.pathSegments.dropWhile { it != "api" }.drop(1)
            val event = when {
                path.firstOrNull() == "auth" -> Event.AUTH
                path.take(2) == listOf("home-media", "availability") -> Event.GROUPED_SEARCH
                path.lastOrNull() == "search" -> Event.RELEASES
                path.firstOrNull() == "img" -> Event.ARTWORK
                path.firstOrNull() == "tmdb" -> Event.METADATA
                path.firstOrNull() == "queue" -> Event.QUEUE
                path.firstOrNull() == "requests" -> Event.REQUEST
                path.firstOrNull() in setOf("movies", "series") -> Event.LIBRARY
                else -> Event.OTHER
            }
            val method = Method.entries.firstOrNull { it.name == request.method } ?: Method.OTHER
            val started = System.nanoTime()
            try {
                chain.proceed(request).also {
                    HomeMediaDiagnostics.record(event, Outcome.HTTP, (System.nanoTime() - started) / 1_000_000, it.code, method = method, bytes = it.body?.contentLength() ?: -1)
                }
            } catch (e: IOException) {
                HomeMediaDiagnostics.record(event, Outcome.TRANSPORT, (System.nanoTime() - started) / 1_000_000, method = method, error = e)
                throw e
            }
        }
        .retryOnConnectionFailure(false)
        .proxy(Proxy.NO_PROXY)
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    internal fun request(vararg segments: String, query: String? = null, authenticated: Boolean = true): Request {
        val url = base.newBuilder().apply {
            if (base.encodedPath.endsWith("/")) removePathSegment(base.pathSize - 1)
            addPathSegment("api")
            segments.forEach { addPathSegment(it) }
            if (query != null) addQueryParameter("q", query)
        }.build()
        return Request.Builder().url(url).header("Accept", "application/json").header("Connection", "close").apply {
            if (authenticated || useJellyfinSession) {
                require(apiKey.isNotBlank()) { "Sign-in required" }
                if (useJellyfinSession) header("Authorization", "Bearer $apiKey")
                else header("X-Api-Key", apiKey)
            }
        }.build()
    }

    private suspend inline fun <reified T> execute(request: Request): T =
        withContext(Dispatchers.IO) {
            val endpoint = request.url.encodedPath.substringAfterLast('/')
            val attempts = if (request.method == "GET") 3 else 1
            var last: IOException? = null
            repeat(attempts) { attempt ->
                try {
                    return@withContext client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw MediariumHttpException(response.code)
                        val body = response.body ?: throw IOException("Empty Mediarium response")
                        json.decodeFromString<T>(body.string())
                    }
                } catch (e: MediariumHttpException) {
                    throw e
                } catch (e: IOException) {
                    last = e
                    // Fixed endpoint and exception classification only; no tokens or URLs.
                    val reason = when {
                        e.message?.contains("unexpected end of stream", true) == true -> "unexpected_end_of_stream"
                        e.message?.contains("exhausted", true) == true -> "exhausted_routes"
                        e.message?.contains("canceled", true) == true -> "canceled"
                        e.message?.contains("closed", true) == true -> "closed"
                        e.message?.contains("timeout", true) == true -> "timeout"
                        else -> e.javaClass.simpleName
                    }
                    Timber.w("Home catalog transport %s attempt=%d reason=%s", endpoint, attempt + 1, reason)
                    if (attempt + 1 < attempts) kotlinx.coroutines.delay(200L * (attempt + 1))
                }
            }
            throw last ?: IOException("Catalog transport failed")
        }

    // Accept only a TMDB image filename or a canonical TMDB image URL.
    // Always reconstruct the authenticated request on the configured local adapter.
    internal fun posterRequest(posterUrl: String?): Request? {
        val filename = tmdbPosterFilename(posterUrl) ?: return null
        return request("img", "tmdb", "w342", filename).newBuilder()
            .header("Accept", "image/jpeg,image/png,image/webp").build()
    }

    suspend fun poster(posterUrl: String?): ByteArray? = withContext(Dispatchers.IO) {
        val req = posterRequest(posterUrl) ?: return@withContext null
        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body ?: return@use null
            if (body.contentLength() > 2 * 1024 * 1024) return@use null
            val type = body.contentType()?.toString()?.substringBefore(';')
            if (type !in setOf("image/jpeg", "image/png", "image/webp")) return@use null
            val source = body.source()
            val buffer = okio.Buffer()
            while (true) {
                val count = source.read(buffer, 8192)
                if (count < 0) break
                if (buffer.size > 2 * 1024 * 1024) return@use null
            }
            buffer.readByteArray()
        }
    }

    /** Fallback for tracked titles whose library row omits artwork.
     * Resolve by typed TMDB ID, not by an ambiguous title or external URL.
     * The caller runs this only when the poster card is composed, not on every queue poll.
     */
    suspend fun posterForTitle(title: MediariumTitle): ByteArray? {
        suspend fun fetch(url: String?): ByteArray? {
            if (tmdbPosterFilename(url) == null) return null
            repeat(2) { attempt ->
                try {
                    poster(url)?.let { return it }
                } catch (e: IOException) {
                    Timber.w("Home catalog artwork transport %s", e.javaClass.simpleName)
                }
                if (attempt == 0) kotlinx.coroutines.delay(750L)
            }
            return null
        }
        val original = tmdbPosterFilename(title.posterUrl)
        if (original != null) {
            fetch(title.posterUrl)?.let { return it }
        }
        if (title.tmdbId <= 0 || title.kind !in setOf("movie", "tv")) return null
        val metadata = execute<NativePosterMetadata>(
            request("tmdb", if (title.kind == "movie") "movies" else "tv", title.tmdbId.toString()),
        )
        val fallback = metadata.poster()
        if (fallback == null || tmdbPosterFilename(fallback) == original) return null
        return fetch(fallback)
    }

    suspend fun version(): MediariumVersion = execute(request("version", authenticated = false))
    suspend fun me(): MediariumUser = execute(request("auth", "me"))
    /** Read-only catalogue metadata. Use a single bounded request, without
     * retrying a long-running search or retaining file references. */
    internal suspend fun groupedCatalog(query: String): MediariumGroupedCatalog {
        val normalized = query.trim()
        require(normalized.length in 1..200 && normalized.none { it.code < 32 })
        val req = request("home-media", "availability", query = normalized)
        val url = req.url.newBuilder().addQueryParameter("grouped", "1").build()
        val searchClient = client.newBuilder()
            .readTimeout(75, TimeUnit.SECONDS)
            .callTimeout(85, TimeUnit.SECONDS)
            .build()
        val call = searchClient.newCall(req.newBuilder().url(url).build())
        val started = System.nanoTime()
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw MediariumHttpException(it.code)
                            val body = it.body ?: throw IOException("Empty catalogue response")
                            val limit = 4L * 1024 * 1024
                            if (body.contentLength() > limit) throw IOException("Catalogue response too large")
                            val source = body.source()
                            val buffer = okio.Buffer()
                            while (true) {
                                val count = source.read(buffer, 8192)
                                if (count < 0) break
                                if (buffer.size > limit) throw IOException("Catalogue response too large")
                            }
                            MediariumGroupedCatalog.decode(buffer.readUtf8(), normalized).also { snapshot ->
                                HomeMediaDiagnostics.record(
                                    Event.GROUPED_RESULT, Outcome.COMPLETE,
                                    (System.nanoTime() - started) / 1_000_000,
                                    count = snapshot.titles.size, unresolved = snapshot.unresolvedCount,
                                )
                            }
                        }
                    }
                    if (result.isFailure && result.exceptionOrNull() !is MediariumHttpException) {
                        HomeMediaDiagnostics.record(Event.GROUPED_RESULT, Outcome.DECODE_ERROR, (System.nanoTime() - started) / 1_000_000, error = result.exceptionOrNull())
                    }
                    continuation.resumeWith(result)
                }
            })
        }
    }

    /** Discover search returns a year only on native v4.1.4. Fetch the exact
     * movie date by typed ID before offering release selection. No writes. */
    suspend fun moviePremiere(title: MediariumTitle): MediariumTitle {
        if (title.kind != "movie" || title.tmdbId <= 0) return title
        val detail = execute<NativePremiereMetadata>(request("tmdb", "movies", title.tmdbId.toString()))
        check(detail.tmdbId == title.tmdbId) { "Unexpected movie metadata" }
        return title.copy(releaseDate = detail.releaseDate?.takeIf { it.isNotBlank() } ?: title.releaseDate)
    }

    /** The server enforces account permissions and handles duplicate titles.
     * Do not automatically replay a write whose result is unknown.
     */
    suspend fun addTitle(title: MediariumTitle): MediariumAddResult {
        require(title.tmdbId > 0 && !title.inLibrary)
        require(!title.isUpcomingMovie()) { "Movie has not premiered" }
        val endpoint = when (title.kind) {
            "movie" -> "movies"
            "tv" -> "series"
            else -> throw IllegalArgumentException("Unsupported media kind")
        }
        val payload = MediariumAddPayload(title.tmdbId, searchNow = false, monitored = false, monitor = "none", noUpgrade = true)
        val req = request(endpoint).newBuilder()
            .post(json.encodeToString(payload).toRequestBody("application/json".toMediaType()))
            .build()
        return execute<MediariumAddResult>(req).also {
            check(it.requested || (it.id ?: 0) > 0) { "Unrecognized add response" }
        }
    }

    /** Register only a title, never start a download. Resolve a duplicate by typed TMDB ID. */
    suspend fun prepareTitle(title: MediariumTitle): MediariumAddResult {
        require(title.tmdbId > 0 && title.kind in setOf("movie", "tv"))
        require(!title.isUpcomingMovie()) { "Movie has not premiered" }
        if (!title.inLibrary) {
            try { return addTitle(title) }
            catch (e: MediariumHttpException) { if (e.status != 409) throw e }
        }
        val row = library().singleOrNull { it.kind == title.kind && it.tmdbId == title.tmdbId }
            ?: throw IOException("Title not found in library")
        return MediariumAddResult(id = row.id, status = row.status)
    }

    suspend fun seasons(libraryId: Long): List<MediariumEpisodeChoice> {
        require(libraryId > 0)
        return execute<MediariumSeriesDetail>(request("series", libraryId.toString())).episodes
            .filter { it.season > 0 && it.episode > 0 }.distinctBy { it.season to it.episode }
            .sortedWith(compareBy({ it.season }, { it.episode }))
    }

    suspend fun releases(
        kind: String,
        libraryId: Long,
        season: Int? = null,
        episode: Int? = null,
        query: String? = null,
    ): MediariumReleaseSearch {
        require(libraryId > 0 && kind in setOf("movie", "tv"))
        require(kind != "tv" || (season != null && season > 0))
        require(episode == null || (kind == "tv" && episode > 0))
        require(query == null || query.isNotBlank())
        val req = request(if (kind == "movie") "movies" else "series", libraryId.toString(), "search", query = query)
        val url = req.url.newBuilder().apply {
            addQueryParameter("detail", "1")
            if (kind == "tv") {
                addQueryParameter("season", season.toString())
                episode?.let { addQueryParameter("episode", it.toString()) }
            }
        }.build()
        val answer = execute<MediariumReleaseSearch>(req.newBuilder().url(url).build())
        val releases = answer.results
            .filter { it.protocol == "torrent" && it.validReference && it.title.isNotBlank() }
            .distinctBy { it.downloadUrl }
            .sortedWith(compareByDescending<MediariumRelease> { it.best }.thenByDescending { it.seeders ?: -1 }.thenBy { it.sizeBytes ?: Long.MAX_VALUE })
        return answer.copy(results = releases)
    }

    /** Only a native server-issued release reference, never a user-entered URL.
     * Do not enable replacement of existing files or retry the POST automatically.
     */
    suspend fun grab(kind: String, libraryId: Long, release: MediariumRelease, season: Int? = null, episode: Int? = null): MediariumGrabResult {
        require(libraryId > 0 && kind in setOf("movie", "tv") && release.protocol == "torrent" && release.validReference)
        require(kind != "tv" || (season != null && season > 0))
        require(episode == null || (kind == "tv" && episode > 0))
        val payload = MediariumGrabPayload(release.title, release.downloadUrl, release.sizeBytes?.coerceAtLeast(0) ?: 0, "torrent", season, episode)
        val req = request(if (kind == "movie") "movies" else "series", libraryId.toString(), "grab").newBuilder()
            .post(json.encodeToString(payload).toRequestBody("application/json".toMediaType())).build()
        return execute<MediariumGrabResult>(req).also { check(it.queueId > 0) }
    }

    suspend fun library(): List<MediariumLibraryItem> {
        val movies = execute<List<NativeLibraryRow>?>(request("movies")).orEmpty()
        val shows = execute<List<NativeLibraryRow>?>(request("series")).orEmpty()
        // Queue is optional. Do not lose library metadata when the engine is unavailable.
        val jobs = try { queue() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: IOException) { emptyList() }
        return listOf("movie" to movies, "tv" to shows).flatMap { (kind, rows) ->
            rows.filter { it.id > 0 && it.tmdbId > 0 && (it.copyOf ?: 0L) == 0L }.map { row ->
                val job = jobs.firstOrNull {
                    (if (kind == "movie") it.movieId else it.seriesId) == row.id &&
                        it.status in setOf("queued", "downloading", "importing", "paused", "failed", "stopped", "conflict")
                }
                val status = when {
                    job != null -> job.status
                    kind == "tv" && (row.episodeCount ?: 0) > 0 && row.downloadedCount == row.episodeCount -> "downloaded"
                    kind == "tv" && (row.downloadedCount ?: 0) > 0 -> "partial"
                    else -> row.status ?: "missing"
                }
                MediariumLibraryItem(row.id, kind, row.tmdbId, row.title, status,
                    row.year, row.poster(), row.overview, job?.progressPct, row.episodeCount, row.downloadedCount, row.releaseDate,
                    seeds = job?.seeds?.takeIf { it >= 0 }, peers = job?.peers?.takeIf { it >= 0 },
                    downloadReason = job?.diagnosticReason())
            }
        }
    }
    suspend fun requests(): MediariumRequests = execute(request("requests"))
    suspend fun queue(): List<MediariumQueueItem> = execute<List<MediariumQueueItem>?>(request("queue")).orEmpty()

    companion object {
        // This deployment's private LAN origin only. Never infer a credential
        // destination from an arbitrary server, redirect or user-entered URL.
        private const val HOME_MEDIA_ADAPTER = "http://10.4.222.127:8266/"
        private const val HOME_MEDIA_JELLYFIN = "http://10.4.222.127:8096/"
        internal fun homeMediaEndpoint(serverUrl: String): String? =
            if (serverUrl.trim().toHttpUrlOrNull()?.toString() == HOME_MEDIA_JELLYFIN) HOME_MEDIA_ADAPTER else null

        fun fromHomeMediaSession(serverUrl: String, session: String): MediariumApi? {
            val endpoint = homeMediaEndpoint(serverUrl) ?: return null
            if (!Regex("[A-Za-z0-9._~-]{16,512}").matches(session)) return null
            return MediariumApi(endpoint, session, useJellyfinSession = true)
        }
    }
}

@Serializable
private data class MediariumAddPayload(
    val tmdbId: Int,
    val searchNow: Boolean,
    val monitored: Boolean,
    val monitor: String,
    val noUpgrade: Boolean,
)

@Serializable
private data class MediariumSeriesDetail(val episodes: List<MediariumEpisodeChoice> = emptyList())

@Serializable
data class MediariumEpisodeChoice(val season: Int, val episode: Int, val title: String = "", val status: String? = null)

@Serializable
data class MediariumRelease(
    val title: String,
    val downloadUrl: String,
    val protocol: String,
    val indexerName: String = "",
    val sizeBytes: Long? = null,
    val seeders: Int? = null,
    val peers: Int? = null,
    val resolution: String? = null,
    val source: String? = null,
    val codec: String? = null,
    val language: String? = null,
    val best: Boolean = false,
    val rejections: List<String>? = null,
    val blocklisted: Boolean = false,
    val belowMinSeeders: Boolean = false,
) {
    internal val validReference: Boolean get() = Regex("rel_[0-9a-f]{32}").matches(downloadUrl)
    override fun toString(): String = "MediariumRelease(title=$title, source=$indexerName)"
}

/** Read-only accounting for an observed search response. Missing fields are
 * unknown, not zero. Neither a full local response nor an empty one proves
 * that the upstream catalogue was searched exhaustively.
 */
@Serializable
data class MediariumSearchCoverage(
    val returnedCount: Int? = null,
    val eligibleCount: Int? = null,
    val omittedCount: Int? = null,
    val truncated: Boolean? = null,
    val searchCompleteness: String? = null,
    val sourceStatusAvailable: Boolean = false,
    val paginationAvailable: Boolean = false,
    val sourceCounts: Map<String, Int>? = null,
    val returnedSourceCounts: Map<String, Int>? = null,
) {
    internal fun countsConsistent(): Boolean {
        if (listOfNotNull(returnedCount, eligibleCount, omittedCount).any { it < 0 }) return false
        if (returnedCount != null && eligibleCount != null && returnedCount > eligibleCount) return false
        if (returnedCount != null && eligibleCount != null && omittedCount != null &&
            returnedCount.toLong() + omittedCount.toLong() != eligibleCount.toLong()) return false
        if (omittedCount != null && truncated != null && (omittedCount > 0) != truncated) return false
        fun validCounts(counts: Map<String, Int>?, total: Int?): Boolean =
            counts == null || (counts.values.all { it >= 0 } &&
                (total == null || counts.values.sumOf { it.toLong() } == total.toLong()))
        if (!validCounts(sourceCounts, eligibleCount) || !validCounts(returnedSourceCounts, returnedCount)) return false
        if (sourceCounts != null && returnedSourceCounts != null &&
            returnedSourceCounts.any { (name, count) -> count > (sourceCounts[name] ?: 0) }) return false
        return true
    }

    /** Only the currently supported contract is interpreted. A future status
     * value cannot accidentally turn into a claim of exhaustive coverage. */
    internal fun displayLines(): List<String> = buildList {
        if (!countsConsistent()) {
            add("Не удалось подтвердить количество результатов")
        } else {
            returnedCount?.let {
                add(if (it == 0) "В полученной выдаче записей нет" else "Получено записей: $it")
            } ?: add("Количество полученных записей неизвестно")
            if (truncated == true || (omittedCount ?: 0) > 0) {
                val omitted = omittedCount
                add(if (omitted != null && omitted > 0) "Не показано из-за лимита: $omitted" else "Достигнут лимит выдачи")
            }
        }
        add("Полнота поисковой выдачи не подтверждена")
    }
}

@Serializable
data class MediariumReleaseSearch(
    val results: List<MediariumRelease> = emptyList(),
    val sources: Int = 0,
    // The native API may explicitly return null for diagnostics on a manual query.
    // Nullable properties preserve the successful release response instead of
    // failing kotlinx.serialization while decoding optional diagnostic metadata.
    val ignored: Int? = 0,
    val ignoredSamples: List<String> = emptyList(),
    val searched: List<MediariumSearchedIndexer> = emptyList(),
)

@Serializable
data class MediariumSearchedIndexer(
    val name: String = "",
    val status: String = "",
    val count: Int = 0,
    val reason: String? = null,
    val queries: List<MediariumSearchedQuery> = emptyList(),
)

@Serializable
data class MediariumSearchedQuery(
    val query: String = "",
    val count: Int = 0,
    // The server emits failed=null for successful queries on some indexers.
    val failed: Boolean? = false,
)

@Serializable
private data class MediariumGrabPayload(
    val releaseTitle: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val protocol: String,
    val season: Int? = null,
    val episode: Int? = null,
)

@Serializable
data class MediariumGrabResult(val queueId: Long)

@Serializable
data class MediariumAddResult(
    val requested: Boolean = false,
    val id: Long? = null,
    val status: String? = null,
)

class MediariumHttpException(val status: Int) : IOException("Mediarium HTTP $status")

@Serializable
data class MediariumVersion(val version: String)

@Serializable
data class MediariumUser(val id: Long, val username: String, val role: String? = null)

@Serializable
data class MediariumTitle(
    val kind: String,
    val tmdbId: Int,
    val title: String,
    val year: Int = 0,
    val inLibrary: Boolean = false,
    val status: String? = null,
    val posterUrl: String? = null,
    val overview: String? = null,
    val releaseDate: String? = null,
    val progressPct: Double? = null,
    val episodeCount: Int? = null,
    val downloadedCount: Int? = null,
    val seeds: Int? = null,
    val peers: Int? = null,
    val downloadReason: String? = null,
) {
    val displayPercent: Int? get() = progressPct?.takeIf { it.isFinite() && it in 0.0..100.0 }?.toInt()
}

internal fun MediariumTitle.premiereDate(): LocalDate? {
    if (kind != "movie") return null
    val raw = releaseDate?.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) } ?: return null
    return try { LocalDate.parse(raw) } catch (_: DateTimeParseException) { null }
}

internal fun MediariumTitle.isUpcomingMovie(today: LocalDate = LocalDate.now()): Boolean =
    kind == "movie" && status !in setOf("downloaded", "available", "completed") &&
        premiereDate()?.isAfter(today) == true

internal fun MediariumTitle.premiereLabel(): String? =
    premiereDate()?.format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT))

@Serializable
private data class NativePremiereMetadata(val tmdbId: Int, val releaseDate: String? = null)

@Serializable
data class MediariumRequests(val requests: List<MediariumRequest>? = null, val pending: Int = 0)

@Serializable
data class MediariumRequest(val id: Long, val kind: String, val title: String, val status: String)

@Serializable
data class MediariumQueueItem(
    val id: Long,
    val title: String,
    val status: String,
    val tmdbId: Int? = null,
    val progressPct: Double? = null,
    val movieId: Long? = null,
    val seriesId: Long? = null,
    val protocol: String? = null,
    val seeds: Int? = null,
    val peers: Int? = null,
    val note: String? = null,
    val error: String? = null,
    val queuePosition: Int? = null,
) {
    val displayPercent: Int?
        get() = progressPct?.takeIf { it.isFinite() && it in 0.0..100.0 }?.toInt()
}

/** Only fixed, localized descriptions are shown. Never expose a raw tracker
 * URL, passkey, file path or other server-supplied diagnostic text.
 * A zero peer count is an observation, not proof that a release is dead.
 */
internal fun MediariumQueueItem.diagnosticReason(): String? {
    val diagnostic = listOfNotNull(note, error).joinToString(" ").lowercase()
    val known = when {
        "no space" in diagnostic || "disk" in diagnostic && "full" in diagnostic ||
            "free space" in diagnostic || "not enough room" in diagnostic -> "Недостаточно места на диске"
        "permission denied" in diagnostic || "read-only file system" in diagnostic -> "Нет доступа к файлам"
        "no metadata" in diagnostic -> "Не получены сведения о раздаче"
        "no data" in diagnostic || "no progress" in diagnostic || "stall" in diagnostic ||
            "no one seems to be sharing" in diagnostic -> "Данные долго не поступают"
        "no peer" in diagnostic || "no seed" in diagnostic -> "Нет доступных подключений"
        "timeout" in diagnostic || "timed out" in diagnostic -> "Истекло время ожидания"
        "connection refused" in diagnostic || "unreachable" in diagnostic -> "Ошибка сетевого соединения"
        "tracker" in diagnostic && ("failed" in diagnostic || "error" in diagnostic) -> "Ошибка обращения к трекеру"
        else -> null
    }
    return when (status) {
        "queued" -> known ?: queuePosition?.takeIf { it > 0 }?.let { "Место в очереди: $it" } ?: "Ожидает свободного места в очереди"
        "paused" -> "Загрузка приостановлена"
        "stopped" -> "Загрузка остановлена"
        "failed" -> known ?: "Причина ошибки не уточнена"
        "conflict" -> "Требуется обработка конфликта файлов"
        "downloading" -> known ?: when {
            peers == 0 -> "Нет подключённых пиров"
            progressPct == 0.0 && peers != null && peers > 0 -> "Пиры подключены, данных пока нет"
            progressPct == 0.0 -> "Данных пока нет, причина неизвестна"
            !note.isNullOrBlank() -> "Сервер сообщает о задержке"
            else -> null
        }
        else -> null
    }
}

internal fun MediariumTitle.swarmLabel(): String? {
    if (seeds == null && peers == null) return null
    return "Сиды: ${seeds?.takeIf { it >= 0 } ?: "—"} · Пиры: ${peers?.takeIf { it >= 0 } ?: "—"}"
}

@Serializable
private data class NativeLibraryRow(
    val id: Long,
    val tmdbId: Int,
    val title: String,
    val status: String? = null,
    val year: Int = 0,
    val posterUrl: String? = null,
    val overview: String? = null,
    val episodeCount: Int? = null,
    val downloadedCount: Int? = null,
    val copyOf: Long? = null,
    val releaseDate: String? = null,
    val posterPath: String? = null,
    @kotlinx.serialization.SerialName("poster_path") val rawPosterPath: String? = null,
) {
    fun poster() = firstValidTmdbPoster(posterUrl, posterPath, rawPosterPath)
}

@Serializable
private data class NativePosterMetadata(
    val posterUrl: String? = null,
    val posterPath: String? = null,
    @kotlinx.serialization.SerialName("poster_path") val rawPosterPath: String? = null,
) {
    fun poster() = firstValidTmdbPoster(posterUrl, posterPath, rawPosterPath)
}

private val TMDB_POSTER_FILE = Regex("[A-Za-z0-9_-]{4,64}[.](jpg|jpeg|png|webp)")

internal fun tmdbPosterFilename(value: String?): String? {
    val raw = value?.trim() ?: return null
    if (raw.startsWith("/") && TMDB_POSTER_FILE.matches(raw.substring(1))) return raw.substring(1)
    val url = raw.toHttpUrlOrNull() ?: return null
    if (url.scheme != "https" || url.host != "image.tmdb.org" || url.port != 443 ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null
    ) return null
    val parts = url.pathSegments
    return parts.getOrNull(3)?.takeIf {
        parts.size == 4 && parts[0] == "t" && parts[1] == "p" && TMDB_POSTER_FILE.matches(it)
    }
}

private fun firstValidTmdbPoster(vararg candidates: String?): String? =
    candidates.firstNotNullOfOrNull { tmdbPosterFilename(it)?.let { name -> "https://image.tmdb.org/t/p/w342/$name" } }

internal fun MediariumTitle.withPreviousArtwork(previous: MediariumTitle?): MediariumTitle {
    if (previous == null || kind != previous.kind || tmdbId != previous.tmdbId) return this
    return copy(
        posterUrl = firstValidTmdbPoster(posterUrl, previous.posterUrl),
        overview = overview?.takeIf { it.isNotBlank() } ?: previous.overview,
        year = year.takeIf { it > 0 } ?: previous.year,
        releaseDate = releaseDate?.takeIf { it.isNotBlank() } ?: previous.releaseDate,
    )
}

@Serializable
data class MediariumLibraryItem(
    val id: Long, val kind: String, val tmdbId: Int, val title: String, val status: String,
    val year: Int = 0, val posterUrl: String? = null, val overview: String? = null,
    val progressPct: Double? = null, val episodeCount: Int? = null, val downloadedCount: Int? = null,
    val releaseDate: String? = null,
    val seeds: Int? = null,
    val peers: Int? = null,
    val downloadReason: String? = null,
) {
    fun asTitle() = MediariumTitle(kind, tmdbId, title, year, true, status, posterUrl, overview,
        releaseDate = releaseDate, progressPct = progressPct, episodeCount = episodeCount, downloadedCount = downloadedCount,
        seeds = seeds, peers = peers, downloadReason = downloadReason)
}
