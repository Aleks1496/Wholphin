package com.github.damontecres.wholphin.ui.main

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.homemedia.HomeMediaApi
import com.github.damontecres.wholphin.api.homemedia.RecentVideo
import kotlinx.coroutines.CancellationException

private val episode = Regex("""(?i)S\d{1,3}E\d{1,4}""")
private val technical = Regex("""(?i)[ ._\-(\[]+(?:19\d\d|20\d\d|2160p|1080[pi]|720p|S\d+E\d+)\b""")

internal fun historyLabel(name: String): String {
    val stem = name.substringAfterLast('/').substringBeforeLast('.')
    return technical.split(stem, limit = 2).first().replace('.', ' ').replace('_', ' ').trim().ifBlank { stem }
}

@Composable
internal fun HistoryPoster(api: HomeMediaApi, record: RecentVideo, modifier: Modifier, onClick: () -> Unit) {
    val title = record.catalogue?.title?.takeIf { it.isNotBlank() } ?: historyLabel(record.fileName)
    val part = episode.find(record.fileName)?.value?.uppercase()
    val seconds = record.positionMs / 1000
    val time = "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    val fraction = (record.positionMs.toFloat() / record.durationMs.coerceAtLeast(1)).coerceIn(0f,1f)
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    key(api, record.key) {
        val poster by produceState<android.graphics.Bitmap?>(null) {
            try { value = api.historyPoster(record) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* A missing poster never disables playback. */ }
        }
        Card(
            onClick = onClick,
            shape = CardDefaults.shape(shape = shape),
            scale = CardDefaults.scale(focusedScale = 1.04f),
            modifier = modifier.testTag("history_poster").onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = listOfNotNull(title, part, "Продолжить с $time").joinToString(", ") }
                .border(2.dp, if (focused) Color.White else Color.Transparent, shape),
        ) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF40475E), Color(0xFF141928))))) {
                val bitmap = poster
                if (bitmap != null) {
                    Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Text(title, modifier = Modifier.align(Alignment.Center).padding(10.dp), color = Color.White,
                        style = MaterialTheme.typography.titleMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                if (part != null) Text(part, color = Color.White, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(5.dp)).padding(4.dp))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    if (focused) Text(time, color = Color.White, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.72f)).padding(6.dp))
                    Box(Modifier.fillMaxWidth().height(5.dp).background(Color.Black.copy(alpha = 0.65f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(colors.primary))
                    }
                }
            }
        }
    }
}
