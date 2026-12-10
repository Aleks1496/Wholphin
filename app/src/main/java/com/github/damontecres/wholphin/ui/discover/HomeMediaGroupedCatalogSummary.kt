package com.github.damontecres.wholphin.ui.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.mediarium.MediariumGroupedCatalog

/** Read-only catalogue preview. It deliberately exposes no file actions. */
@Composable
internal fun HomeMediaGroupedCatalogSummary(
    snapshot: MediariumGroupedCatalog,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Результаты каталога", style = MaterialTheme.typography.titleLarge)
        snapshot.summaryLines().forEach { line ->
            Text(line, style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(snapshot.titles, key = { "${it.kind}-${it.tmdbId}" }) { title ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text(title.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "${if (title.kind == "movie") "Фильм" else "Сериал"} · ${title.year}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text("Раздач: ${title.releaseCount}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
