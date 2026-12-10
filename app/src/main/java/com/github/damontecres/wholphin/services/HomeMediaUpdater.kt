package com.github.damontecres.wholphin.services

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import com.github.damontecres.wholphin.BuildConfig
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import androidx.core.content.FileProvider
import com.github.damontecres.wholphin.util.Version
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The system package installer remains responsible for APK signature enforcement. */
internal class HomeMediaUpdater(
    private val context: Context,
    private val client: OkHttpClient,
) {
    companion object {
        const val BASE = "https://github.com/Aleks1496/Wholphin/releases/download/"
        internal const val LAN_BASE = "https://10.4.222.127:8447/wholphin/"
        internal fun localUrl(url: String): String? = when {
            url == LATEST_MANIFEST_URL -> LAN_BASE + "latest/update-manifest.json"
            url.startsWith(BASE) && Regex("v0\\.1\\.[1-9][0-9]*/(update-manifest\\.json|Wholphin-debug\\.apk|Wholphin-from-[0-9]+-to-[0-9]+\\.hmdiff)").matches(url.removePrefix(BASE)) -> LAN_BASE + "download/" + url.removePrefix(BASE)
            else -> null
        }
        const val PACKAGE = "com.github.damontecres.wholphin.homemedia.debug"
        const val LATEST_RELEASE_INFO_URL = "https://github.com/Aleks1496/Wholphin/releases/latest/download/update-info.json"
        const val LATEST_MANIFEST_URL = "https://github.com/Aleks1496/Wholphin/releases/latest/download/update-manifest.json"
        const val LEGACY_API_UPDATE_URL = "https://api.github.com/repos/Aleks1496/Wholphin/releases/latest"
        private val hashPattern = Regex("[0-9a-f]{64}")
        private val tagPattern = Regex("v0\\.1\\.[0-9]+")
        private val assetPattern = Regex("Wholphin-from-[0-9]+-to-[0-9]+\\.hmdiff")

        fun supports(context: Context, release: Release): Boolean =
            context.packageName == PACKAGE &&
                tagPattern.matches(release.version.toString()) &&
                release.downloadUrl == BASE + release.version + "/Wholphin-debug.apk"

        /**
         * Convert the public latest-release manifest into the same Release model used by the UI.
         * Home-media versions use versionCode N == versionName 0.1.N.
         */
        internal fun releaseFromManifest(manifest: Manifest): Release {
            require(manifest.format == "HMDIFF01" && manifest.application_id == PACKAGE)
            require(manifest.target_version_code > 0)
            require(manifest.target_bytes in 1..ApkDelta.MAX_APK_BYTES)
            require(hashPattern.matches(manifest.target_sha256))
            val version = Version(0, 1, manifest.target_version_code)
            require(tagPattern.matches(version.toString()))
            return Release(
                version = version,
                downloadUrl = BASE + version + "/Wholphin-debug.apk",
                publishedAt = null,
                body = "Home-media preview update",
                notes = emptyList(),
            )
        }
    }

    @Serializable
    internal data class Manifest(
        val format: String,
        val application_id: String,
        val target_version_code: Int,
        val target_sha256: String,
        val target_bytes: Long,
        val patches: List<Patch>,
    )

    @Serializable
    internal data class Patch(
        val base_version_code: Int,
        val base_sha256: String,
        val asset: String,
        val sha256: String,
        val bytes: Long,
    )

    @Suppress("DEPRECATION")
    private fun installedCode(): Long {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else pkg.versionCode.toLong()
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(apk: File, targetCode: Int) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNATURES
        val current = pm.getPackageInfo(context.packageName, flags)
        val candidate = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IOException("Update is not a valid APK")
        val versionCode = if (Build.VERSION.SDK_INT >= 28) candidate.longVersionCode else candidate.versionCode.toLong()
        require(candidate.packageName == current.packageName && versionCode == targetCode.toLong() && versionCode > installedCode())
        val currentSigners = current.signatures?.toSet().orEmpty()
        val candidateSigners = candidate.signatures?.toSet().orEmpty()
        require(currentSigners.isNotEmpty() && currentSigners == candidateSigners) { "APK signing certificate mismatch" }
    }

    private val http = client.newBuilder().callTimeout(10, TimeUnit.MINUTES).readTimeout(45, TimeUnit.SECONDS).build()

    private val lanHttp: OkHttpClient? by lazy {
        runCatching {
            val bytes = Base64.decode(BuildConfig.HOME_MEDIA_SYSLOG_CA_DER, Base64.NO_WRAP)
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(bytes))
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("home-media-ca", cert) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            val manager = trust.trustManagers.single() as X509TrustManager
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
            OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, manager)
                .followRedirects(false).followSslRedirects(false).proxy(java.net.Proxy.NO_PROXY)
                .connectTimeout(3, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.MINUTES).build()
        }.getOrNull()
    }

    private fun loadManifest(url: String, target: Int? = null): Manifest? {
        val local = localUrl(url)
        if (local != null) {
            val transport = lanHttp?.newBuilder()?.callTimeout(5, TimeUnit.SECONDS)?.build()
            if (transport != null) readManifest(transport, local, target)?.let { return it }
        }
        return readManifest(http, url, target)
    }

    private fun readManifest(transport: OkHttpClient, url: String, target: Int?): Manifest? =
        try {
            transport.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    Timber.w("Update manifest request failed: HTTP ${response.code}")
                    null
                } else {
                    val source = response.body.source()
                    val buffer = okio.Buffer()
                    while (true) {
                        val count = source.read(buffer, 8192)
                        if (count < 0) break
                        require(buffer.size <= 256 * 1024) { "Update manifest too large" }
                    }
                    val result = Json { ignoreUnknownKeys = true }.decodeFromString<Manifest>(buffer.readUtf8())
                    require(result.format == "HMDIFF01" && result.application_id == PACKAGE)
                    require(result.target_version_code > 0 && (target == null || result.target_version_code == target))
                    require(result.target_bytes in 1..ApkDelta.MAX_APK_BYTES)
                    require(hashPattern.matches(result.target_sha256))
                    result
                }
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            Timber.w(ex, "Update manifest unavailable")
            null
        }

    /** Fetch the latest release without consuming GitHub's unauthenticated REST API quota. */
    fun latestRelease(): Release? =
        loadManifest(LATEST_MANIFEST_URL)?.let(::releaseFromManifest)

    /** Resolve a known Home-media release from its version-specific manifest. */
    fun release(version: Version): Release? {
        if (!tagPattern.matches(version.toString())) return null
        return loadManifest(BASE + version + "/update-manifest.json", version.patch)?.let(::releaseFromManifest)
    }

    private suspend fun download(
        url: String,
        target: File,
        expectedSize: Long?,
        expectedHash: String?,
        callback: DownloadCallback,
    ) {
        // Only try local assets with a verified manifest hash; same checks apply to fallback.
        val local = localUrl(url)
        val transport = lanHttp
        if (local != null && transport != null && expectedHash != null && expectedSize != null) {
            try {
                downloadFrom(transport, local, target, expectedSize, expectedHash, callback)
                Timber.i("Home-media update downloaded from LAN mirror")
                return
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                target.delete()
                Timber.w(ex, "LAN update unavailable; trying GitHub")
            }
        }
        downloadFrom(http, url, target, expectedSize, expectedHash, callback)
    }

    private suspend fun downloadFrom(
        transport: OkHttpClient,
        url: String,
        target: File,
        expectedSize: Long?,
        expectedHash: String?,
        callback: DownloadCallback,
    ) {
        val coroutine = currentCoroutineContext()
        transport.newCall(Request.Builder().url(url).build()).execute().use { response ->
            check(response.isSuccessful) { "Update download failed: HTTP ${response.code}" }
            val declared = response.body.contentLength()
            val limit = expectedSize ?: ApkDelta.MAX_APK_BYTES
            require(limit in 1..ApkDelta.MAX_APK_BYTES)
            require(declared < 0 || declared in 1..limit)
            callback.bytesDownloaded(0)
            callback.contentLength(expectedSize ?: declared)
            response.body.byteStream().use { input ->
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        coroutine.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= limit) { "Update exceeds expected size" }
                        output.write(buffer, 0, count)
                        callback.bytesDownloaded(total)
                    }
                    require(total > 0 && (expectedSize == null || total == expectedSize))
                }
            }
        }
        if (expectedHash != null) require(ApkDelta.sha256(target) { coroutine.ensureActive() } == expectedHash)
    }

    @SuppressLint("RequestInstallPackagesPolicy")
    suspend fun install(release: Release, callback: DownloadCallback) {
        require(supports(context, release))
        val coroutine = currentCoroutineContext()
        val targetCode = release.version.patch
        require(targetCode.toLong() > installedCode()) { "Update must be newer than installed version" }
        val urlPrefix = BASE + release.version + "/"
        val dir = File(context.cacheDir, "home-media-update").apply { mkdirs() }
        val output = File(dir, "Wholphin-debug.apk")
        val patchFile = File(dir, "update.hmdiff")
        output.delete()
        patchFile.delete()
        var installerOpened = false
        try {
            val manifest = loadManifest(urlPrefix + "update-manifest.json", targetCode)
            coroutine.ensureActive()
            var restored = false
            if (manifest != null && context.applicationInfo.splitSourceDirs.isNullOrEmpty()) {
                try {
                    val old = File(context.applicationInfo.sourceDir)
                    val candidates = manifest.patches.filter {
                        it.base_version_code.toLong() == installedCode() &&
                            it.bytes in 1 until manifest.target_bytes &&
                            assetPattern.matches(it.asset) &&
                            it.asset == "Wholphin-from-${it.base_version_code}-to-$targetCode.hmdiff" &&
                            hashPattern.matches(it.base_sha256) && hashPattern.matches(it.sha256)
                    }
                    if (candidates.isNotEmpty()) {
                        val oldHash = ApkDelta.sha256(old) { coroutine.ensureActive() }
                        val patch = candidates.firstOrNull { it.base_sha256 == oldHash }
                        if (patch != null) {
                            download(urlPrefix + patch.asset, patchFile, patch.bytes, patch.sha256, callback)
                            callback.contentLength(-1)
                            ApkDelta.apply(old, patchFile.inputStream(), output, manifest.target_bytes) { coroutine.ensureActive() }
                            require(ApkDelta.sha256(output) { coroutine.ensureActive() } == manifest.target_sha256)
                            verifyPackage(output, targetCode)
                            restored = true
                            Timber.i("Delta update reconstructed and verified")
                        }
                    }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Timber.w(ex, "Delta failed; falling back to full APK")
                    output.delete()
                } finally {
                    patchFile.delete()
                }
            }
            if (!restored) {
                download(release.downloadUrl!!, output, manifest?.target_bytes, manifest?.target_sha256, callback)
                verifyPackage(output, targetCode)
            }
            coroutine.ensureActive()
            val uri = FileProvider.getUriForFile(context, context.packageName + ".provider", output)
            val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            installerOpened = true
        } finally {
            patchFile.delete()
            if (!installerOpened) output.delete()
        }
    }
}
