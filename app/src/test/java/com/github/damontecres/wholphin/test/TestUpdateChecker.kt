package com.github.damontecres.wholphin.test

import com.github.damontecres.wholphin.services.HomeMediaUpdater
import com.github.damontecres.wholphin.services.getDownloadUrl
import com.github.damontecres.wholphin.util.Version
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import java.nio.file.Paths
import kotlin.io.path.readText

class TestUpdateChecker {
    lateinit var releaseJson: JsonObject
    val assetsJson: JsonArray by lazy { releaseJson["assets"]!!.jsonArray }

    lateinit var releaseV108Json: JsonObject
    val assetsV108Json: JsonArray by lazy { releaseV108Json["assets"]!!.jsonArray }

    private fun read(filename: String): JsonObject {
        val resource = javaClass.classLoader?.getResource(filename)
        Assert.assertNotNull(resource)
        val fileContents = Paths.get(resource!!.toURI()).readText()
        return Json.parseToJsonElement(fileContents).jsonObject
    }

    @Before
    fun setup() {
        releaseJson = read("release_develop.json")
    }

    @Test
    fun `Home-media LAN mirror maps only canonical release assets`() {
        val base = HomeMediaUpdater.BASE + "v0.1.62/"
        val lan = HomeMediaUpdater.LAN_BASE + "download/v0.1.62/"
        Assert.assertEquals(HomeMediaUpdater.LAN_BASE + "latest/update-manifest.json", HomeMediaUpdater.localUrl(HomeMediaUpdater.LATEST_MANIFEST_URL))
        for (name in listOf("Wholphin-debug.apk", "update-manifest.json", "Wholphin-from-60-to-62.hmdiff")) {
            Assert.assertEquals(lan + name, HomeMediaUpdater.localUrl(base + name))
        }
        for (url in listOf(base + "../secret", base + "Wholphin-debug.apk?x=1", "https://example.org/Wholphin-debug.apk", base + "other.apk")) {
            Assert.assertNull(HomeMediaUpdater.localUrl(url))
        }
    }

    @Test
    fun `Home-media release selects canonical asset even in release mode`() {
        val assets = Json.parseToJsonElement("""[{"name":"Wholphin-debug.apk","browser_download_url":"https://github.com/Aleks1496/Wholphin/releases/download/v0.1.31/Wholphin-debug.apk"},{"name":"Wholphin-release.apk","browser_download_url":"https://github.com/Aleks1496/Wholphin/releases/download/v0.1.31/Wholphin-release.apk"}]""").jsonArray
        Assert.assertEquals("https://github.com/Aleks1496/Wholphin/releases/download/v0.1.31/Wholphin-debug.apk", getDownloadUrl(assets, false, listOf("arm64-v8a"), homeMedia = true))
        Assert.assertEquals("https://github.com/Aleks1496/Wholphin/releases/download/v0.1.31/Wholphin-release.apk", getDownloadUrl(assets, false, listOf("arm64-v8a")))
    }

    @Test
    fun `Home-media latest manifest resolves a canonical release without API metadata`() {
        val manifest = HomeMediaUpdater.Manifest(
            format = "HMDIFF01",
            application_id = HomeMediaUpdater.PACKAGE,
            target_version_code = 43,
            target_sha256 = "a".repeat(64),
            target_bytes = 126_000_000,
            patches = emptyList(),
        )

        val release = HomeMediaUpdater.releaseFromManifest(manifest)

        Assert.assertEquals(Version(0, 1, 43), release.version)
        Assert.assertEquals(
            "https://github.com/Aleks1496/Wholphin/releases/download/v0.1.43/Wholphin-debug.apk",
            release.downloadUrl,
        )
        Assert.assertNull(release.publishedAt)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `Home-media latest manifest rejects a different application id`() {
        HomeMediaUpdater.releaseFromManifest(
            HomeMediaUpdater.Manifest(
                format = "HMDIFF01",
                application_id = "com.example.other",
                target_version_code = 43,
                target_sha256 = "a".repeat(64),
                target_bytes = 126_000_000,
                patches = emptyList(),
            ),
        )
    }

    @Test
    fun `Release chooses release`() {
        val url = getDownloadUrl(assetsJson, false, listOf())
        Assert.assertEquals("https://github.com/damontecres/Wholphin/releases/download/develop/Wholphin-release.apk", url)
    }

    @Test
    fun `Choose abi`() {
        val url = getDownloadUrl(assetsJson, false, listOf("arm64-v8a"))
        Assert.assertEquals("https://github.com/damontecres/Wholphin/releases/download/develop/Wholphin-release-arm64-v8a.apk", url)
    }

    @Test
    fun `Choose unknown abi`() {
        val url = getDownloadUrl(assetsJson, false, listOf("unknown"))
        Assert.assertEquals("https://github.com/damontecres/Wholphin/releases/download/develop/Wholphin-release.apk", url)
    }

    @Test
    fun `Debug chooses debug`() {
        val url = getDownloadUrl(assetsJson, true, listOf())
        Assert.assertEquals("https://github.com/damontecres/Wholphin/releases/download/develop/Wholphin-debug.apk", url)
    }

    @Test
    fun `Choose debug abi`() {
        val url = getDownloadUrl(assetsJson, true, listOf("arm64-v8a"))
        Assert.assertEquals("https://github.com/damontecres/Wholphin/releases/download/develop/Wholphin-debug-arm64-v8a.apk", url)
    }

    @Test
    fun `Test regular release`() {
        releaseV108Json = read("release_v108.json")
        getDownloadUrl(assetsV108Json, false, listOf("arm64-v8a")).let { url ->
            Assert.assertEquals(
                "https://github.com/damontecres/Wholphin/releases/download/v1.0.8/Wholphin-arm64-v8a.apk",
                url,
            )
        }
        getDownloadUrl(assetsV108Json, false, listOf("armeabi-v7a")).let { url ->
            Assert.assertEquals(
                "https://github.com/damontecres/Wholphin/releases/download/v1.0.8/Wholphin-armeabi-v7a.apk",
                url,
            )
        }
        getDownloadUrl(assetsV108Json, false, emptyList()).let { url ->
            Assert.assertEquals(
                "https://github.com/damontecres/Wholphin/releases/download/v1.0.8/Wholphin.apk",
                url,
            )
        }
        getDownloadUrl(assetsV108Json, true, listOf("arm64-v8a")).let { url ->
            Assert.assertNull(url)
        }
    }
}
