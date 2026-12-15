package com.github.damontecres.wholphin.api.homemedia

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Owns one selected session for the duration of a structured playback block.
 * A heartbeat failure ends playback rather than silently using an expired
 * session. Playback must release its player and readers before returning.
 * A bounded close is attempted even when the screen is cancelled.
 */
internal suspend fun <T> runCorePlayback(
    heartbeat: suspend () -> Unit,
    close: suspend () -> Unit,
    playback: suspend () -> T,
): T {
    var primary: Throwable? = null
    try {
        return coroutineScope {
            withTimeout(20_000L) { heartbeat() }
            val keepAlive = launch {
                while (true) {
                    delay(30_000L)
                    // Convert the timeout into a failure of the parent scope:
                    // a child TimeoutCancellationException alone is not fatal.
                    val acknowledged = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                        heartbeat()
                        true
                    }
                    if (acknowledged != true) throw java.io.IOException("Core heartbeat timed out")
                }
            }
            try {
                playback()
            } finally {
                keepAlive.cancel()
            }
        }
    } catch (failure: Throwable) {
        primary = failure
        throw failure
    } finally {
        try {
            withContext(NonCancellable) {
                withTimeout(10_000L) { close() }
            }
        } catch (cleanup: Throwable) {
            val original = primary
            if (original == null) throw cleanup
            if (original !== cleanup) original.addSuppressed(cleanup)
        }
    }
}
