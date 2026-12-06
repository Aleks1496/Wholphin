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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.api.mediarium.MediariumHttpException
import com.github.damontecres.wholphin.api.mediarium.MediariumTitle
import com.github.damontecres.wholphin.ui.components.BasicDialog
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.EditTextBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Native preview. Credentials are held only in this dialog's memory.
 * Use a dedicated family member API key; never put an admin key on the TV.
 */
@Composable
fun MediariumDialog(onDismissRequest: () -> Unit) {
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

    BasicDialog(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier.width(540.dp).heightIn(max = 440.dp)
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Mediarium — тестовый режим", style = MaterialTheme.typography.titleLarge)
            if (api == null) {
                Text("Адрес сервера")
                EditTextBox(state = url, enabled = !busy)
                Text("API-ключ семейного пользователя")
                EditTextBox(state = key, enabled = !busy, isPassword = true)
                Button(
                    enabled = !busy && url.text.isNotBlank() && key.text.isNotBlank(),
                    onClick = {
                        run {
                            val candidate = MediariumApi(url.text.toString(), key.text.toString())
                            val version = candidate.version()
                            val user = candidate.me()
                            connection = "${version.version} · ${user.username}"
                            canRequest = user.role == "member"
                            api = candidate
                        }
                    },
                ) { Text("Подключиться") }
            } else {
                Text(connection)
                Text("Поиск по каталогу")
                EditTextBox(state = query, enabled = !busy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && query.text.isNotBlank(), onClick = {
                        run {
                            lines = emptyList()
                            selected = null
                            results = api!!.search(query.text.toString()).filter {
                                it.tmdbId > 0 && it.kind in setOf("movie", "tv")
                            }.take(12)
                            if (results.isEmpty()) lines = listOf("Ничего не найдено")
                        }
                    }) { Text("Поиск") }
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
            Button(onClick = onDismissRequest) { Text("Закрыть") }
        }
    }
}
