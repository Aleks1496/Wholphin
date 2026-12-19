package com.github.damontecres.wholphin.ui.discover

import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.view.ViewGroup
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

// The catalogue lives inside the TV navigation layout. A separate window
// lets the player occupy the physical display without changing that layout.
@Composable
internal fun CoreFullscreenDialog(
    onDismissRequest: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = corePlayerDialogProperties(),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(window) {
            window?.let(::configureCorePlayerWindow)
        }
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black),
            content = content,
        )
    }
}

internal fun corePlayerDialogProperties() =
    DialogProperties(
        dismissOnBackPress = true,
        dismissOnClickOutside = false,
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
    )

internal fun configureCorePlayerWindow(window: Window) {
    window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
    // Let Android handle physical volume keys on the media stream, not the
    // notification/ringer stream. Do not change HDMI-CEC or system settings.
    window.volumeControlStream = AudioManager.STREAM_MUSIC
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowCompat.getInsetsController(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}
