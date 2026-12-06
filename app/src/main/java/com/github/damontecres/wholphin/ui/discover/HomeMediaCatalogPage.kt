package com.github.damontecres.wholphin.ui.discover

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import kotlinx.coroutines.delay
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.tv.material3.Card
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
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
    val confirmFocus = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<MediariumTitle>()) }
    var activity by remember { mutableStateOf(emptyList<MediariumTitle>()) }
    var showActivity by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<MediariumTitle?>(null) }

    fun run(operation: String, action: suspend () -> Unit) {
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
                Timber.w("Home catalog %s HTTP %d", operation, e.status)
                error = when (e.status) {
                    409 -> "Уже добавлено. Проверьте активность."
                    401, 403 -> "Каталог пока недоступен для этого профиля."
                    else -> "Каталог временно недоступен. Попробуйте ещё раз."
                }
            } catch (e: Exception) {
                Timber.w("Home catalog %s error %s", operation, e.javaClass.simpleName)
                error = if (operation == "add") "Не удалось подтвердить добавление. Проверьте список загрузок." else "Не удалось загрузить данные. Попробуйте ещё раз."
            } finally {
                busy = false
            }
        }
    }

    suspend fun refreshActivity() {
        val tracked = api.library().map { it.asTitle() }
        activity = tracked.filter { it.status !in setOf("available", "downloaded", "completed") }
        selected?.let { old ->
            tracked.firstOrNull { it.kind == old.kind && it.tmdbId == old.tmdbId }?.let { updated ->
                selected = updated
            }
        }
        results = results.map { old ->
            tracked.firstOrNull { it.kind == old.kind && it.tmdbId == old.tmdbId } ?: old
        }
    }

    // Poll only the visible download screen or the detail of a tracked title.
    // Keep the last successful snapshot if the service is momentarily unavailable.
    LaunchedEffect(showActivity, selected?.kind, selected?.tmdbId, selected?.inLibrary) {
        while (showActivity || selected?.inLibrary == true) {
            if (!busy) {
                try { refreshActivity() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { Timber.w("Home catalog refresh: %s", e.javaClass.simpleName) }
            }
            delay(if (activity.any { it.status in setOf("downloading", "importing") }) 5_000L else 30_000L)
        }
    }

    BackHandler(enabled = selected != null) { selected = null }
    LaunchedEffect(Unit) { focus.tryRequestFocus() }
    LaunchedEffect(selected?.kind, selected?.tmdbId) { if (selected != null) confirmFocus.tryRequestFocus() }

    Column(modifier = modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Поиск фильмов и сериалов", style = MaterialTheme.typography.headlineSmall)
        EditTextBox(state = query, enabled = !busy, modifier = Modifier.focusRequester(focus))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(enabled = !busy && query.text.isNotBlank(), onClick = {
                run("search") {
                    selected = null
                    showActivity = false
                    results = emptyList()
                    results = api.search(query.text.toString()).filter { it.tmdbId > 0 && it.kind in setOf("movie", "tv") }.distinctBy { it.kind to it.tmdbId }
                    if (results.isEmpty()) message = "Ничего не найдено"
                }
            }) { Text("Найти") }
            Button(enabled = !busy, onClick = {
                run("activity") {
                    selected = null
                    showActivity = true
                    refreshActivity()
                    if (activity.isEmpty()) message = "Активных загрузок нет"
                }
            }) { Text("Загрузки") }
        }
        selected?.let { title ->
            Text(title.title, style = MaterialTheme.typography.headlineSmall)
            if (title.year > 0) Text(title.year.toString())
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Box(Modifier.width(156.dp)) { HomeMediaPosterCard(api, title) {} }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(homeMediaStatus(title), style = MaterialTheme.typography.titleMedium)
            title.overview?.takeIf { it.isNotBlank() }?.let {
                Text(it, maxLines = 7, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!title.inLibrary) Button(modifier = Modifier.focusRequester(confirmFocus), enabled = !busy, onClick = {
                    run("add") {
                        // Do not automatically replay a write whose result is unknown.
                        try {
                            api.addTitle(title)
                            results = results.map { if (it.kind == title.kind && it.tmdbId == title.tmdbId) it.copy(inLibrary = true) else it }
                            message = "Добавлено. Проверяйте состояние в разделе загрузок."
                            selected = title.copy(inLibrary = true, status = "missing")
                        } catch (e: MediariumHttpException) {
                            if (e.status != 409) throw e
                            results = results.map { if (it.kind == title.kind && it.tmdbId == title.tmdbId) it.copy(inLibrary = true) else it }
                            selected = title.copy(inLibrary = true, status = "missing")
                            message = "Уже добавлено."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            selected = null
                            // Reconcile without issuing a second write.
                            val refreshed = try { api.search(title.title) } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { emptyList() }
                            if (refreshed.any { it.kind == title.kind && it.tmdbId == title.tmdbId && it.inLibrary }) {
                                results = results.map { if (it.kind == title.kind && it.tmdbId == title.tmdbId) it.copy(inLibrary = true) else it }
                                selected = refreshed.first { it.kind == title.kind && it.tmdbId == title.tmdbId }
                                message = "Добавление подтверждено сервером."
                            } else throw e
                        }
                    }
                }) { Text("Добавить") }
                Button(modifier = if (title.inLibrary) Modifier.focusRequester(confirmFocus) else Modifier, enabled = !busy, onClick = { selected = null }) { Text("Назад") }
            }
                }
            }
        }
        if (busy) Text("Загрузка…")
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (message.isNotBlank()) Text(message)
        val visibleTitles = if (showActivity) activity else results
        if (selected == null && visibleTitles.isNotEmpty()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(124.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(visibleTitles, key = { "${it.kind}-${it.tmdbId}" }) { title ->
                    HomeMediaPosterCard(api, title) {
                        if (!busy) selected = title
                    }
                }
            }
        } else if (selected == null && showActivity && !busy && error.isBlank()) {
            Text("Активных загрузок нет")
        }
    }
}


@Composable
private fun HomeMediaPosterCard(api: MediariumApi, title: MediariumTitle, onClick: () -> Unit) {
    val image by produceState<ImageBitmap?>(null, api, title.posterUrl) {
        value = null
        try {
            val bytes = api.poster(title.posterUrl)
            value = bytes?.let {
                withContext(Dispatchers.IO) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(it, 0, it.size, options)
                    if (options.outWidth !in 1..1024 || options.outHeight !in 1..1536) null
                    else BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Missing artwork never blocks the catalogue.
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Card(onClick = onClick, modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
            Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                val poster = image
                if (poster != null) {
                    Image(bitmap = poster, contentDescription = title.title, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Text(title.title, modifier = Modifier.padding(8.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Text(title.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text((if (title.year > 0) title.year.toString() + " · " else "") + homeMediaStatus(title), style = MaterialTheme.typography.bodySmall)
        title.displayPercent?.let { percent ->
            Box(Modifier.fillMaxWidth().height(5.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxWidth(percent / 100f).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            }
        }
    }
}

private fun homeMediaStatus(title: MediariumTitle): String {
    if (!title.inLibrary) return if (title.kind == "movie") "Фильм" else "Сериал"
    val state = when (title.status) {
        "missing" -> "Ожидает загрузки"
        "queued" -> "В очереди"
        "downloading" -> "Загружается"
        "importing" -> "Подготовка"
        "paused" -> "Приостановлено"
        "failed" -> "Ошибка загрузки"
        "stopped" -> "Остановлено"
        "conflict" -> "Требуется обработка"
        "available", "downloaded", "completed" -> "Загрузка завершена"
        "partial" -> "Частично загружено"
        else -> "Добавлено"
    }
    val progress = title.displayPercent?.let { " · ${it}%" }.orEmpty()
    val episodes = if (title.kind == "tv" && title.episodeCount != null && title.episodeCount > 0 && title.downloadedCount != null) {
        " · ${title.downloadedCount}/${title.episodeCount} серий"
    } else ""
    return state + progress + episodes
}
