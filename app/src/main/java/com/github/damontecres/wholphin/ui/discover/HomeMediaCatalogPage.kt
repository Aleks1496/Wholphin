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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import com.github.damontecres.wholphin.api.mediarium.MediariumGroupedCatalog
import com.github.damontecres.wholphin.api.mediarium.MediariumHttpException
import com.github.damontecres.wholphin.api.mediarium.MediariumTitle
import com.github.damontecres.wholphin.api.mediarium.withPreviousArtwork
import com.github.damontecres.wholphin.api.mediarium.tmdbPosterFilename
import com.github.damontecres.wholphin.api.mediarium.isUpcomingMovie
import com.github.damontecres.wholphin.api.mediarium.premiereLabel
import com.github.damontecres.wholphin.api.mediarium.swarmLabel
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
fun HomeMediaCatalogPage(
    api: MediariumApi,
    modifier: Modifier = Modifier,
) {
    // All remembered state and running effects belong to this API session.
    // Replacing the session disposes the previous search and detail screen.
    key(api) {
        HomeMediaCatalogSession(api, modifier)
    }
}

@Composable
private fun HomeMediaCatalogSession(api: MediariumApi, modifier: Modifier) {
    val query = rememberTextFieldState()
    val scope = rememberCoroutineScope()
    val queryFocus = remember { FocusRequester() }
    val downloadsFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var groupedSnapshot by remember { mutableStateOf<MediariumGroupedCatalog?>(null) }
    var activity by remember { mutableStateOf(emptyList<MediariumTitle>()) }
    var showActivity by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<MediariumTitle?>(null) }
    var picking by remember { mutableStateOf<MediariumTitle?>(null) }

    fun run(operation: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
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

    // The grouped catalogue is the single supported search path. It returns verified
    // title identities and availability metadata in one request.
    fun searchCatalogue() {
        if (busy) return
        val submittedQuery = query.text.toString().trim()
        if (submittedQuery.isEmpty() || submittedQuery.length > 200 || submittedQuery.any { it.code < 32 }) {
            error = if (submittedQuery.isEmpty()) "Введите название фильма или сериала." else "Введите название длиной до 200 символов."
            queryFocus.tryRequestFocus()
            return
        }
        run("search") {
            selected = null
            showActivity = false
            groupedSnapshot = null
            groupedSnapshot = api.groupedCatalog(submittedQuery)
        }
    }

    suspend fun refreshActivity() {
        // Keep catalogue artwork when the library/queue refresh has sparse metadata.
        val known = (activity + listOfNotNull(selected, picking))
            .groupBy { it.kind to it.tmdbId }
            .mapValues { (_, entries) -> entries.reduce { old, newer -> newer.withPreviousArtwork(old) } }
        val tracked = api.library().map {
            val current = it.asTitle()
            current.withPreviousArtwork(known[current.kind to current.tmdbId])
        }
        activity = tracked.filter { it.status !in setOf("available", "downloaded", "completed") }
        selected?.let { old ->
            tracked.firstOrNull { it.kind == old.kind && it.tmdbId == old.tmdbId }?.let { updated ->
                selected = updated
            }
        }
    }

    // Poll only the visible download screen or the detail of a tracked title.
    // Keep the last successful snapshot if the service is momentarily unavailable.
    LaunchedEffect(showActivity, selected?.kind, selected?.tmdbId, selected?.inLibrary, picking) {
        while (picking == null && (showActivity || selected?.inLibrary == true)) {
            if (!busy) {
                try { refreshActivity() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { Timber.w("Home catalog refresh: %s", e.javaClass.simpleName) }
            }
            delay(if (activity.any { it.status in setOf("downloading", "importing") }) 5_000L else 30_000L)
        }
    }

    // The grouped catalogue provides a year, not the exact release date.
    // Key the result to the selected movie; never reuse another title's date.
    val movieId = selected?.takeIf { it.kind == "movie" }?.tmdbId
    var premiereChecked by remember(movieId) { mutableStateOf(false) }
    var premiereUnavailable by remember(movieId) { mutableStateOf(false) }
    var premiereTitle by remember(movieId) { mutableStateOf<MediariumTitle?>(null) }
    LaunchedEffect(api, movieId) {
        val movie = selected?.takeIf { it.kind == "movie" } ?: return@LaunchedEffect
        premiereChecked = false
        premiereUnavailable = false
        try {
            premiereTitle = api.moviePremiere(movie)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w("Home catalog premiere metadata %s", e.javaClass.simpleName)
            premiereUnavailable = true
        } finally {
            premiereChecked = true
        }
    }

    BackHandler(enabled = selected != null && picking == null) { selected = null }
    LaunchedEffect(Unit) { downloadsFocus.tryRequestFocus() }
    LaunchedEffect(selected?.kind, selected?.tmdbId, picking, premiereChecked) {
        if (selected != null && picking == null) confirmFocus.tryRequestFocus()
    }

    picking?.let { title ->
        MediariumReleasePicker(api, title, modifier = modifier, onClose = { picking = null }, onQueued = {
            picking = null
            selected = null
            showActivity = true
            run("activity") { refreshActivity() }
        })
        return
    }

    Column(modifier = modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Поиск фильмов и сериалов", style = MaterialTheme.typography.headlineSmall)
        EditTextBox(state = query, modifier = Modifier.focusRequester(queryFocus).testTag("home_catalog_query"), enabled = !busy)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(enabled = !busy, onClick = { searchCatalogue() }) { Text("Найти") }
            Button(modifier = Modifier.focusRequester(downloadsFocus), enabled = !busy, onClick = {
                run("activity") {
                    selected = null
                    showActivity = true
                    refreshActivity()
                }
            }) { Text("Загрузки") }
        }
        selected?.let { original ->
            val title = if (original.kind == "movie") original.copy(
                releaseDate = premiereTitle?.takeIf { it.tmdbId == original.tmdbId }?.releaseDate ?: original.releaseDate,
            ) else original
            val checkingPremiere = title.kind == "movie" && !premiereChecked
            val upcoming = title.isUpcomingMovie()
            val canChoose = !checkingPremiere && !upcoming &&
                (!title.inLibrary || title.kind == "tv" || title.status in setOf("missing", "failed", "stopped"))
            Text(title.title, style = MaterialTheme.typography.headlineSmall)
            if (title.year > 0) Text(title.year.toString())
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Box(Modifier.width(156.dp)) { HomeMediaPosterCard(api, title, showDiagnostics = false) {} }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(homeMediaStatus(title), style = MaterialTheme.typography.titleMedium)
                    title.swarmLabel()?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    title.downloadReason?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    title.premiereLabel()?.let { Text("Премьера: $it") }
                    if (checkingPremiere) Text("Проверяем дату премьеры…")
                    else if (title.kind == "movie" && title.premiereLabel() == null) Text(if (premiereUnavailable) "Не удалось уточнить дату премьеры" else "Дата премьеры неизвестна")
            title.overview?.takeIf { it.isNotBlank() }?.let {
                Text(it, maxLines = if (title.downloadReason != null || title.swarmLabel() != null) 4 else 7, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (canChoose) {
                    Button(modifier = Modifier.focusRequester(confirmFocus), enabled = !busy, onClick = {
                        picking = title
                    }) { Text("Выбрать раздачу") }
                }
                Button(modifier = if (!canChoose) Modifier.focusRequester(confirmFocus) else Modifier, enabled = !busy, onClick = { selected = null }) { Text("Назад") }
            }
                }
            }
        }
        if (busy) Text("Загрузка…")
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        val visibleTitles = if (showActivity) activity else emptyList()
        val grouped = groupedSnapshot
        if (!showActivity && selected == null && !busy && error.isBlank() && grouped != null) {
            HomeMediaGroupedCatalogSummary(
                grouped,
                api,
                Modifier.weight(1f).fillMaxWidth(),
            ) { group ->
                // The grouped API returns only verified movie/series identities here.
                // Preserve the exact typed TMDB ID when opening the detail screen.
                group.tmdbId?.takeIf { it > 0 }?.let { tmdbId ->
                    val candidate = MediariumTitle(
                        kind = group.kind,
                        tmdbId = tmdbId,
                        title = group.title,
                        year = group.year ?: 0,
                        posterUrl = group.posterUrl(),
                        overview = group.overview,
                    )
                    run("details") {
                        // Grouped availability does not carry library state.
                        // Check the typed identity before offering download actions.
                        val tracked = api.library().firstOrNull {
                            it.kind == candidate.kind && it.tmdbId == candidate.tmdbId
                        }
                        selected = tracked?.asTitle()?.withPreviousArtwork(candidate) ?: candidate
                    }
                }
            }
        } else if (selected == null && visibleTitles.isNotEmpty()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(148.dp),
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
private fun HomeMediaPosterCard(api: MediariumApi, title: MediariumTitle, showDiagnostics: Boolean = true, onClick: () -> Unit) {
    val image by produceState<ImageBitmap?>(null, api, title.kind, title.tmdbId, tmdbPosterFilename(title.posterUrl)) {
        value = null
        try {
            val bytes = api.posterForTitle(title)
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
        if (showDiagnostics) {
            title.swarmLabel()?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            title.downloadReason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        title.displayPercent?.let { percent ->
            Box(Modifier.fillMaxWidth().height(5.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxWidth(percent / 100f).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            }
        }
    }
}

private fun homeMediaStatus(title: MediariumTitle): String {
    if (title.isUpcomingMovie()) return "Фильм ещё не вышел"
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
