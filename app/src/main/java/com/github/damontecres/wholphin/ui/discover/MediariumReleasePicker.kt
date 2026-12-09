package com.github.damontecres.wholphin.ui.discover

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import com.github.damontecres.wholphin.ui.tryRequestFocus
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.api.mediarium.MediariumEpisodeChoice
import com.github.damontecres.wholphin.api.mediarium.MediariumHttpException
import com.github.damontecres.wholphin.api.mediarium.MediariumRelease
import com.github.damontecres.wholphin.api.mediarium.MediariumReleaseSearch
import com.github.damontecres.wholphin.api.mediarium.MediariumSearchedIndexer
import com.github.damontecres.wholphin.api.mediarium.MediariumTitle
import com.github.damontecres.wholphin.api.mediarium.isUpcomingMovie
import com.github.damontecres.wholphin.api.mediarium.premiereLabel
import com.github.damontecres.wholphin.ui.components.Button
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun MediariumReleasePicker(
    api: MediariumApi,
    title: MediariumTitle,
    onClose: () -> Unit,
    onQueued: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var libraryId by remember { mutableStateOf<Long?>(null) }
    var episodes by remember { mutableStateOf(emptyList<MediariumEpisodeChoice>()) }
    var season by remember { mutableStateOf<Int?>(null) }
    var episode by remember { mutableStateOf<Int?>(null) }
    var rows by remember { mutableStateOf<List<MediariumRelease>?>(null) }
    var searchInfo by remember { mutableStateOf<MediariumReleaseSearch?>(null) }
    var manualSearch by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<MediariumRelease?>(null) }
    var busy by remember { mutableStateOf(true) }
    var uncertain by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val backFocus = remember { FocusRequester() }

    fun errorText(e: Exception): String = when {
        e is MediariumHttpException && e.status in setOf(401, 403) ->
            "Нет разрешения на выбор раздачи либо результат устарел. Проверьте права пользователя."
        e is MediariumHttpException && e.status == 409 -> "Загрузка уже существует. Проверьте раздел загрузок."
        else -> "Не удалось получить ответ сервера."
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = errorText(e) }
            finally { busy = false }
        }
    }

    LaunchedEffect(api, title.kind, title.tmdbId) {
        try {
            // Defensive guard: a future movie must never be registered or
            // searched even if this destination is opened directly.
            if (title.isUpcomingMovie()) {
                message = "Фильм ещё не вышел. Премьера: " + title.premiereLabel()
                return@LaunchedEffect
            }
            val prepared = api.prepareTitle(title)
            if (prepared.requested) {
                message = "Заявка требует одобрения администратора."
            } else if (prepared.status in setOf("queued", "downloading", "importing", "paused", "downloaded", "available", "completed") && title.kind == "movie") {
                message = "Фильм уже загружен или находится в очереди."
            } else {
                val id = requireNotNull(prepared.id)
                libraryId = id
                if (title.kind == "movie") {
                    val result = api.releases(title.kind, id)
                    searchInfo = result
                    rows = result.results

                    // Some trackers return the correct film under a different release year
                    // (for example, international vs. local release year). If strict
                    // matching rejects every candidate, retry by the exact displayed title.
                    // This is still read-only: the user must explicitly choose a release.
                    if (result.results.isEmpty() && (result.ignored ?: 0) > 0) {
                        try {
                            val fallback = api.releases("movie", id, query = title.title)
                            if (fallback.results.isNotEmpty()) {
                                rows = fallback.results
                                manualSearch = true
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Keep the strict-search diagnostics and the manual-search button.
                        }
                    }
                } else episodes = api.seasons(id)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message = errorText(e) }
        finally { busy = false }
    }

    BackHandler {
        if (!busy) {
            when {
                selected != null -> selected = null
                rows != null && title.kind == "tv" && !uncertain -> { rows = null; episode = null }
                season != null && rows == null -> season = null
                else -> onClose()
            }
        }
    }

    // Keep the drawer's measured insets; this is a destination, not a full-screen overlay.
    LaunchedEffect(busy, selected, uncertain) {
        if (!busy) {
            // Let the new branch finish layout before requesting its focus.
            withFrameNanos { }
            backFocus.tryRequestFocus()
        }
    }

    Column(
        modifier = modifier.fillMaxSize().clipToBounds()
            .background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title.title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val confirming = selected != null && !uncertain
            // Reuse the already visible, focused back action when confirming.
            // It is never displaced by the long release details.
            Button(
                modifier = Modifier.focusRequester(backFocus).testTag("release_picker_back_or_cancel"),
                enabled = !busy,
                onClick = { if (confirming) selected = null else onClose() },
            ) { Text(if (confirming) "Отмена" else "Назад") }
            Text(
                if (confirming) "Подтверждение" else "Выбор раздачи",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (confirming) {
                val release = requireNotNull(selected)
                Button(enabled = !busy, onClick = {
                    run {
                        try {
                            api.grab(title.kind, requireNotNull(libraryId), release, season, episode)
                            onQueued()
                        } catch (e: CancellationException) { throw e }
                        catch (e: MediariumHttpException) {
                            if (e.status == 409 || e.status >= 500) uncertain = true
                            throw e
                        } catch (e: Exception) { uncertain = true; throw e }
                    }
                }) { Text("Скачать") }
            } else if (title.kind == "tv" && season != null && !uncertain) {
                Button(enabled = !busy, onClick = {
                    season = null; episode = null; rows = null; searchInfo = null; selected = null
                }) { Text("Сезоны") }
            }
        }
        if (busy) Text("Загрузка данных…")
        if (message.isNotBlank()) Text(message, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (manualSearch) {
            Text(
                "Поиск по названию без строгой проверки года. Проверьте релиз.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (uncertain) {
            Text("Результат отправки неизвестен. Проверьте загрузки перед повторным выбором.")
            Button(enabled = !busy, onClick = onQueued) { Text("Открыть загрузки") }
        } else if (selected != null) {
            val release = requireNotNull(selected)
            Text("Скачать выбранную раздачу? Файлы не заменяются.", style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(release.title, style = MaterialTheme.typography.titleMedium)
                Text(releaseDescription(release))
                if (release.blocklisted || release.belowMinSeeders || !release.rejections.isNullOrEmpty())
                    Text("Сервер отметил ограничения: " + release.rejections.orEmpty().joinToString("; "), color = MaterialTheme.colorScheme.error)
            }
        } else if (rows != null) {
            val found = rows.orEmpty()
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Найдено: ${found.size}", style = MaterialTheme.typography.titleMedium)
                Button(enabled = !busy && libraryId != null, onClick = {
                    run {
                        val result = api.releases(
                            title.kind,
                            requireNotNull(libraryId),
                            season,
                            episode,
                            query = if (manualSearch) title.title else null,
                        )
                        searchInfo = result
                        rows = result.results
                    }
                }) { Text("Обновить список") }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (found.isEmpty() && !busy) {
                    item {
                        Text(if (manualSearch) "По этому запросу раздач не найдено." else "Подходящих раздач не найдено.")
                    }
                    val diagnostics = searchInfo
                    if (!manualSearch && title.kind == "movie" && diagnostics != null && (diagnostics.ignored ?: 0) > 0) {
                        item {
                            Text("Сервер отклонил ${diagnostics.ignored ?: 0} результатов при проверке названия и года.")
                        }
                        item {
                            Button(enabled = !busy && libraryId != null, onClick = {
                                run {
                                    val result = api.releases("movie", requireNotNull(libraryId), query = title.title)
                                    searchInfo = result
                                    rows = result.results
                                    manualSearch = true
                                }
                            }) { Text("Ручной поиск по названию") }
                        }
                        items(diagnostics.searched) { source ->
                            Text("${source.name}: ${sourceResultText(source)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                itemsIndexed(found, key = { _, release -> release.downloadUrl }) { index, release ->
                    ReleasePickerRow(
                        release,
                        enabled = !busy,
                        onClick = { selected = release },
                        modifier = Modifier.testTag("release_picker_row_$index"),
                    )
                }
            }
        } else if (title.kind == "tv" && libraryId != null) {
            if (season == null) {
                Text("Выберите сезон")
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(episodes.map { it.season }.distinct()) { number ->
                        Button(enabled = !busy, onClick = { season = number }) { Text("Сезон $number") }
                    }
                }
            } else {
                Text("Сезон $season")
                Button(enabled = !busy, onClick = {
                    episode = null
                    run {
                        val result = api.releases("tv", requireNotNull(libraryId), season)
                        searchInfo = result
                        rows = result.results
                    }
                }) { Text("Раздачи всего сезона") }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(episodes.filter { it.season == season && it.status != "downloaded" }, key = { it.episode }) { ep ->
                        Button(enabled = !busy, onClick = {
                            episode = ep.episode
                            run {
                                val result = api.releases("tv", requireNotNull(libraryId), season, ep.episode)
                                searchInfo = result
                                rows = result.results
                            }
                        }) { Text("Серия ${ep.episode} · ${ep.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReleasePickerRow(release: MediariumRelease, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // A clickable surface measures its actual content instead of the shared
    // Button's single-line height. Disable scaling to avoid overlapping rows.
    Surface(
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                release.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                releaseSummary(release),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val note = when {
                release.blocklisted || release.belowMinSeeders || !release.rejections.isNullOrEmpty() -> "Есть ограничения"
                release.best -> "Рекомендуется сервером"
                else -> null
            }
            if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun sourceResultText(source: MediariumSearchedIndexer): String {
    val rawCount = source.queries.maxOfOrNull { it.count } ?: 0
    return when {
        source.status == "failed" -> source.reason ?: "Источник не ответил"
        source.status == "skipped" -> source.reason ?: "Источник пропущен"
        rawCount > 0 && source.count == 0 -> "${rawCount} результатов не прошло сопоставление"
        source.count > 0 -> "${source.count} подходящих раздач"
        else -> "Ничего не найдено"
    }
}

internal fun releaseSummary(release: MediariumRelease): String {
    val bytes = release.sizeBytes
    val size = when {
        bytes == null || bytes <= 0 -> "Размер неизвестен"
        bytes >= 1024L * 1024 * 1024 -> String.format(Locale.getDefault(), "%.2f ГиБ", bytes / 1073741824.0)
        else -> String.format(Locale.getDefault(), "%.0f МиБ", bytes / 1048576.0)
    }
    return listOfNotNull(size, "Сиды: ${release.seeders?.takeIf { it >= 0 } ?: "—"}",
        release.resolution, release.indexerName.takeIf { it.isNotBlank() })
        .filter { it.isNotBlank() }.joinToString(" · ")
}

private fun releaseDescription(release: MediariumRelease): String =
    listOfNotNull(releaseSummary(release), release.source, release.codec, release.language)
        .filter { it.isNotBlank() }.joinToString(" · ")
