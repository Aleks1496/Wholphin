package com.github.damontecres.wholphin.ui.discover

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.homemedia.CoreCatalogue
import com.github.damontecres.wholphin.api.homemedia.CoreCatalogueGroup
import com.github.damontecres.wholphin.api.homemedia.CorePlaybackFile
import com.github.damontecres.wholphin.api.homemedia.CoreRelease
import com.github.damontecres.wholphin.api.homemedia.HomeMediaApi
import com.github.damontecres.wholphin.api.homemedia.HomeMediaHttpException
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.EditTextBox
import com.github.damontecres.wholphin.ui.tryRequestFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Experimental screen; the production navigation and legacy catalogue stay unchanged. */
@Composable
fun CoreCataloguePage(
    api: HomeMediaApi,
    onWatch: (CoreRelease) -> Unit,
    modifier: Modifier = Modifier,
    onSave: ((CoreRelease) -> Unit)? = null,
) {
    key(api) {
        CoreCatalogueSession(api, onWatch, modifier, onSave)
    }
}

@Composable
private fun CoreCatalogueSession(
    api: HomeMediaApi,
    onWatch: (CoreRelease) -> Unit,
    modifier: Modifier,
    onSave: ((CoreRelease) -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val query = rememberTextFieldState()
    val searchFocus = remember { FocusRequester() }
    val resultFocus = remember { FocusRequester() }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<CoreCatalogue?>(null) }
    var startedAt by remember { mutableStateOf(0L) }
    var group by remember { mutableStateOf<CoreCatalogueGroup?>(null) }
    var unresolved by remember { mutableStateOf(false) }
    var release by remember { mutableStateOf<CoreRelease?>(null) }

    fun search() {
        if (busy) return
        val title = query.text.toString().trim()
        if (title.isEmpty() || title.toByteArray(Charsets.UTF_8).size > 400 || title.any { it.code < 32 }) {
            error = "Введите название фильма или сериала."
            return
        }
        busy = true
        error = ""
        result = null
        group = null
        unresolved = false
        release = null
        startedAt = SystemClock.elapsedRealtime()
        searchJob = scope.launch {
            try {
                result = api.search(title)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HomeMediaHttpException) {
                error = when (e.status) {
                    401, 403 -> "Необходимо повторно войти в профиль."
                    429 -> "Поиск занят. Попробуйте ещё раз."
                    else -> "Каталог временно недоступен."
                }
            } catch (_: Exception) {
                error = "Не удалось выполнить поиск."
            } finally {
                busy = false
            }
        }
    }

    fun back() {
        when {
            busy -> searchJob?.cancel()
            release != null -> release = null
            group != null || unresolved -> {
                group = null
                unresolved = false
            }
            else -> result = null
        }
    }

    BackHandler(busy || release != null || group != null || unresolved || result != null) { back() }
    LaunchedEffect(Unit) { searchFocus.tryRequestFocus() }
    LaunchedEffect(result, group, unresolved, release) {
        if (result != null) resultFocus.tryRequestFocus()
    }

    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Поиск фильмов и сериалов", style = MaterialTheme.typography.headlineSmall)
        EditTextBox(state = query, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("core_catalog_query"))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(modifier = Modifier.focusRequester(searchFocus), enabled = !busy, onClick = { search() }) {
                Text("Найти")
            }
            if (busy || result != null) {
                Button(onClick = { back() }) { Text(if (busy) "Отменить" else "Назад") }
            }
        }
        if (busy) Text("Поиск по источникам…")
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)

        val snapshot = result
        val selected = release
        if (snapshot != null && selected != null) {
            Text(selected.title, style = MaterialTheme.typography.titleLarge, maxLines = 4)
            Text(releaseSummary(selected))
            fun dispatch(action: (CoreRelease) -> Unit) {
                if (coreReferenceExpired(startedAt, SystemClock.elapsedRealtime(), snapshot.referenceTtlSeconds)) {
                    release = null
                    group = null
                    unresolved = false
                    result = null
                    error = "Срок действия раздачи истёк. Повторите поиск."
                } else {
                    action(selected)
                }
            }
            Button(modifier = Modifier.focusRequester(resultFocus), onClick = { dispatch(onWatch) }) {
                Text("Смотреть онлайн")
            }
            Button(enabled = onSave != null, onClick = { onSave?.let { dispatch(it) } }) {
                Text("Сохранить для последующего просмотра")
            }
            if (onSave == null) Text("Сохранение пока недоступно.")
        } else if (snapshot != null && (group != null || unresolved)) {
            Text(group?.identity?.title ?: "Без точного совпадения", style = MaterialTheme.typography.titleLarge)
            val releases = group?.releases ?: snapshot.unresolved.map { it.release }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(releases.size) { index ->
                    val item = releases[index]
                    Button(
                        modifier = Modifier.fillMaxWidth().testTag("core_release_$index").then(if (index == 0) Modifier.focusRequester(resultFocus) else Modifier),
                        contentHeight = 76.dp,
                        onClick = { release = item },
                    ) {
                        Column {
                            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(releaseSummary(item))
                        }
                    }
                }
            }
        } else if (snapshot != null) {
            if (snapshot.metadataStatus == "unavailable") Text("Метаданные временно недоступны. Раздачи показаны отдельно.")
            Text("Источники: " + snapshot.sources.joinToString(" · ") { "${it.sourceId}: ${it.count} (${it.status})" }, maxLines = 2)
            if (snapshot.groups.isEmpty() && snapshot.unresolved.isEmpty()) {
                Text("В полученных ответах раздач нет. Проверьте состояние источников.")
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(snapshot.groups.size) { index ->
                    val item = snapshot.groups[index]
                    Button(
                        modifier = Modifier.fillMaxWidth().testTag("core_group_$index").then(if (index == 0) Modifier.focusRequester(resultFocus) else Modifier),
                        onClick = { group = item },
                    ) {
                        Text("${item.identity.title} (${item.identity.year}) · ${item.releases.size} раздач")
                    }
                }
                if (snapshot.unresolved.isNotEmpty()) {
                    item {
                        Button(
                            modifier = Modifier.fillMaxWidth().then(if (snapshot.groups.isEmpty()) Modifier.focusRequester(resultFocus) else Modifier),
                            onClick = { unresolved = true },
                        ) { Text("Без точного совпадения: ${snapshot.unresolved.size}") }
                    }
                }
            }
        }
    }
}

/** No automatic episode inference: the server supplies the exact playable file list. */
@Composable
fun CoreFilePicker(
    files: List<CorePlaybackFile>,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(files) { if (files.isNotEmpty()) focus.tryRequestFocus() }
    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Выберите фильм или серию", style = MaterialTheme.typography.headlineSmall)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(files, key = { it.id }) { file ->
                Button(
                    modifier = Modifier.fillMaxWidth().testTag("core_file_${file.id}").then(if (file.id == files.firstOrNull()?.id) Modifier.focusRequester(focus) else Modifier),
                    contentHeight = 76.dp,
                    onClick = { onSelected(file.id) },
                ) { Text("${file.name} · ${formatCoreBytes(file.sizeBytes)}", maxLines = 3) }
            }
        }
    }
}

internal fun coreReferenceExpired(startedAt: Long, now: Long, ttlSeconds: Int): Boolean =
    ttlSeconds <= 0 || now < startedAt || now - startedAt >= ttlSeconds.toLong() * 1000

private fun releaseSummary(item: CoreRelease): String =
    "${item.sourceName} · ${formatCoreBytes(item.sizeBytes)} · Сиды: ${item.seeders?.toString() ?: "неизвестно"}"

private fun formatCoreBytes(bytes: Long): String =
    if (bytes <= 0) "размер неизвестен"
    else if (bytes >= 1_000_000_000) "%.1f ГБ".format(java.util.Locale.ROOT, bytes / 1_000_000_000.0)
    else "%.1f МБ".format(java.util.Locale.ROOT, bytes / 1_000_000.0)
