package com.github.damontecres.wholphin.api.homemedia

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Core catalogue transport. The origin is provided by trusted deployment
 * configuration, never by discovery or a search result. HTTP is permitted only
 * for the published home LAN endpoint of the existing Jellyfin profile.
 */
class HomeMediaApi private constructor(
    origin: String,
    private val sessionToken: String,
    allowHomeLan: Boolean,
) {
    constructor(origin: String, sessionToken: String) : this(origin, sessionToken, false)

    private val base = requireNotNull(origin.toHttpUrlOrNull()).also {
        require((it.isHttps || (allowHomeLan && it.toString() == HOME_MEDIA_LAN_CORE)) && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null && it.encodedPath == "/") {
            "Core requires a trusted deployment origin"
        }
    }

    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(110, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    init {
        require(sessionToken.isNotBlank() && sessionToken.length <= 4089 &&
            sessionToken.none { it.isWhitespace() || it == ',' || it.code !in 33..126 }) {
            "Invalid Jellyfin session"
        }
    }

    internal fun searchRequest(query: String, kind: String): Request {
        val normalized = query.trim()
        require(normalized.isNotEmpty() && normalized.toByteArray(Charsets.UTF_8).size <= 400)
        require(kind in setOf("all", "movie", "tv"))
        val url = base.newBuilder()
            .addPathSegments("api/home-media/catalogue/search")
            .build()
        return Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $sessionToken")
            .post(wireJson.encodeToString(CatalogueQuery(normalized, kind))
                .toRequestBody("application/json".toMediaType()))
            .build()
    }

    internal fun streamRequest(method: String, sessionId: String? = null, action: String? = null, body: RequestBody? = null): Request {
        require(sessionId == null || sessionId.matches(Regex("hs_[0-9a-f]{48}")))
        require(
            when {
                sessionId == null -> method == "POST" && action == null && body != null
                action == null -> method in setOf("GET", "DELETE") && body == null
                action == "file" -> method == "POST" && body != null
                action == "heartbeat" -> method == "POST" && body != null
                action == "progress" -> (method == "GET" && body == null) || (method == "PUT" && body != null)
                else -> false
            },
        )
        val url = base.newBuilder().addPathSegments("api/home-media/streams").apply {
            sessionId?.let { addPathSegment(it) }
            action?.let { addPathSegment(it) }
        }.build()
        return Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $sessionToken")
            .method(method, body)
            .build()
    }

    internal fun openRequest(releaseRef: String): Request {
        require(releaseRef.matches(Regex("hm_[0-9a-f]{48}")))
        return streamRequest("POST", body = jsonBody(OpenStream(releaseRef)))
    }

    internal fun selectRequest(sessionId: String, fileId: Int): Request {
        require(fileId > 0)
        return streamRequest("POST", sessionId, "file", jsonBody(SelectFile(fileId)))
    }

    suspend fun openStream(releaseRef: String): CoreSession =
        execute(openRequest(releaseRef), 201) { wireJson.decodeFromString<CoreSession>(it) }

    private fun catalogueRequest(path: String) = Request.Builder()
        .url(base.newBuilder().addPathSegments("api/home-media/$path").build())
        .header("Accept", "application/json")
        .header("Authorization", "Bearer $sessionToken")

    suspend fun recent(): List<RecentVideo> =
        execute(catalogueRequest("history").get().build(), 200) {
            wireJson.decodeFromString<List<RecentVideo>>(it)
        }

    suspend fun resumeStream(key: String): CoreSession {
        require(key.matches(Regex("[0-9a-f]{64}")))
        return execute(streamRequest("POST", body = jsonBody(ResumeRequest(key))), 201) {
            wireJson.decodeFromString<CoreSession>(it)
        }
    }

    private val posters by lazy { android.util.LruCache<String, android.graphics.Bitmap>(32) }
    private val posterLocks = List(4) { kotlinx.coroutines.sync.Mutex() }

    suspend fun poster(id: CoreIdentity): android.graphics.Bitmap? {
        if (id.tmdbId <= 0 || id.kind !in setOf("movie", "tv")) return null
        return loadPoster("${id.kind}/${id.tmdbId}", PosterRequest(id.kind, id.tmdbId))
    }

    suspend fun historyPoster(record: RecentVideo): android.graphics.Bitmap? {
        record.catalogue?.takeIf { it.tmdbId > 0 }?.let { return poster(it) }
        if (!record.key.matches(Regex("[0-9a-f]{64}"))) return null
        return loadPoster(record.key, PosterRequest("", 0, record.key))
    }

    private suspend fun loadPoster(key: String, payload: PosterRequest): android.graphics.Bitmap? {
        val gate = posterLocks[key.hashCode() and 3]
        gate.lock()
        try {
            posters.get(key)?.let { return it }
            val request = catalogueRequest("catalogue/poster")
                .post(jsonBody(payload)).build()
            return execute(request, 200) { raw ->
                val data = android.util.Base64.decode(wireJson.decodeFromString<PosterResponse>(raw).image, 0)
                require(data.size <= 262144)
                val opt = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, opt)
                require(opt.outWidth in 1..240 && opt.outHeight in 1..480)
                android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size)?.also { posters.put(key, it) }
            }
        } finally {
            gate.unlock()
        }
    }

    suspend fun streamState(sessionId: String): CoreStreamState =
        execute(streamRequest("GET", sessionId), 200) { wireJson.decodeFromString<CoreStreamState>(it) }

    suspend fun selectFile(sessionId: String, fileId: Int) =
        execute(selectRequest(sessionId, fileId), 204) { Unit }

    suspend fun heartbeat(sessionId: String) =
        execute(streamRequest("POST", sessionId, "heartbeat", ByteArray(0).toRequestBody(null)), 204) { Unit }

    suspend fun closeStream(sessionId: String) =
        execute(streamRequest("DELETE", sessionId), 204) { Unit }

    suspend fun progress(sessionId: String): CoreProgress =
        execute(streamRequest("GET", sessionId, "progress"), 200) { wireJson.decodeFromString<CoreProgress>(it) }

    internal fun progressRequest(
        sessionId: String,
        fileId: Int,
        positionMs: Long,
        durationMs: Long,
        completed: Boolean,
        revision: ULong,
    ): Request {
        require(fileId > 0 && durationMs in 1..604800000L && positionMs in 0..durationMs)
        return streamRequest(
            "PUT", sessionId, "progress",
            jsonBody(CoreProgressUpdate(fileId, positionMs, durationMs, completed, revision)),
        )
    }

    // A conflict or uncertain write must be surfaced, not retried with a
    // newly fetched revision that could overwrite another player's progress.
    suspend fun saveProgress(
        sessionId: String,
        fileId: Int,
        positionMs: Long,
        durationMs: Long,
        completed: Boolean,
        revision: ULong,
    ): CoreProgress = execute(
        progressRequest(sessionId, fileId, positionMs, durationMs, completed, revision), 200,
    ) { wireJson.decodeFromString<CoreProgress>(it) }

    /** The caller must release the player in the playback block's finally. */
    suspend fun <T> duringPlayback(sessionId: String, playback: suspend () -> T): T {
        require(sessionId.matches(Regex("hs_[0-9a-f]{48}")))
        return runCorePlayback(
            heartbeat = { heartbeat(sessionId) },
            close = { closeStream(sessionId) },
            playback = playback,
        )
    }

    internal fun localRelay(sessionId: String): LocalVideoRelay {
        val upstream = client.newBuilder().callTimeout(0, TimeUnit.SECONDS).build()
        return LocalVideoRelay { method, range ->
            val request = Request.Builder().url(mediaUrl(sessionId)).method(method, null)
            if (range != null) request.header("Range", range)
            upstream.newCall(authorizeMediaRequest(sessionId, request.build()))
        }
    }

    internal fun mediaUrl(sessionId: String): HttpUrl {
        require(sessionId.matches(Regex("hs_[0-9a-f]{48}")))
        return base.newBuilder()
            .addPathSegments("api/home-media/streams")
            .addPathSegment(sessionId)
            .addPathSegment("media")
            .build()
    }

    // Only the exact session media endpoint may receive the credential.
    // Keep Range and other Media3 transport headers intact.
    internal fun authorizeMediaRequest(sessionId: String, request: Request): Request {
        if (request.url != mediaUrl(sessionId) ||
            request.method !in setOf("GET", "HEAD") || request.body != null
        ) {
            throw IOException("Unexpected Core media request")
        }
        return request.newBuilder()
            .removeHeader("Cookie")
            .removeHeader("Proxy-Authorization")
            .header("Authorization", "Bearer $sessionToken")
            .header("Accept-Encoding", "identity")
            .build()
    }

    /**
     * Create only after selectFile succeeds. The MediaItem contains no
     * credential; a dedicated HTTP client supplies it for every range read.
     * Control requests retain their finite deadline, but a long movie must
     * not be cut off by a total HTTP call timeout.
     */
    @UnstableApi
    fun mediaSource(sessionId: String): ProgressiveMediaSource {
        val url = mediaUrl(sessionId)
        val mediaClient = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(110, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(authorizeMediaRequest(sessionId, chain.request()))
            }
            .build()
        return ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(mediaClient))
            .createMediaSource(MediaItem.fromUri(url.toString()))
    }

    private inline fun <reified T> jsonBody(value: T): RequestBody =
        wireJson.encodeToString(value).toRequestBody("application/json".toMediaType())

    /**
     * No automatic retries for POST. A cancelled TV search cancels its HTTP
     * call so the server can release the per-user search admission slot.
     */
    suspend fun search(query: String, kind: String = "all"): CoreCatalogue =
        execute(searchRequest(query, kind), 200, ::decodeCatalogue)

    private suspend fun <T> execute(request: Request, expectedStatus: Int, decode: (String) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(IOException("Core transport failed")))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.code != expectedStatus) throw HomeMediaHttpException(it.code)
                            if (expectedStatus == 204) return@use decode("")
                            val body = it.body ?: throw IOException("Empty Core response")
                            if (body.contentLength() > MAX_RESPONSE_BYTES) {
                                throw IOException("Core response too large")
                            }
                            val buffer = Buffer()
                            val source = body.source()
                            while (true) {
                                val count = source.read(buffer, minOf(8192L, MAX_RESPONSE_BYTES + 1 - buffer.size))
                                if (count == -1L) break
                                if (buffer.size > MAX_RESPONSE_BYTES) {
                                    throw IOException("Core response too large")
                                }
                            }
                            decode(buffer.readUtf8())
                        }
                    }
                    // Do not surface raw server bodies or transport exception messages.
                    continuation.resumeWith(result.fold(
                        onSuccess = { Result.success(it) },
                        onFailure = {
                            Result.failure(if (it is HomeMediaHttpException) it else IOException("Invalid Core response"))
                        },
                    ))
                }
            })
        }

    companion object {
        private const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

        private const val HOME_MEDIA_LAN_JELLYFIN = "http://10.4.222.127:8096/"
        private const val HOME_MEDIA_LAN_CORE = "http://10.4.222.127:8097/"

        /** Reuse the already saved Jellyfin session. Only the existing fixed home
         * profile permits local HTTP; other cleartext origins cannot receive a token.
         */
        fun fromJellyfinSession(serverUrl: String, session: String): HomeMediaApi? {
            val url = serverUrl.trim().toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null || url.encodedPath != "/") return null
            if (!Regex("[A-Za-z0-9._~-]{16,512}").matches(session)) return null
            return when {
                url.toString() == HOME_MEDIA_LAN_JELLYFIN -> HomeMediaApi(HOME_MEDIA_LAN_CORE, session, true)
                url.isHttps -> HomeMediaApi(url.toString(), session)
                else -> null
            }
        }

    }
}

class HomeMediaHttpException(val status: Int) : IOException("Core HTTP $status")

private val wireJson = Json { ignoreUnknownKeys = true }

internal fun decodeCatalogue(raw: String): CoreCatalogue = wireJson.decodeFromString<CoreCatalogue>(raw)

@Serializable
private data class CatalogueQuery(val query: String, val kind: String)

@Serializable
data class CoreCatalogue(
    val metadataStatus: String,
    val groups: List<CoreCatalogueGroup>,
    val unresolved: List<CoreUnresolved>,
    val sources: List<CoreSource>,
    val referenceTtlSeconds: Int,
)

@Serializable
data class CoreCatalogueGroup(val identity: CoreIdentity, val releases: List<CoreRelease>)

@Serializable
data class CoreIdentity(val kind: String, val tmdbId: Long, val title: String, val year: Int)

@Serializable
data class CoreRelease(
    val releaseRef: String,
    val sourceId: String,
    val sourceName: String,
    val title: String,
    val sizeBytes: Long,
    val seeders: Int?,
)

@Serializable
data class CoreUnresolved(val release: CoreRelease, val reason: String)

@Serializable
data class CoreSource(val sourceId: String, val status: String, val count: Int, val coverage: String)

@Serializable
private data class OpenStream(val releaseRef: String)

@Serializable
private data class SelectFile(val fileId: Int)

@Serializable
data class CoreSession(val id: String, val state: String, val readers: Int, val resumeFileId: Int? = null)

@Serializable
data class CorePlaybackFile(val id: Int, val name: String, val sizeBytes: Long)

@Serializable
data class CoreStreamState(
    val id: String,
    val state: String,
    val readers: Int,
    val activity: String,
    val deliveredBytes: ULong,
    val noDataSeconds: Long,
    val files: List<CorePlaybackFile>,
    val selectedFile: Int,
)

@Serializable
private data class CoreProgressUpdate(
    val fileId: Int,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val revision: ULong,
)

@Serializable
data class CoreProgress(
    val fileId: Int,
    val key: String,
    val fileName: String,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val revision: ULong,
    val updatedAt: String,
    val catalogue: CoreIdentity? = null,
)

@Serializable
private data class ResumeRequest(val historyKey: String)
@Serializable
private data class PosterRequest(val kind: String, val tmdbId: Long, val historyKey: String? = null)
@Serializable
private data class PosterResponse(val image: String)
@Serializable
data class RecentVideo(
    val key: String, val fileName: String, val positionMs: Long, val durationMs: Long,
    val completed: Boolean, val catalogue: CoreIdentity? = null,
)

internal fun latestVideos(records: List<RecentVideo>): List<RecentVideo> =
    records.distinctBy { it.catalogue?.let { id -> "${id.kind}/${id.tmdbId}" } ?: it.key }
        .filter { !it.completed && it.positionMs in 1 until it.durationMs }
