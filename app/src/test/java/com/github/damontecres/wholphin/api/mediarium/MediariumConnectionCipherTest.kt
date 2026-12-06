package com.github.damontecres.wholphin.api.mediarium

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.AEADBadTagException

class MediariumConnectionCipherTest {
    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun roundTripWithFreshNonce() {
        val plain = """{"url":"http://localhost:8264","apiKey":"test-key"}""".toByteArray()
        val first = MediariumConnectionCipher.encrypt(secret, "profile-a", plain)
        val second = MediariumConnectionCipher.encrypt(secret, "profile-a", plain)
        assertFalse(first.contentEquals(second))
        assertArrayEquals(plain, MediariumConnectionCipher.decrypt(secret, "profile-a", first))
        assertFalse(first.toString(Charsets.UTF_8).contains("test-key"))
    }

    @Test
    fun cannotTransferCredentialToDifferentProfile() {
        val encrypted = MediariumConnectionCipher.encrypt(secret, "profile-a", "credential".toByteArray())
        try {
            MediariumConnectionCipher.decrypt(secret, "profile-b", encrypted)
            fail("Expected profile mismatch")
        } catch (_: AEADBadTagException) {
            // Profile is authenticated.
        }
    }

    @Test
    fun refusesTampering() {
        val encrypted = MediariumConnectionCipher.encrypt(secret, "profile-a", "credential".toByteArray())
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        try {
            MediariumConnectionCipher.decrypt(secret, "profile-a", encrypted)
            fail("Expected authentication failure")
        } catch (_: AEADBadTagException) {
            // Authenticated encryption detects modifications.
        }
    }

    @Test
    fun distinguishesServerAndUser() {
        val server = UUID.randomUUID()
        val user = UUID.randomUUID()
        val scope = mediariumProfileScope(server, user)
        assertEquals(scope, mediariumProfileScope(server, user))
        assertNotEquals(scope, mediariumProfileScope(server, UUID.randomUUID()))
        assertNotEquals(scope, mediariumProfileScope(UUID.randomUUID(), user))
    }
}
