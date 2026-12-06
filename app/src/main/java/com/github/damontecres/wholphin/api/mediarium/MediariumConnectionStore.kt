package com.github.damontecres.wholphin.api.mediarium

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
internal data class MediariumConnection(val url: String, val apiKey: String) {
    override fun toString(): String = "MediariumConnection(credential configured)"
}

/** Stable, independent of display names and local database row reuse. */
internal fun mediariumProfileScope(serverId: UUID, userId: UUID): String =
    "$serverId-$userId"

/** The ciphertext is bound to the Jellyfin profile by authenticated additional data. */
internal object MediariumConnectionCipher {
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    fun encrypt(key: SecretKey, scope: String, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(scope.toByteArray(Charsets.UTF_8))
        check(cipher.iv.size == IV_BYTES)
        return byteArrayOf(1) + cipher.iv + cipher.doFinal(plain)
    }

    fun decrypt(key: SecretKey, scope: String, encrypted: ByteArray): ByteArray {
        require(encrypted.size >= 1 + IV_BYTES + TAG_BITS / 8 && encrypted[0] == 1.toByte())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, encrypted.copyOfRange(1, 1 + IV_BYTES)))
        cipher.updateAAD(scope.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(encrypted, 1 + IV_BYTES, encrypted.size - 1 - IV_BYTES)
    }
}

/** Per-profile encrypted local storage, excluded from Android auto-backup.
 * No Jellyfin or Mediarium credential is sent to any other service.
 */
internal class MediariumConnectionStore(
    context: Context,
    serverId: UUID,
    userId: UUID,
) {
    private val scope = mediariumProfileScope(serverId, userId)
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, "mediarium-$scope.bin"))
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun load(): MediariumConnection? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!file.baseFile.exists()) return@synchronized null
            val bytes = file.readFully()
            require(bytes.size <= 16_384)
            val plain = MediariumConnectionCipher.decrypt(secretKey(create = false), scope, bytes)
            try {
                json.decodeFromString<MediariumConnection>(plain.toString(Charsets.UTF_8))
            } finally {
                plain.fill(0)
            }
        }
    }

    suspend fun save(connection: MediariumConnection) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val plain = json.encodeToString(MediariumConnection.serializer(), connection).toByteArray(Charsets.UTF_8)
            val encrypted = try {
                MediariumConnectionCipher.encrypt(secretKey(create = true), scope, plain)
            } finally {
                plain.fill(0)
            }
            require(encrypted.size <= 16_384)
            val stream = file.startWrite()
            try {
                stream.write(encrypted)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(lock) { file.delete() }
    }

    private fun secretKey(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "Saved connection key is missing" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "home-media-mediarium-connection-v1"
        private val lock = Any()
    }
}
