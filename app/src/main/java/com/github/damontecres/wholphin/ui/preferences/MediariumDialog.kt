package com.github.damontecres.wholphin.ui.preferences

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.api.mediarium.MediariumConnection
import com.github.damontecres.wholphin.api.mediarium.MediariumConnectionStore
import com.github.damontecres.wholphin.api.mediarium.MediariumHttpException
import com.github.damontecres.wholphin.api.mediarium.MediariumTitle
import com.github.damontecres.wholphin.api.mediarium.withPreviousArtwork
import com.github.damontecres.wholphin.ui.components.BasicDialog
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.EditTextBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/** Native preview with encrypted, per-Jellyfin-profile connection storage. */
@Composable
fun MediariumDialog(serverId: UUID, userId: UUID, onDismissRequest: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context, serverId, userId) { MediariumConnectionStore(context, serverId, userId) }
    val url = rememberTextFieldState()
    val key = remember { TextFieldState() }
    val query = rememberTextFieldState()
    val scope = rememberCoroutineScope()
    var api by remember { mutableStateOf<MediariumApi?>(null) }
    var busy by remember { mutableStateOf(false) }
    var connection by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var lines by remember { mutableStateOf(emptyList<String>()) }
    var results by remember { mutableStateOf(emptyList<MediariumTitle>()) }
    var selected by remember { mutableStateOf<MediariumTitle?>(null) }
    var canRequest by remember { mutableStateOf(false) }
    var hasSaved by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: MediariumHttpException) {
                error = when (e.status) {
                    401, 403 -> "Недостаточно прав или неверный API-ключ"
                    409 -> "Заявка или фильм уже существует. Проверьте каталог и активность."
                    else -> "Mediarium HTTP ${e.status}"
                }
            } catch (_: Exception) {
                error = "Не удалось получить ответ Mediarium. Перед повтором проверьте активность."
            } finally {
                busy = false
            }
        }
    }

    suspend fun connect(saved: MediariumConnection, persist: Boolean) {
        val candidate = MediariumApi(saved.url, saved.apiKey)
        val version = candidate.version()
        val user = candidate.me()
        if (user.role !in setOf("member", "viewer")) {
            error = "Используйте ключ обычного семейного пользователя, не администратора."
            return
        }
        if (persist) {
            store.save(saved)
            hasSaved = true
            key.edit { replace(0, length, "") }
        }
        connection = "${version.version} · ${user.username}"
        canRequest = user.role == "member"
        api = candidate
    }

    LaunchedEffect(store) {
        run {
            try {
                val saved = store.load()
                if (saved != null) {
                    hasSaved = true
                    url.edit { replace(0, length, saved.url) }
                    connect(saved, persist = false)
                }
            } finally {
                loaded = true
            }
        }
    }

    BasicDialog(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier.width(540.dp).heightIn(max = 440.dp)
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Mediarium — подключение", style = MaterialTheme.typography.titleLarge)
            if (!loaded) {
                Text("Проверка сохранённого подключения…")
            } else if (api == null) {
                Text("Адрес сервера")
                EditTextBox(state = url, enabled = !busy)
                Text("API-ключ семейного пользователя")
                EditTextBox(state = key, enabled = !busy, isPassword = true)
                Button(
                    enabled = !busy && url.text.isNotBlank() && key.text.isNotBlank(),
                    onClick = {
                        run {
                            connect(MediariumConnection(url.text.toString().trim(), key.text.toString().trim()), persist = true)
                        }
                    },
                ) { Text("Подключиться") }
            } else {
                Text(connection)
                Text("Найти произведение для заявки")
                EditTextBox(state = query, enabled = !busy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && query.text.isNotBlank(), onClick = {
                        run {
                            lines = emptyList()
                            selected = null
                            val snapshot = api!!.groupedCatalog(query.text.toString())
                            val tracked = api!!.library().associateBy { it.kind to it.tmdbId }
                            results = snapshot.titles.take(12).map { group ->
                                val candidate = MediariumTitle(
                                    kind = group.kind,
                                    tmdbId = requireNotNull(group.tmdbId),
                                    title = group.title,
                                    year = group.year ?: 0,
                                    posterUrl = group.posterUrl(),
                                    overview = group.overview,
                                )
                                tracked[candidate.kind to candidate.tmdbId]?.asTitle()?.withPreviousArtwork(candidate)
                                    ?: candidate
                            }
                            lines = snapshot.summaryLines()
                        }
                    }) { Text("Найти") }
                    Button(enabled = !busy, onClick = {
                        run {
                            lines = emptyList()
                            selected = null
                            results = emptyList()
                            val requests = api!!.requests().requests.orEmpty()
                            val queue = api!!.queue()
                            lines = listOf("Requests: ${requests.size}", "Queue: ${queue.size}") +
                                requests.take(8).map { "${it.title}: ${it.status}" } +
                                queue.take(8).map { item ->
                                    "${item.title}: ${item.status}" +
                                        (item.displayPercent?.let { " · $it%" } ?: "")
                                }
                        }
                    }) { Text("Активность") }
                }
            }
            selected?.let { title ->
                Text("Оформить заявку: ${title.title} (${title.year})?")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = {
                        run {
                            // Only an explicit second click can send the write.
                            selected = null
                            results = emptyList()
                            lines = emptyList()
                            val added = api!!.addTitle(title)
                            lines = listOf(
                                if (added.requested) "Заявка отправлена на одобрение"
                                else "Добавлено в медиатеку. Состояние смотрите в активности."
                            )
                        }
                    }) { Text("Подтвердить") }
                    Button(enabled = !busy, onClick = { selected = null }) { Text("Отмена") }
                }
            }
            if (selected == null) {
                results.forEach { title ->
                    Button(
                        enabled = !busy && canRequest && !title.inLibrary,
                        onClick = { selected = title },
                    ) {
                        Text("${title.title} (${title.year})" +
                            if (title.inLibrary) " · уже в медиатеке" else "")
                    }
                }
            }
            if (busy) Text("Загрузка…")
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            lines.forEach { Text(it) }
            if (loaded) {
                Button(enabled = !busy, onClick = {
                    run {
                        store.clear()
                        api = null
                        hasSaved = false
                        canRequest = false
                        connection = ""
                        selected = null
                        results = emptyList()
                        lines = emptyList()
                        key.edit { replace(0, length, "") }
                    }
                }) { Text(if (hasSaved) "Забыть подключение" else "Очистить подключение") }
            }
            Button(onClick = onDismissRequest) { Text("Закрыть") }
        }
    }
}
