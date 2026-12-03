package com.github.damontecres.wholphin.services

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class ApkDeltaTest {
    @get:Rule val folder = TemporaryFolder()

    private fun patch(size: Long, records: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().let { bytes ->
            DataOutputStream(bytes).use {
                it.writeBytes("HMDIFF01")
                it.writeLong(size)
                it.records()
            }
            bytes.toByteArray()
        }

    @Test fun reconstructsCopyAndLiteral() {
        val old = folder.newFile().apply { writeText("abcdefgh") }
        val output = folder.newFile()
        val diff = patch(7) {
            writeByte(1); writeLong(2); writeInt(4)
            writeByte(0); writeInt(3); writeBytes("XYZ")
        }
        ApkDelta.apply(old, diff.inputStream(), output, 7)
        assertEquals("cdefXYZ", output.readText())
        assertEquals("abcdefgh", old.readText())
    }

    @Test fun rejectsOutOfBoundsCopy() {
        val old = folder.newFile().apply { writeText("abc") }
        val output = folder.newFile()
        val diff = patch(2) { writeByte(1); writeLong(2); writeInt(2) }
        assertThrows(IllegalArgumentException::class.java) { ApkDelta.apply(old, diff.inputStream(), output, 2) }
        assertFalse(output.exists())
    }

    @Test fun rejectsTruncatedLiteral() {
        val old = folder.newFile()
        val output = folder.newFile()
        val diff = patch(3) { writeByte(0); writeInt(3); writeByte(1) }
        assertThrows(java.io.EOFException::class.java) { ApkDelta.apply(old, diff.inputStream(), output, 3) }
        assertFalse(output.exists())
    }

    @Test fun rejectsTrailingBytes() {
        val old = folder.newFile()
        val output = folder.newFile()
        val diff = patch(1) { writeByte(0); writeInt(1); writeByte(1); writeByte(2) }
        assertThrows(IllegalArgumentException::class.java) { ApkDelta.apply(old, diff.inputStream(), output, 1) }
        assertFalse(output.exists())
    }

    @Test fun validatesOutputSize() {
        val old = folder.newFile()
        val output = folder.newFile()
        val diff = patch(3) {}
        assertThrows(IllegalArgumentException::class.java) { ApkDelta.apply(old, diff.inputStream(), output, 2) }
        assertFalse(output.exists())
    }
}
