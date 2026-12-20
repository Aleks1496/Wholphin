package com.github.damontecres.wholphin.ui.discover

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import com.github.damontecres.wholphin.api.homemedia.HomeMediaApi
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.api.mediarium.MediariumHttpException
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.services.createCoreExoPlayer
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.ErrorMessage
import kotlinx.coroutines.CancellationException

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

    val session = active.user.accessToken.orEmpty()
    val coreApi = remember(active.server.url, session) {
        HomeMediaApi.fromJellyfinSession(active.server.url, session)
    }
    // Use the same saved Jellyfin session; the fixed home HTTP profile
    // derives its Core endpoint without a second login or settings.
    if (coreApi != null) {
        key(active.server.id, active.user.id, coreApi) {
            CoreCandidateEntry(coreApi, preferences, modifier)
        }
        return
    }
    val api = remember(active.server.url, session) {
        MediariumApi.fromHomeMediaSession(active.server.url, session)
    }
    if (api == null) {
        ErrorMessage("Каталог загрузок недоступен для этого подключения Jellyfin", null)
        return
    }

    // Changing profile or signing out disposes of the previous catalog state.
    // No password, API key or additional server address is requested or stored.
    key(active.server.id, active.user.id, api) {
        var ready by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(true) }
        var message by remember { mutableStateOf("") }
        var revision by remember { mutableStateOf(0) }
        LaunchedEffect(api, revision) {
            loading = true
            ready = false
            message = ""
            try {
                ready = api.me().role in setOf("member", "viewer")
                if (!ready) message = "Для этого профиля каталог не настроен. Обратитесь к администратору."
            } catch (e: CancellationException) {
                throw e
            } catch (e: MediariumHttpException) {
                message = when (e.status) {
                    401 -> "Сеанс Jellyfin недействителен. Войдите в Jellyfin снова."
                    403 -> "Для этого профиля каталог не настроен. Обратитесь к администратору."
                    else -> "Каталог временно недоступен."
                }
            } catch (_: Exception) {
                message = "Каталог временно недоступен."
            } finally {
                loading = false
            }
        }
        if (ready) {
            HomeMediaCatalogPage(api, modifier)
        } else {
            Column(modifier.fillMaxSize().padding(24.dp)) {
                if (loading) Text("Подключение к каталогу…")
                else {
                    Text(message)
                    Button(onClick = { revision++ }) { Text("Повторить") }
                }
            }
        }
    }
}

/** Keep the candidate opt-in. The nested playback handler cancels the
 * player/session before the outer back handler returns to this entry.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun CoreCandidateEntry(api: HomeMediaApi, preferences: UserPreferences, modifier: Modifier) {
    var opened by remember { mutableStateOf(false) }
    val context = LocalContext.current
    BackHandler(enabled = opened) { opened = false }
    if (opened) {
        CoreMediaScreen(
            api = api,
            createPlayer = { createCoreExoPlayer(context.applicationContext, preferences.appPreferences) },
            modifier = modifier,
        )
    } else {
        Column(modifier.fillMaxSize().padding(24.dp)) {
            Text("Новый потоковый каталог")
            Text("Используется текущий профиль Jellyfin.")
            StreamPlayerSetting()
            Button(onClick = { opened = true }) { Text("Открыть каталог") }
        }
    }
}
