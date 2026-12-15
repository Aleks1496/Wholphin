package com.github.damontecres.wholphin.api.homemedia

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Independent Core catalogue transport. Not wired to the production UI.
 * The origin is provided by trusted deployment configuration, never a search
 * result or user-entered URL. Only a TLS reverse proxy may receive user tokens.
 */
class HomeMediaApi(
    origin: String,
    private val sessionToken: String,
) {
    private val base = requireNotNull(origin.toHttpUrlOrNull()).also {
        require(it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null && it.encodedPath == "/") {
            "Core requires a trusted HTTPS origin"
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

    /**
     * No automatic retries for POST. A cancelled TV search cancels its HTTP
     * call so the server can release the per-user search admission slot.
     */
    suspend fun search(query: String, kind: String = "all"): CoreCatalogue =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(searchRequest(query, kind))
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(IOException("Core search transport failed")))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.code != 200) throw HomeMediaHttpException(it.code)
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
                            decodeCatalogue(buffer.readUtf8())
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

    private companion object {
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024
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
