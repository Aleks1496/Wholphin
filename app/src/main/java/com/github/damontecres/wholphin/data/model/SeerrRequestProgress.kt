package com.github.damontecres.wholphin.data.model

data class SeerrQueueProgress(
    val downloadId: String?,
    val size: Long?,
    val sizeLeft: Long?,
    val status: String?,
)

enum class SeerrRequestPhase {
    APPROVAL,
    DECLINED,
    FAILED,
    AVAILABLE,
    PARTIAL,
    WAITING,
    DOWNLOADING,
    PAUSED,
    WARNING,
    PREPARING,
    DELETED,
    UNKNOWN,
}

data class SeerrRequestProgress(
    val phase: SeerrRequestPhase,
    val percent: Int? = null,
)

/**
 * The percentage is for active queue data, not for the whole movie/series library.
 * In particular, 100% transferred does not mean the media has been imported.
 */
fun seerrRequestProgress(
    requestStatus: Int?,
    mediaStatus: Int?,
    downloads: List<SeerrQueueProgress>,
): SeerrRequestProgress {
    if (requestStatus == 1) return SeerrRequestProgress(SeerrRequestPhase.APPROVAL)
    if (requestStatus == 3) return SeerrRequestProgress(SeerrRequestPhase.DECLINED)
    if (requestStatus == 4) return SeerrRequestProgress(SeerrRequestPhase.FAILED)
    if (mediaStatus == 5) return SeerrRequestProgress(SeerrRequestPhase.AVAILABLE)
    if (mediaStatus == 7) return SeerrRequestProgress(SeerrRequestPhase.DELETED)

    if (downloads.isEmpty()) {
        return SeerrRequestProgress(
            when {
                mediaStatus == 4 -> SeerrRequestPhase.PARTIAL
                requestStatus == 2 || mediaStatus == 3 -> SeerrRequestPhase.WAITING
                else -> SeerrRequestPhase.UNKNOWN
            },
        )
    }

    val percent = queuePercent(downloads)
    val statuses = downloads.mapNotNull { it.status?.lowercase() }
    val phase =
        when {
            statuses.any { it in setOf("warning", "error", "failed") } -> SeerrRequestPhase.WARNING
            percent == 100 -> SeerrRequestPhase.PREPARING
            "downloading" in statuses -> SeerrRequestPhase.DOWNLOADING
            "paused" in statuses -> SeerrRequestPhase.PAUSED
            "queued" in statuses -> SeerrRequestPhase.WAITING
            else -> SeerrRequestPhase.UNKNOWN
        }
    return SeerrRequestProgress(phase, percent)
}

private fun queuePercent(downloads: List<SeerrQueueProgress>): Int? {
    // A season pack may appear once per episode. Do not count it repeatedly.
    if (downloads.size > 1 && downloads.any { it.downloadId.isNullOrBlank() }) return null
    if (downloads.any { it.size == null || it.size <= 0L || it.sizeLeft == null || it.sizeLeft !in 0L..it.size }) {
        return null
    }
    val groups = downloads.groupBy { it.downloadId }
    if (groups.values.any { group -> group.map { it.size to it.sizeLeft }.distinct().size != 1 }) return null
    val unique = groups.values.map { it.first() }
    val total = unique.sumOf { it.size!!.toDouble() }
    val left = unique.sumOf { it.sizeLeft!!.toDouble() }
    return ((total - left) * 100.0 / total).toInt().coerceIn(0, if (left == 0.0) 100 else 99)
}
