package com.github.damontecres.wholphin.ui.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.api.mediarium.MediariumConnectionStore
import com.github.damontecres.wholphin.ui.preferences.MediariumDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.ui.components.ErrorMessage
import com.github.damontecres.wholphin.ui.components.TabDetails
import com.github.damontecres.wholphin.ui.components.TabbedPage
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.nav.NavDrawerItem
import com.github.damontecres.wholphin.util.DiscoverRequestType

@Composable
fun DiscoverPage(
    preferences: UserPreferences,
    modifier: Modifier = Modifier,
) {
    val homeVm: HomeMediaCatalogViewModel = hiltViewModel()
    val current by homeVm.current.collectAsState()
    val active = current
    if (active == null) {
        ErrorMessage("Подключитесь к Jellyfin", null)
        return
    }
    key(active.server.id, active.user.id) {
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val store = remember(context, active.server.id, active.user.id) {
            MediariumConnectionStore(context, active.server.id, active.user.id)
        }
        var configured by remember { mutableStateOf<MediariumApi?>(null) }
        var showSetup by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(true) }
        var revision by remember { mutableStateOf(0) }
        LaunchedEffect(store, revision) {
            loading = true
            configured = null
            try {
                val saved = store.load()
                if (saved != null) {
                    val candidate = MediariumApi(saved.url, saved.apiKey)
                    if (candidate.me().role in setOf("member", "viewer")) configured = candidate
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { /* allow reconfiguration without sending Jellyfin credentials */ }
            finally { loading = false }
        }
        Column(modifier = modifier.fillMaxSize().padding(24.dp)) {
            Button(onClick = { showSetup = true }, enabled = !loading) { Text("Настроить Mediarium") }
            if (loading) Text("Проверка подключения…")
            else configured?.let { api ->
                key(api) { HomeMediaCatalogPage(api, Modifier.weight(1f)) }
            } ?: Text("Укажите адрес Mediarium и ключ обычного пользователя.")
        }
        if (showSetup) {
            MediariumDialog(active.server.id, active.user.id) {
                showSetup = false
                revision++
            }
        }
    }

}
