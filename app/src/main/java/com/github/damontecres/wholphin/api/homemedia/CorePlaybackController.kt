package com.github.damontecres.wholphin.api.homemedia

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Isolated playback controller for a dedicated Wholphin ExoPlayer.
 * The future screen supplies the file picker and a newly created player;
 * this controller owns release of that player. Cancel the enclosing job
 * to exit playback. Never share the player with an active Jellyfin screen.
 */
@UnstableApi
class CorePlaybackController(private val api: HomeMediaApi) {
    suspend fun play(
        releaseRef: String,
        chooseFile: suspend (List<CorePlaybackFile>) -> Int,
        createPlayer: suspend () -> ExoPlayer,
        onHistoryWarning: () -> Unit,
        historyKey: String? = null,
        external: (suspend (String, String, Long) -> ExternalResult)? = null,
        onPlayerChanged: (ExoPlayer?) -> Unit = {},
    ) = withContext(Dispatchers.Main.immediate) {
        val session = if (historyKey == null) api.openStream(releaseRef) else api.resumeStream(historyKey)
        api.duringPlayback(session.id) playback@{
            val state = api.streamState(session.id)
            if (state.state != "ready" || state.files.isEmpty()) {
                throw IOException("Core stream has no playable files")
            }
            val fileId = if (historyKey == null) chooseFile(state.files) else requireNotNull(session.resumeFileId)
            require(state.files.any { it.id == fileId })
            api.selectFile(session.id, fileId)
            val previous = api.progress(session.id)
            if (previous.fileId != fileId || (historyKey != null && previous.key != historyKey)) throw IOException("Unexpected Core progress file")
            val tracker = CoreProgressTracker(previous) { position, duration, completed, revision ->
                api.saveProgress(session.id, fileId, position, duration, completed, revision)
            }
            if (external != null) {
                val name = state.files.first { it.id == fileId }.name
                val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    api.localRelay(session.id).use { relay ->
                        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                            external(relay.url, name, tracker.resumePositionMs)
                        }
                    }
                }
                val update = result.progress(previous.durationMs)
                if (update != null) {
                    try {
                        tracker.record(update.first, update.second, result.code == 1)
                    } catch (_: IOException) { onHistoryWarning() }
                } else if (result.code == 0) onHistoryWarning()
                return@playback
            }
            val player = createPlayer()
            var started = false
            var ended = false
            var latest: Snapshot? = null
            suspend fun persist(snapshot: Snapshot) {
                try {
                    val acknowledged = withTimeoutOrNull(15_000L) {
                        tracker.record(snapshot.position, snapshot.duration, snapshot.completed)
                        true
                    }
                    if (acknowledged != true) onHistoryWarning()
                } catch (_: IOException) {
                    // Tracker will not overwrite a newer or uncertain revision.
                    onHistoryWarning()
                }
            }

            try {
                check(player.applicationLooper == Looper.getMainLooper())
                player.setMediaSource(api.mediaSource(session.id), tracker.resumePositionMs)
                onPlayerChanged(player)
                player.prepare()
                player.play()
                var nextSave = SystemClock.elapsedRealtime() + 30_000L
                var playing = false
                while (true) {
                    player.playerError?.let { throw it }
                    if (player.isPlaying) started = true
                    ended = player.playbackState == Player.STATE_ENDED
                    if (started || ended) {
                        latest = snapshot(player, ended)
                    }
                    if (ended) break
                    val now = SystemClock.elapsedRealtime()
                    val paused = playing && !player.playWhenReady
                    playing = player.playWhenReady
                    if (paused || now >= nextSave) {
                        latest?.let { persist(it) }
                        nextSave = SystemClock.elapsedRealtime() + 30_000L
                    }
                    delay(1_000L)
                }
            } finally {
                // Capture before releasing the player. A cancelled save is
                // treated as uncertain by the tracker and cannot be replayed.
                try {
                    if (started || ended) latest = snapshot(player, ended) ?: latest
                } finally {
                    try {
                        onPlayerChanged(null)
                    } finally {
                        player.release()
                    }
                }
                latest?.let { final ->
                    withContext(NonCancellable) { persist(final) }
                }
            }
        }
    }

    private fun snapshot(player: Player, completed: Boolean): Snapshot? {
        val duration = player.duration
        val position = player.currentPosition
        if (duration !in 1..604800000L || position !in 0..duration) return null
        return Snapshot(position, duration, completed)
    }

    private data class Snapshot(val position: Long, val duration: Long, val completed: Boolean)
}
