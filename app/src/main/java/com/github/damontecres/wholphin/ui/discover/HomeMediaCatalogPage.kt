package com.github.damontecres.wholphin.ui.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.api.mediarium.MediariumHttpException
import com.github.damontecres.wholphin.api.mediarium.MediariumTitle
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.EditTextBox
import com.github.damontecres.wholphin.ui.tryRequestFocus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeMediaCatalogViewModel @Inject constructor(repository: ServerRepository) : ViewModel() {
    val current = repository.current
}

/** Native catalogue for the household. No setup, credentials or backend names. */
@Composable
fun HomeMediaCatalogPage(api: MediariumApi, modifier: Modifier = Modifier) {
    val query = rememberTextFieldState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<MediariumTitle>()) }
    var activity by remember { mutableStateOf(emptyList<String>()) }
    var selected by remember { mutableStateOf<MediariumTitle?>(null) }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        message = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: MediariumHttpException) {
                error = when (e.status) {
                    409 -> "Уже добавлено. Проверьте активность."
                    401, 403 -> "Каталог пока недоступен для этого профиля."
                    else -> "Каталог временно недоступен. Попробуйте ещё раз."
                }
            } catch (_: Exception) {
                error = "Не удалось получить ответ сервера. Проверьте активность перед повтором."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { focus.tryRequestFocus() }

    Column(modifier = modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Поиск фильмов и сериалов", style = MaterialTheme.typography.headlineSmall)
        EditTextBox(state = query, enabled = !busy, modifier = Modifier.focusRequester(focus))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(enabled = !busy && query.text.isNotBlank(), onClick = {
                run {
                    selected = null
                    activity = emptyList()
                    results = api.search(query.text.toString()).filter { it.tmdbId > 0 && it.kind in setOf("movie", "tv") }
                    if (results.isEmpty()) message = "Ничего не найдено"
                }
            }) { Text("Найти") }
            Button(enabled = !busy, onClick = {
                run {
                    selected = null
                    results = emptyList()
                    val requests = api.requests().requests.orEmpty()
                    val queue = api.queue()
                    activity = requests.map { item ->
                        val status = when (item.status) {
                            "pending" -> "Ожидает обработки"
                            "approved" -> "Принято"
                            "declined" -> "Отклонено"
                            else -> "В обработке"
                        }
                        "${item.title}: $status"
                    } + queue.map { item ->
                        val status = when (item.status) {
                            "queued" -> "В очереди"
                            "downloading" -> "Загружается"
                            "importing" -> "Подготовка"
                            "completed" -> "Загрузка завершена"
                            "failed" -> "Ошибка загрузки"
                            "paused" -> "Приостановлено"
                            else -> "В обработке"
                        }
                        "${item.title}: $status" + (item.displayPercent?.let { " · $it%" } ?: "")
                    }
                    if (activity.isEmpty()) message = "Активных загрузок нет"
                }
            }) { Text("Загрузки") }
        }
        selected?.let { title ->
            Text("Добавить «${title.title}»?")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !busy, onClick = {
                    run {
                        selected = null
                        val added = api.addTitle(title)
                        results = results.map { if (it.kind == title.kind && it.tmdbId == title.tmdbId) it.copy(inLibrary = true) else it }
                        message = if (added.requested) "Заявка принята" else "Добавлено в очередь обработки"
                    }
                }) { Text("Добавить") }
                Button(enabled = !busy, onClick = { selected = null }) { Text("Отмена") }
            }
        }
        if (busy) Text("Загрузка…")
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (message.isNotBlank()) Text(message)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results, key = { "${it.kind}-${it.tmdbId}" }) { title ->
                Button(enabled = !busy && selected == null && !title.inLibrary, onClick = { selected = title }) {
                    Text("${title.title} (${title.year})" + if (title.inLibrary) " · Уже добавлено" else "")
                }
            }
            items(activity) { Text(it) }
        }
    }
}
