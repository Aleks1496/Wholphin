package com.github.damontecres.wholphin.ui.discover

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.api.mediarium.MediariumCatalogGroup
import com.github.damontecres.wholphin.api.mediarium.MediariumGroupedCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Grouped catalogue results. Selecting a verified title opens its detail screen. */
@Composable
internal fun HomeMediaGroupedCatalogSummary(
    snapshot: MediariumGroupedCatalog,
    api: MediariumApi,
    modifier: Modifier = Modifier,
    onSelect: (MediariumCatalogGroup) -> Unit = {},
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Результаты каталога", style = MaterialTheme.typography.titleLarge)
        snapshot.summaryLines().forEach { line ->
            Text(line, style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(snapshot.titles, key = { "${it.kind}-${it.tmdbId}" }) { title ->
                // TV Card supplies both D-pad focus and a real click action.
                // Keep the entire row as one target so the poster and metadata
                // always open the same typed TMDB title.
                Card(
                    onClick = { onSelect(title) },
                    modifier = Modifier.fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("grouped_catalog_item_${title.kind}-${title.tmdbId}"),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GroupedCatalogPoster(api, title)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(title.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    "${if (title.kind == "movie") "Фильм" else "Сериал"} · ${title.year}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text("Раздач: ${title.releaseCount}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (title.sourceCounts.isNotEmpty()) {
                                val sources = title.sourceCounts.toSortedMap().entries.joinToString(" · ") {
                                    "${it.key}: ${it.value}"
                                }
                                Text(
                                    "Источники: $sources",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            title.overview?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupedCatalogPoster(api: MediariumApi, title: MediariumCatalogGroup) {
    val poster by produceState<ImageBitmap?>(null, api, title.posterPath) {
        value = null
        val url = title.posterUrl() ?: return@produceState
        try {
            val bytes = api.poster(url) ?: return@produceState
            value = withContext(Dispatchers.IO) {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                if (options.outWidth !in 1..1024 || options.outHeight !in 1..1536) null
                else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Missing artwork never blocks the read-only catalogue.
        }
    }
    Box(
        Modifier.width(72.dp).height(108.dp).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (poster != null) {
            Image(bitmap = poster!!, contentDescription = title.title, modifier = Modifier.width(72.dp).height(108.dp), contentScale = ContentScale.Crop)
        } else {
            Text("Постер\nнедоступен", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}
