package com.github.damontecres.wholphin.ui.discover

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.homemedia.ExternalResult
import com.github.damontecres.wholphin.api.homemedia.ExternalStreamService
import com.github.damontecres.wholphin.ui.components.Button
import kotlinx.coroutines.CompletableDeferred

internal enum class StreamPlayer(val title: String) {
    BUILTIN("Встроенный"), VIMU("ViMu"), MX("MX Player"), ASK("Всегда спрашивать")
}

private fun Context.settings() = getSharedPreferences("core_player", Context.MODE_PRIVATE)

internal fun Context.streamPlayer() =
    StreamPlayer.values().firstOrNull { it.name == settings().getString("mode", null) } ?: StreamPlayer.BUILTIN

@Composable
internal fun StreamPlayerSetting() {
    val context = LocalContext.current
    var player by remember { mutableStateOf(context.streamPlayer()) }
    Button(onClick = {
        AlertDialog.Builder(context).setTitle("Плеер для раздач")
            .setSingleChoiceItems(StreamPlayer.values().map { it.title }.toTypedArray(), player.ordinal) { dialog, index ->
                player = StreamPlayer.values()[index]
                context.settings().edit().putString("mode", player.name).apply()
                dialog.dismiss()
            }.show()
    }) { Text("Плеер для раздач · ${player.title}") }
}

internal suspend fun Context.pickStreamPlayer(): StreamPlayer {
    val preferred = streamPlayer()
    if (preferred != StreamPlayer.ASK) return preferred
    val answer = CompletableDeferred<StreamPlayer>()
    val options = StreamPlayer.values().filterNot { it == StreamPlayer.ASK }
    val dialog = AlertDialog.Builder(this).setTitle("Открыть с помощью")
        .setItems(options.map { it.title }.toTypedArray()) { _, i -> answer.complete(options[i]) }
        .setOnCancelListener { answer.cancel() }.show()
    return try { answer.await() } finally { dialog.dismiss() }
}

internal class PlayerUnavailable : Exception()

@Composable
internal fun rememberStreamLauncher(): suspend (StreamPlayer, String, String, Long) -> ExternalResult {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<CompletableDeferred<ExternalResult>?>(null) }
    var mx by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        pending?.complete(ExternalResult(
            if (!mx) result.resultCode else when {
                result.resultCode != android.app.Activity.RESULT_OK -> 4
                data?.getStringExtra("end_by") == "playback_completion" -> 1
                else -> 0
            },
            data?.getIntExtra("position", -1)?.toLong(),
            data?.getIntExtra("duration", -1)?.toLong(),
        ))
    }
    return { player, url, title, offset ->
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/*")
        mx = player == StreamPlayer.MX
        if (player == StreamPlayer.VIMU) {
            request.setPackage("net.gtvbox.videoplayer")
            request.putExtra("forcename", title)
            request.putExtra("startfrom", offset.toInt())
            request.putExtra("forceresume", false)
        } else {
            val candidates = listOf(
                android.content.ComponentName("com.mxtech.videoplayer.pro", "com.mxtech.videoplayer.ActivityScreen"),
                android.content.ComponentName("com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.ad.ActivityScreen"),
            )
            request.component = candidates.firstOrNull {
                runCatching { context.packageManager.getActivityInfo(it, 0) }
                    .getOrNull()?.let { info -> info.enabled && info.exported } == true
            } ?: throw PlayerUnavailable()
            request.putExtra("return_result", true)
            request.putExtra("title", title)
            request.putExtra("position", offset.toInt())
        }
        if (request.resolveActivity(context.packageManager) == null) throw PlayerUnavailable()
        val service = Intent(context, ExternalStreamService::class.java)
        val answer = CompletableDeferred<ExternalResult>()
        pending = answer
        try {
            ContextCompat.startForegroundService(context, service)
            launcher.launch(request)
            answer.await()
        } catch (_: android.content.ActivityNotFoundException) {
            throw PlayerUnavailable()
        } catch (_: SecurityException) {
            throw PlayerUnavailable()
        } finally {
            pending = null
            context.stopService(service)
        }
    }
}
