package com.github.damontecres.wholphin.ui.discover

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.produceState
import com.github.damontecres.wholphin.api.homemedia.CoreIdentity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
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

/** TV catalogue and torrent selection share a D-pad navigable grid. */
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

    var groupIndex by remember { mutableStateOf(0) }
    var releaseIndex by remember { mutableStateOf(0) }

    fun search() {
        if (busy) return
        val title = query.text.toString().trim()
        if (title.isEmpty() || title.toByteArray(Charsets.UTF_8).size > 400 || title.any { it.code < 32 }) {
            error = "Введите название фильма или сериала."
            return
        }
        groupIndex = 0
        releaseIndex = 0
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
    LaunchedEffect(result, group, unresolved, release) {
        if (release != null) resultFocus.tryRequestFocus()
        else if (result == null && !busy) searchFocus.tryRequestFocus()
    }

    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (result == null) Text("Поиск фильмов и сериалов", style = MaterialTheme.typography.headlineSmall)
        if (result == null) EditTextBox(state = query, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("core_catalog_query"))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(modifier = Modifier.focusRequester(searchFocus), enabled = !busy, onClick = { if (result == null) search() else { release = null; group = null; unresolved = false; result = null } }) {
                Text(if (result == null) "Найти" else "Новый поиск")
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
            Text(group?.identity?.title ?: "Без точного совпадения", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val releases = group?.releases ?: snapshot.unresolved.map { it.release }
            key(group, unresolved) {
                val state = rememberLazyGridState(initialFirstVisibleItemIndex = releaseIndex)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(292.dp), state = state,
                    modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(releases.size) { index ->
                        val item = releases[index]
                        ResultCard(
                            api = api, identity = group?.identity,
                            label = listOfNotNull(coreQuality(item.title), item.sourceName).joinToString("  ·  "),
                            title = item.title,
                            footer = "${formatCoreBytes(item.sizeBytes)}  ·  Сиды: ${item.seeders ?: "—"}",
                            tag = "core_release_$index",
                            restore = index == releaseIndex,
                            onClick = { releaseIndex = index; release = item },
                        )
                    }
                }
            }
        } else if (snapshot != null) {
            if (snapshot.metadataStatus == "unavailable") Text("Метаданные временно недоступны. Раздачи показаны отдельно.")
            Text("Источники: " + snapshot.sources.joinToString(" · ") { "${it.sourceId}: ${it.count} (${it.status})" },
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (snapshot.groups.isEmpty() && snapshot.unresolved.isEmpty()) {
                Text("В полученных ответах раздач нет. Проверьте состояние источников.")
            }
            val state = rememberLazyGridState(initialFirstVisibleItemIndex = groupIndex)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(292.dp), state = state,
                modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(snapshot.groups.size) { index ->
                    val item = snapshot.groups[index]
                    val kind = when (item.identity.kind) {
                        "tv", "series" -> "Сериал"
                        "movie", "film" -> "Фильм"
                        else -> "Каталог"
                    }
                    ResultCard(
                        api = api, identity = item.identity,
                        label = if (item.identity.year > 0) "$kind  ·  ${item.identity.year}" else kind,
                        title = item.identity.title,
                        footer = coreReleaseCount(item.releases.size),
                        tag = "core_group_$index",
                        restore = index == groupIndex,
                        onClick = { groupIndex = index; releaseIndex = 0; group = item },
                    )
                }
                if (snapshot.unresolved.isNotEmpty()) {
                    item {
                        ResultCard(
                            api = api, identity = null,
                            label = "Другие результаты",
                            title = "Без точного совпадения",
                            footer = coreReleaseCount(snapshot.unresolved.size),
                            tag = "core_unresolved",
                            restore = groupIndex == snapshot.groups.size,
                            onClick = { groupIndex = snapshot.groups.size; releaseIndex = 0; unresolved = true },
                        )
                    }
                }
            }
        }
    }
}

private val resolutionPattern = Regex("""(?i)(?<![\p{L}\d])(2160|1080|720|576|480)([pi])?(?![\p{L}\d])|(?<![\p{L}\d])(4k|uhd)(?![\p{L}\d])""")

internal fun coreQuality(title: String): String? {
    val hit = resolutionPattern.find(title) ?: return null
    val height = hit.groupValues[1]
    if (height.isEmpty() || height == "2160") return "4K"
    return height + hit.groupValues[2].lowercase()
}

internal fun coreReleaseCount(count: Int): String {
    val word = when {
        count % 100 in 11..14 -> "раздач"
        count % 10 == 1 -> "раздача"
        count % 10 in 2..4 -> "раздачи"
        else -> "раздач"
    }
    return "$count $word"
}

@Composable
internal fun ResultCard(
    api: HomeMediaApi,
    identity: CoreIdentity?,
    modifier: Modifier = Modifier,
    label: String,
    title: String,
    footer: String,
    tag: String,
    restore: Boolean,
    onClick: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val accent = if (focused) colors.primaryContainer else colors.surfaceVariant
    val ink = if (focused) colors.onPrimaryContainer else colors.onSurface
    val shape = RoundedCornerShape(14.dp)
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().testTag(tag).focusRequester(focus)
            .onFocusChanged { focused = it.isFocused }
            .border(2.dp, if (focused) colors.primary else colors.onSurface.copy(alpha = 0.20f), shape),
        shape = CardDefaults.shape(shape = shape),
        scale = CardDefaults.scale(focusedScale = 1.025f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(146.dp)
                .background(Brush.linearGradient(listOf(accent, if (focused) accent else colors.surface)))
        ) {
            if (identity != null) {
                val poster by produceState<android.graphics.Bitmap?>(null, api, identity) {
                    value = null
                    try { value = api.poster(identity) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Text remains usable offline. */ }
                }
                poster?.let { bitmap ->
                    Image(bitmap.asImageBitmap(), null, Modifier.width(96.dp).fillMaxHeight(), contentScale = ContentScale.Crop)
                }
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight().padding(10.dp),
                verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = ink, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, color = ink, style = MaterialTheme.typography.titleMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(footer, color = ink.copy(alpha = 0.86f), style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    }
    if (restore) LaunchedEffect(tag) { focus.tryRequestFocus() }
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
