package com.github.damontecres.wholphin.util

import java.io.File

/**
 * Structured, opt-in diagnostic journal. Never accept arbitrary log messages,
 * request URLs, headers, response bodies, titles or account identifiers.
 * 48 hourly slots, at most 400 KiB per slot (under 20 MiB in total).
 */
internal class HomeMediaDiagnosticJournal(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val slotLimit: Long = 400L * 1024,
) {
    enum class Event {
        AUTH, SEARCH, GROUPED_SEARCH, GROUPED_RESULT, LIBRARY, QUEUE,
        RELEASES, ARTWORK, METADATA, REQUEST, OTHER
    }

    enum class Outcome { HTTP, TRANSPORT, DECODE_ERROR, COMPLETE, CANCELLED }

    @Synchronized
    fun record(event: Event, outcome: Outcome, durationMs: Long, status: Int = 0, count: Int = 0, unresolved: Int = 0) {
        val now = clock()
        val hour = now / HOUR
        if (!directory.exists() && !directory.mkdirs()) return
        val slot = File(directory, "hour-${hour % 48}.log")
        if (slot.exists() && slot.lastModified() / HOUR != hour) slot.delete()
        val line = "$now ${event.name} ${outcome.name} durationMs=${durationMs.coerceAtLeast(0)} status=${status.coerceIn(0, 599)} count=${count.coerceAtLeast(0)} unresolved=${unresolved.coerceAtLeast(0)}\n"
        if (slot.length() + line.length > slotLimit) return
        slot.appendText(line, Charsets.UTF_8)
        slot.setLastModified(now)
        prune(now)
    }

    @Synchronized
    fun snapshot(): String {
        val now = clock()
        prune(now)
        return slots().sortedBy { it.lastModified() }.joinToString("") { file ->
            file.useLines { lines ->
                lines.filter {
                    val timestamp = it.substringBefore(' ').toLongOrNull()
                    timestamp != null && timestamp in (now - 48 * HOUR)..now
                }.joinToString("\n", postfix = "\n")
            }
        }
    }

    private fun slots(): List<File> = directory.listFiles()?.filter {
        it.isFile && it.name.matches(Regex("hour-(?:[0-9]|[1-3][0-9]|4[0-7])[.]log"))
    }.orEmpty()

    private fun prune(now: Long) {
        slots().filter { it.lastModified() < now - 48 * HOUR }.forEach { it.delete() }
    }

    companion object {
        private const val HOUR = 3_600_000L
    }
}

internal object HomeMediaDiagnostics {
    @Volatile
    private var journal: HomeMediaDiagnosticJournal? = null

    fun initialize(directory: File) {
        journal = HomeMediaDiagnosticJournal(directory)
    }

    fun record(
        event: HomeMediaDiagnosticJournal.Event,
        outcome: HomeMediaDiagnosticJournal.Outcome,
        durationMs: Long,
        status: Int = 0,
        count: Int = 0,
        unresolved: Int = 0,
    ) {
        if (!DebugLogTree.INSTANCE.enabled) return
        // Instrumentation must never break the application or its HTTP calls.
        runCatching { journal?.record(event, outcome, durationMs, status, count, unresolved) }
    }

    fun snapshot(): String = journal?.snapshot().orEmpty()
}
