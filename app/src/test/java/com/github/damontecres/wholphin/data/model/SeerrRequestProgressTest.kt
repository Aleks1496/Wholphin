package com.github.damontecres.wholphin.data.model

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class SeerrRequestProgressTest {
    private fun job(
        size: Long? = 100L,
        left: Long? = 50L,
        status: String = "downloading",
        id: String? = "job",
    ) = SeerrQueueProgress(id, size, left, status)

    @Test
    fun distinguishesRequestAndAvailabilityFromTransfer() {
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.APPROVAL), seerrRequestProgress(1, 2, emptyList()))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.DECLINED), seerrRequestProgress(3, 3, emptyList()))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.FAILED), seerrRequestProgress(4, 3, emptyList()))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.WAITING), seerrRequestProgress(2, 3, emptyList()))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.PARTIAL), seerrRequestProgress(2, 4, emptyList()))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.AVAILABLE), seerrRequestProgress(5, 5, emptyList()))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.DELETED), seerrRequestProgress(5, 7, emptyList()))
    }

    @Test
    fun percentDoesNotImplyAvailable() {
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.DOWNLOADING, 50), seerrRequestProgress(2, 3, listOf(job())))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.PREPARING, 100), seerrRequestProgress(2, 3, listOf(job(left = 0))))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.WARNING, 0), seerrRequestProgress(2, 3, listOf(job(left = 100, status = "warning"))))
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.PAUSED, 50), seerrRequestProgress(2, 3, listOf(job(status = "paused"))))
    }

    @Test
    fun weightsByBytesAndDeduplicatesSeasonPack() {
        val pack = job(size = 100, left = 0, id = "pack")
        val episode = job(size = 300, left = 300, id = "episode")
        assertEquals(25, seerrRequestProgress(2, 4, listOf(pack, pack, episode)).percent)
    }

    @Test
    fun unknownOrInconsistentDataHasNoPercentage() {
        for (downloads in listOf(
            listOf(job(size = null)),
            listOf(job(size = 0, left = 0)),
            listOf(job(left = -1)),
            listOf(job(left = 101)),
            listOf(job(id = null), job(id = "other")),
            listOf(job(), job(left = 10)),
        )) {
            assertEquals(null, seerrRequestProgress(2, 3, downloads).percent)
        }
    }

    @Test
    fun supportsFilesLargerThanIntAndDoesNotRoundUpToComplete() {
        assertEquals(50, seerrRequestProgress(2, 3, listOf(job(size = 8_000_000_000, left = 4_000_000_000))).percent)
        assertEquals(99, seerrRequestProgress(2, 3, listOf(job(size = 100_000_000, left = 1))).percent)
    }

    @Test
    fun distinguishesUpcomingPremiereAndConfirmedHomeRelease() {
        val today = LocalDate.of(2026, 12, 3)
        val future = today.plusDays(15)
        assertEquals(SeerrRequestPhase.AWAITING_PREMIERE, seerrRequestProgress(2, 3, emptyList(), SeerrReleaseWindow(future), today).phase)
        assertEquals(SeerrRequestPhase.AWAITING_RELEASE, seerrRequestProgress(2, 3, emptyList(), SeerrReleaseWindow(today.minusDays(1), future), today).phase)
        assertEquals(SeerrRequestPhase.WAITING, seerrRequestProgress(2, 3, emptyList(), SeerrReleaseWindow(today.minusDays(1)), today).phase)
        assertEquals(SeerrRequestPhase.WAITING, seerrRequestProgress(2, 3, emptyList(), SeerrReleaseWindow(today, today), today).phase)
        assertEquals(SeerrRequestPhase.DOWNLOADING, seerrRequestProgress(2, 3, listOf(job()), SeerrReleaseWindow(future), today).phase)
        assertEquals(SeerrRequestPhase.AVAILABLE, seerrRequestProgress(5, 5, emptyList(), SeerrReleaseWindow(future), today).phase)
    }

    @Test
    fun explicitImportWarningTakesPrecedenceOverCompletedTransfer() {
        val completed = job(left = 0, status = "completed")
        assertEquals(SeerrRequestPhase.PREPARING, seerrRequestProgress(2, 3, listOf(completed)).phase)
        val warning = completed.copy(trackedDownloadStatus = "warning", trackedDownloadState = "importPending")
        assertEquals(SeerrRequestProgress(SeerrRequestPhase.IMPORT_ERROR, 100), seerrRequestProgress(2, 3, listOf(warning)))
        assertEquals(SeerrRequestPhase.WARNING, seerrRequestProgress(2, 3, listOf(job().copy(trackedDownloadStatus = "warning"))).phase)
        assertEquals(SeerrRequestPhase.AVAILABLE, seerrRequestProgress(5, 5, listOf(warning)).phase)
    }

    @Test
    fun parsesDatesWithoutInventingMissingDates() {
        assertEquals(LocalDate.of(2026, 12, 18), seerrMetadataDate("2026-12-18T00:00:00.000Z"))
        assertEquals(null, seerrMetadataDate("unknown"))
        assertEquals(null, seerrMetadataDate("2026-02-31"))
        assertEquals(null, seerrMetadataDate(null))
    }
}
