package com.github.damontecres.wholphin.api.mediarium

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Native Mediarium v4 API. Independent of Seerr and its generated models.
 * Read endpoints and explicitly confirmed title requests.
 * The caller owns the credential; do not log it or put it in a URL.
 */
class MediariumApi(
    serverUrl: String,
    private val apiKey: String,
    httpClient: OkHttpClient = OkHttpClient(),
    private val jellyfinSession: Boolean = false,
) {
    private val base = requireNotNull(serverUrl.trim().toHttpUrlOrNull()) {
        "Enter an HTTP or HTTPS server URL"
    }.also {
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null) {
            "Server URL must not contain credentials, query or fragment"
        }
    }

    private val client = httpClient.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    internal fun request(vararg segments: String, query: String? = null, authenticated: Boolean = true): Request {
        val url = base.newBuilder().apply {
            if (base.encodedPath.endsWith("/")) removePathSegment(base.pathSize - 1)
            addPathSegment("api")
            segments.forEach { addPathSegment(it) }
            if (query != null) addQueryParameter("q", query)
        }.build()
        return Request.Builder().url(url).header("Accept", "application/json").apply {
            if (authenticated) {
                require(apiKey.isNotBlank()) { "API key is required" }
                header(if (jellyfinSession) "X-Emby-Token" else "X-Api-Key", apiKey)
            }
        }.build()
    }

    private suspend inline fun <reified T> execute(request: Request): T =
        withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw MediariumHttpException(response.code)
                val body = response.body ?: throw IOException("Empty Mediarium response")
                json.decodeFromString<T>(body.string())
            }
        }

    internal fun posterRequest(posterUrl: String?): Request? {
        val url = posterUrl?.toHttpUrlOrNull() ?: return null
        if (url.scheme != "https" || url.host != "image.tmdb.org" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null
        ) return null
        val parts = url.pathSegments
        if (parts.size != 4 || parts[0] != "t" || parts[1] != "p" ||
            !Regex("[A-Za-z0-9_-]{4,64}\\.(jpg|jpeg|png)").matches(parts[3])
        ) return null
        return request("img", "tmdb", "w342", parts[3]).newBuilder()
            .header("Accept", "image/jpeg,image/png").build()
    }

    suspend fun poster(posterUrl: String?): ByteArray? = withContext(Dispatchers.IO) {
        val req = posterRequest(posterUrl) ?: return@withContext null
        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body ?: return@use null
            if (body.contentLength() > 2 * 1024 * 1024) return@use null
            val type = body.contentType()?.toString()?.substringBefore(';')
            if (type !in setOf("image/jpeg", "image/png")) return@use null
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

    suspend fun version(): MediariumVersion = execute(request("version", authenticated = jellyfinSession))
    suspend fun me(): MediariumUser = execute(request("auth", "me"))
    suspend fun search(query: String): List<MediariumTitle> {
        require(query.isNotBlank())
        return execute<List<MediariumTitle>?>(request("discover", "search", query = query.trim())).orEmpty()
    }

    /** The server enforces account permissions and handles duplicate titles.
     * Do not automatically replay a write whose result is unknown.
     */
    suspend fun addTitle(title: MediariumTitle): MediariumAddResult {
        require(title.tmdbId > 0 && !title.inLibrary)
        val endpoint = when (title.kind) {
            "movie" -> "movies"
            "tv" -> "series"
            else -> throw IllegalArgumentException("Unsupported media kind")
        }
        val payload = MediariumAddPayload(title.tmdbId, searchNow = true)
        val req = request(endpoint).newBuilder()
            .post(json.encodeToString(payload).toRequestBody("application/json".toMediaType()))
            .build()
        return execute<MediariumAddResult>(req).also {
            check(it.requested || (it.id ?: 0) > 0) { "Unrecognized add response" }
        }
    }

    suspend fun requests(): MediariumRequests = execute(request("requests"))
    suspend fun queue(): List<MediariumQueueItem> = execute<List<MediariumQueueItem>?>(request("queue")).orEmpty()

    companion object {
        /** This private Home-media build only forwards the existing Jellyfin
         * token to its explicitly configured companion on the same LAN host.
         * Do not infer a gateway from arbitrary remote servers.
         */
        fun gatewayUrl(serverUrl: String): String? {
            val server = serverUrl.trim().toHttpUrlOrNull() ?: return null
            if (server.scheme != "http" || server.host != "10.4.222.127" ||
                server.port != 8096 || server.encodedPath != "/" ||
                server.username.isNotEmpty() || server.password.isNotEmpty() ||
                server.query != null || server.fragment != null
            ) return null
            return server.newBuilder().port(8266).build().toString()
        }

        fun fromJellyfinSession(serverUrl: String, token: String, transport: OkHttpClient = OkHttpClient()): MediariumApi? =
            gatewayUrl(serverUrl)?.takeIf { token.isNotBlank() }?.let {
                MediariumApi(it, token, transport, jellyfinSession = true)
            }
    }
}

@Serializable
private data class MediariumAddPayload(
    val tmdbId: Int,
    val searchNow: Boolean,
)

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
)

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
) {
    val displayPercent: Int?
        get() = progressPct?.takeIf { it.isFinite() && it in 0.0..100.0 }?.toInt()
}
