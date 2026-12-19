package com.github.damontecres.wholphin.ui.discover

import android.app.Activity
import android.app.Dialog
import android.media.AudioManager
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CoreFullscreenDialogTest {
    @Test
    fun playerDialogUsesDisplayBoundsAndReturnsOnBack() {
        val properties = corePlayerDialogProperties()
        assertFalse(properties.usePlatformDefaultWidth)
        assertFalse(properties.decorFitsSystemWindows)
        assertFalse(properties.dismissOnClickOutside)
        assertTrue(properties.dismissOnBackPress)
    }

    @Suppress("DEPRECATION")
    @Test
    fun androidNinePlayerWindowIsFullScreenAndUsesMediaVolumeWithoutChangingHost() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val hostFlags = activity.window.decorView.systemUiVisibility
        val hostVolumeStream = activity.window.volumeControlStream
        val dialog = Dialog(activity)
        dialog.setContentView(FrameLayout(activity))
        dialog.show()
        try {
            val window = requireNotNull(dialog.window)
            configureCorePlayerWindow(window)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, window.attributes.width)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, window.attributes.height)
            assertEquals(AudioManager.STREAM_MUSIC, window.volumeControlStream)
            val flags = window.decorView.systemUiVisibility
            assertTrue(flags and View.SYSTEM_UI_FLAG_FULLSCREEN != 0)
            assertTrue(flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0)
            assertEquals(hostFlags, activity.window.decorView.systemUiVisibility)
            assertEquals(hostVolumeStream, activity.window.volumeControlStream)
        } finally {
            dialog.dismiss()
            activity.finish()
        }
    }
}
