package com.github.damontecres.wholphin.ui.discover

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.github.damontecres.wholphin.api.homemedia.RecentVideo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.homemedia.CorePlaybackController
import com.github.damontecres.wholphin.api.homemedia.CorePlaybackFile
import com.github.damontecres.wholphin.api.homemedia.CoreRelease
import com.github.damontecres.wholphin.api.homemedia.HomeMediaApi
import com.github.damontecres.wholphin.api.homemedia.HomeMediaHttpException
import com.github.damontecres.wholphin.ui.components.Button
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The caller supplies a dedicated ExoPlayer and a trusted Core API session.
 * Playback uses a full-display window, independent of the catalogue navigation.
 */
@UnstableApi
@Composable
fun CoreMediaScreen(
    api: HomeMediaApi,
    createPlayer: suspend () -> ExoPlayer,
    modifier: Modifier = Modifier,
    onSave: ((CoreRelease) -> Unit)? = null,
) {
    key(api) {
        CoreMediaSession(api, createPlayer, modifier, onSave)
    }
}

private data class FileChoice(
    val files: List<CorePlaybackFile>,
    val answer: CompletableDeferred<Int>,
)

private class PlayerBinding {
    var view: PlayerView? = null
}

@UnstableApi
@Composable
internal fun CoreMediaSession(
    api: HomeMediaApi,
    createPlayer: suspend () -> ExoPlayer,
    modifier: Modifier,
    onSave: ((CoreRelease) -> Unit)?,
    resume: RecentVideo? = null,
    onExit: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val launchExternal = rememberStreamLauncher()
    val controller = remember(api) { CorePlaybackController(api) }
    val binding = remember { PlayerBinding() }
    var catalogueGeneration by remember { mutableStateOf(0) }
    var active by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf<FileChoice?>(null) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf("") }
    var historyWarning by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }

    fun watch(release: CoreRelease?) {
        if (active) return
        // An immediate open failure may finish before Compose observes active=true.
        // Never reuse the previous catalogue's transient release selection.
        catalogueGeneration++
        active = true
        error = ""
        historyWarning = false
        stopping = false
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val mode = context.pickStreamPlayer()
                controller.play(
                    external = if (mode == StreamPlayer.BUILTIN) null else { url, title, offset ->
                        launchExternal(mode, url, title, offset)
                    },
                    releaseRef = release?.releaseRef.orEmpty(),
                    historyKey = resume?.key,
                    chooseFile = { files ->
                        val pending = FileChoice(files, CompletableDeferred())
                        choice = pending
                        try {
                            pending.answer.await()
                        } finally {
                            choice = null
                            pending.answer.cancel()
                        }
                    },
                    createPlayer = createPlayer,
                    onHistoryWarning = { historyWarning = true; if (resume != null) error = "Плеер не вернул позицию или её не удалось сохранить." },
                    onPlayerChanged = { next ->
                        // Detach synchronously before controller releases the player.
                        binding.view?.player = next
                        player = next
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: PlayerUnavailable) {
                error = "Плеер не найден. Установите его или выберите встроенный в настройках каталога."
            } catch (e: HomeMediaHttpException) {
                error = when (e.status) {
                    401, 403 -> "Необходимо повторно войти в профиль."
                    404 -> if (resume == null) "Раздача или сеанс недоступны. Повторите поиск." else "Не удалось найти тот же файл. Откройте раздачу через поиск."
                    502 -> "Сервис не смог получить данные раздачи. Попробуйте ещё раз."
                    429 -> "Достигнут лимит одновременных просмотров."
                    503 -> "Потоковый сервис пока недоступен."
                    else -> "Не удалось открыть или продолжить просмотр."
                }
            } catch (_: Exception) {
                error = "Не удалось воспроизвести видео."
            } finally {
                binding.view?.player = null
                choice = null
                player = null
                active = false
                if (resume != null && error.isEmpty()) onExit()
                stopping = false
            }
        }
    }

    fun stop() {
        if (!stopping) {
            stopping = true
            job?.cancel()
        }
    }

    LaunchedEffect(resume?.key) { if (resume != null) watch(null) }
    BackHandler(enabled = active) { stop() }

    // The catalogue is recreated after playback; no stale release references are reused.
    Box(modifier.fillMaxSize()) {
        if (resume != null && player == null) {
            CoreFullscreenDialog(onDismissRequest = { if (active) stop() else onExit() }) {
                Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                    Text(if (error.isEmpty()) "Возобновляем просмотр…" else error)
                    Button(onClick = { if (active) stop() else onExit() }) {
                        Text(if (active) "Отмена" else "Назад")
                    }
                }
            }
        } else if (!active) {
            Column(Modifier.fillMaxSize()) {
                if (error.isNotEmpty()) Text(error, modifier = Modifier.padding(12.dp))
                if (historyWarning) Text("Не удалось сохранить позицию просмотра.", modifier = Modifier.padding(12.dp))
                key(catalogueGeneration) {
                    CoreCataloguePage(api, ::watch, Modifier.weight(1f), onSave = onSave)
                }
            }
        } else {
            val current = player
            val pending = choice
            when {
                current != null -> {
                    CoreFullscreenDialog(onDismissRequest = ::stop) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { context ->
                                PlayerView(context).apply {
                                    useController = true
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                                    isFocusable = true
                                    binding.view = this
                                    this.player = current
                                    isFocusableInTouchMode = true
                                    requestFocus()
                                    post { if (isAttachedToWindow) requestFocus() }
                                }
                            },
                            update = { view ->
                                binding.view = view
                                view.player = current
                            },
                            onReset = null,
                            onRelease = { view ->
                                view.player = null
                                if (binding.view === view) binding.view = null
                            },
                        )
                        if (historyWarning) {
                            Text("Позиция просмотра не сохранена.", Modifier.align(Alignment.TopCenter).padding(12.dp))
                        }
                    }
                }
                pending != null && !stopping -> CoreFilePicker(
                    pending.files,
                    { id -> pending.answer.complete(id) },
                    Modifier.fillMaxSize(),
                )
                else -> Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(if (stopping) "Завершение просмотра…" else "Подключение к раздаче…")
                    Button(onClick = ::stop, enabled = !stopping) { Text("Отмена") }
                }
            }
        }
    }
}
