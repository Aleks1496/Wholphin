package com.github.damontecres.wholphin.util

import org.junit.Assert.*
import org.junit.Test

class HomeMediaSyslogTest {
    @Test
    fun frameUsesOctetCountAndRfc5424Header() {
        val frame = syslogFrame("1800000000000 SEARCH COMPLETE count=2 тест\n")
        val split = frame.indexOf(32.toByte())
        val declared = frame.copyOfRange(0, split).toString(Charsets.US_ASCII).toInt()
        val message = frame.copyOfRange(split + 1, frame.size)
        assertEquals(message.size, declared)
        assertTrue(message.toString(Charsets.UTF_8).startsWith("<134>1 2027-01-15T08:00:00Z - Wholphin - HM-DIAG - "))
        assertTrue(message.toString(Charsets.UTF_8).endsWith("тест"))
    }

    @Test
    fun transportErrorsUseWarningSeverityAndSingleFrame() {
        val frame = syslogFrame("1800000000000 AUTH TRANSPORT\r\nnext")
        val message = frame.toString(Charsets.UTF_8).substringAfter(' ')
        assertTrue(message.startsWith("<132>1 "))
        assertFalse(message.contains('\r'))
        assertFalse(message.contains('\n'))
    }
}
