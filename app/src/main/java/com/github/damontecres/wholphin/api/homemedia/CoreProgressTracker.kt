package com.github.damontecres.wholphin.api.homemedia

/**
 * Single-writer progress state for one selected file. A lost acknowledgement
 * or stale revision disables further writes for this playback, rather than
 * guessing whether the server committed the update.
 */
internal class CoreProgressTracker(
    private val initial: CoreProgress,
    private val write: suspend (Long, Long, Boolean, ULong) -> CoreProgress,
) {
    private var acknowledged = initial
    private var writable = true

    val resumePositionMs: Long
        get() = if (initial.completed || initial.durationMs <= 0 ||
            initial.positionMs !in 0 until initial.durationMs
        ) 0L else initial.positionMs

    suspend fun record(positionMs: Long, durationMs: Long, completed: Boolean) {
        if (!writable || durationMs !in 1..604800000L || positionMs !in 0..durationMs) return
        if (acknowledged.revision != 0uL &&
            acknowledged.positionMs == positionMs && acknowledged.durationMs == durationMs &&
            acknowledged.completed == completed
        ) return
        // Set before the suspension: cancellation can mean an unknown outcome.
        writable = false
        val updated = write(positionMs, durationMs, completed, acknowledged.revision)
        if (updated.fileId != initial.fileId || updated.key != initial.key ||
            updated.revision <= acknowledged.revision || updated.positionMs != positionMs ||
            updated.durationMs != durationMs || updated.completed != completed
        ) {
            throw java.io.IOException("Unexpected Core progress acknowledgement")
        }
        acknowledged = updated
        writable = true
    }
}
