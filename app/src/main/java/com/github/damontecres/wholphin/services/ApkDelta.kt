package com.github.damontecres.wholphin.services

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** HMDIFF01: big-endian target size, then literal (0) or old-file copy (1) records. */
internal object ApkDelta {
    const val MAX_APK_BYTES = 512L * 1024 * 1024
    private val magic = "HMDIFF01".toByteArray(Charsets.US_ASCII)

    fun sha256(file: File, checkCancelled: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun apply(
        old: File,
        patch: InputStream,
        target: File,
        expectedSize: Long,
        checkCancelled: () -> Unit = {},
    ) {
        require(expectedSize in 1..MAX_APK_BYTES)
        require(old.canonicalFile != target.canonicalFile)
        try {
            DataInputStream(patch.buffered()).use { input ->
                val header = ByteArray(magic.size)
                input.readFully(header)
                require(header.contentEquals(magic)) { "Invalid delta format" }
                require(input.readLong() == expectedSize) { "Invalid delta output size" }
                RandomAccessFile(old, "r").use { source ->
                    target.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var remaining = expectedSize
                        var records = 0
                        while (remaining > 0) {
                            checkCancelled()
                            require(++records <= 1_000_000) { "Too many delta records" }
                            val opcode = input.readUnsignedByte()
                            require(opcode == 0 || opcode == 1) { "Invalid delta opcode" }
                            val offset = if (opcode == 1) input.readLong() else 0L
                            val length = input.readInt().toLong()
                            require(length in 1..remaining) { "Invalid delta length" }
                            if (opcode == 1) {
                                require(offset >= 0 && length <= source.length() && offset <= source.length() - length)
                                source.seek(offset)
                            }
                            var pending = length
                            while (pending > 0) {
                                checkCancelled()
                                val count = minOf(pending, buffer.size.toLong()).toInt()
                                if (opcode == 1) source.readFully(buffer, 0, count)
                                else input.readFully(buffer, 0, count)
                                output.write(buffer, 0, count)
                                pending -= count
                            }
                            remaining -= length
                        }
                        require(input.read() == -1) { "Trailing delta data" }
                    }
                }
            }
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }
}
