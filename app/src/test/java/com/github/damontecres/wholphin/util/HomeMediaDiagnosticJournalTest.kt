package com.github.damontecres.wholphin.util

import com.github.damontecres.wholphin.util.HomeMediaDiagnosticJournal.Event
import com.github.damontecres.wholphin.util.HomeMediaDiagnosticJournal.Outcome
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomeMediaDiagnosticJournalTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun journalPersistsAcrossInstancesAndContainsOnlyStructuredFields() {
        val dir = folder.newFolder()
        val now = 1_800_000_000_000L
        HomeMediaDiagnosticJournal(dir, { now }).record(Event.GROUPED_RESULT, Outcome.COMPLETE, 123, count = 4, unresolved = 2)
        val report = HomeMediaDiagnosticJournal(dir, { now }).snapshot()
        assertTrue(report.contains("GROUPED_RESULT COMPLETE durationMs=123 status=0 count=4 unresolved=2"))
        assertFalse(report.contains("http"))
        assertFalse(report.contains("token"))
    }

    @Test
    fun expiredSlotsAreRemovedAndSlotSizeIsBounded() {
        val dir = folder.newFolder()
        var now = 1_800_000_000_000L
        val journal = HomeMediaDiagnosticJournal(dir, { now }, slotLimit = 200)
        repeat(30) { journal.record(Event.AUTH, Outcome.HTTP, 5, 401) }
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 200)
        assertTrue(journal.snapshot().contains("status=401"))
        now += 49 * 3_600_000L
        journal.record(Event.SEARCH, Outcome.HTTP, 10, 200)
        val report = journal.snapshot()
        assertFalse(report.contains("status=401"))
        assertTrue(report.contains("SEARCH HTTP"))
    }
}
