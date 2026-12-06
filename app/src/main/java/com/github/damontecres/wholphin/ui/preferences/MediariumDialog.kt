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
import com.github.damontecres.wholphin.ui.components.BasicDialog
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.EditTextBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Temporary read-only diagnostics. The key stays in this dialog's memory,
 * is not persisted or sent to Seerr, and must belong to a read-only account.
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
                error = "Mediarium HTTP ${e.status}"
            } catch (_: Exception) {
                error = "Mediarium: connection or response error"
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
            Text("Mediarium — preview", style = MaterialTheme.typography.titleLarge)
            if (api == null) {
                Text("Server URL")
                EditTextBox(state = url, enabled = !busy)
                Text("Read-only API key")
                EditTextBox(state = key, enabled = !busy, isPassword = true)
                Button(
                    enabled = !busy && url.text.isNotBlank() && key.text.isNotBlank(),
                    onClick = {
                        run {
                            val candidate = MediariumApi(url.text.toString(), key.text.toString())
                            val version = candidate.version()
                            val user = candidate.me()
                            connection = "${version.version} · ${user.username}"
                            api = candidate
                        }
                    },
                ) { Text("Connect") }
            } else {
                Text(connection)
                Text("Search catalog")
                EditTextBox(state = query, enabled = !busy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && query.text.isNotBlank(), onClick = {
                        run {
                            lines = emptyList()
                            lines = api!!.search(query.text.toString()).take(12).map {
                                "${it.title} (${it.year}) · ${it.kind}" +
                                    if (it.inLibrary) " · in library" else ""
                            }.ifEmpty { listOf("No results") }
                        }
                    }) { Text("Search") }
                    Button(enabled = !busy, onClick = {
                        run {
                            lines = emptyList()
                            val requests = api!!.requests().requests.orEmpty()
                            val queue = api!!.queue()
                            lines = listOf("Requests: ${requests.size}", "Queue: ${queue.size}") +
                                requests.take(8).map { "${it.title}: ${it.status}" } +
                                queue.take(8).map { item ->
                                    "${item.title}: ${item.status}" +
                                        (item.displayPercent?.let { " · $it%" } ?: "")
                                }
                        }
                    }) { Text("Activity") }
                }
            }
            if (busy) Text("Loading…")
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            lines.forEach { Text(it) }
            Button(onClick = onDismissRequest) { Text("Close") }
        }
    }
}
