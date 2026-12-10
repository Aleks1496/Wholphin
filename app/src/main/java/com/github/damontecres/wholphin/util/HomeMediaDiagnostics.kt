package com.github.damontecres.wholphin.util

import java.io.File
import java.util.UUID
import com.github.damontecres.wholphin.BuildConfig
import android.util.Base64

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
    enum class Method { GET, POST, PUT, PATCH, DELETE, OTHER, NONE }

    // Exception messages can contain credentials or server response content.
    // Preserve exception types and application stack frames, not messages.
    private fun failureDetails(error: Throwable?): String {
        if (error == null) return ""
        return generateSequence(error) { it.cause }.take(4).joinToString(";", prefix = " error=") { cause ->
            val type = cause.javaClass.name.take(180)
            val frames = cause.stackTrace.filter { it.className.startsWith("com.github.damontecres.wholphin.") }.take(8)
                .joinToString(",") { "${it.className}.${it.methodName}:${it.lineNumber}" }
            "$type[$frames]"
        }
    }

    @Synchronized
    fun record(event: Event, outcome: Outcome, durationMs: Long, status: Int = 0, count: Int = 0, unresolved: Int = 0, method: Method = Method.NONE, bytes: Long = -1, error: Throwable? = null): String? {
        val now = clock()
        val hour = now / HOUR
        if (!directory.exists() && !directory.mkdirs()) return null
        val slot = File(directory, "hour-${hour % 48}.log")
        if (slot.exists() && slot.lastModified() / HOUR != hour && !slot.delete()) return null
        val line = "$now ${event.name} ${outcome.name} durationMs=${durationMs.coerceAtLeast(0)} status=${status.coerceIn(0, 599)} count=${count.coerceAtLeast(0)} unresolved=${unresolved.coerceAtLeast(0)} method=${method.name} bytes=${bytes.coerceAtLeast(-1)}${failureDetails(error)}\n"
        if (slot.length() + line.length > slotLimit) return null
        slot.appendText(line, Charsets.UTF_8)
        slot.setLastModified(now)
        prune(now)
        return line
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

/** Random local identifier; not an account, Android ID, MAC or authentication token. */
internal fun diagnosticInstallationId(directory: File): String {
    check(directory.isDirectory || directory.mkdirs())
    val file = File(directory, "installation-id")
    val existing = if (file.isFile && file.length() == 32L) file.readText() else ""
    if (Regex("[a-f0-9]{32}").matches(existing)) return existing
    val id = UUID.randomUUID().toString().replace("-", "")
    val temp = File.createTempFile("installation-", ".tmp", directory)
    try {
        temp.writeText(id)
        check(temp.renameTo(file)) { "Cannot persist diagnostic installation identifier" }
    } finally {
        temp.delete()
    }
    return id
}

internal object HomeMediaDiagnostics {
    @Volatile
    private var journal: HomeMediaDiagnosticJournal? = null

    @Volatile
    private var syslog: HomeMediaSyslog? = null

    fun initialize(directory: File) {
        journal = HomeMediaDiagnosticJournal(directory)
        // Missing or invalid CA disables network transport, not local diagnostics.
        syslog = runCatching {
            BuildConfig.HOME_MEDIA_SYSLOG_CA_DER.takeIf { it.isNotBlank() }?.let {
                HomeMediaSyslog(
                    "10.4.222.127", Base64.decode(it, Base64.NO_WRAP),
                    { DebugLogTree.INSTANCE.enabled },
                    installation = diagnosticInstallationId(directory),
                )
            }
        }.getOrNull()
    }

    fun record(
        event: HomeMediaDiagnosticJournal.Event,
        outcome: HomeMediaDiagnosticJournal.Outcome,
        durationMs: Long,
        status: Int = 0,
        count: Int = 0,
        unresolved: Int = 0,
        method: HomeMediaDiagnosticJournal.Method = HomeMediaDiagnosticJournal.Method.NONE,
        bytes: Long = -1,
        error: Throwable? = null,
    ) {
        if (!DebugLogTree.INSTANCE.enabled) return
        // Instrumentation must never break the application or its HTTP calls.
        runCatching {
            journal?.record(event, outcome, durationMs, status, count, unresolved, method, bytes, error)?.let { syslog?.offer(it) }
        }
    }

    fun snapshot(): String = journal?.snapshot().orEmpty()
}
