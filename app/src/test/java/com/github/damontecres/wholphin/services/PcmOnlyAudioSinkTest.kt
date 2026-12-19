package com.github.damontecres.wholphin.services

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import com.github.damontecres.wholphin.preferences.AppPreference
import com.github.damontecres.wholphin.preferences.AppPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class PcmOnlyAudioSinkTest {
    // A small deterministic interface fake avoids MockK/Robolectric reflective
    // interception conflicts on the JDK used by the build runner.
    private var pcmSupported = false
    private val delegate = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader,
        arrayOf(AudioSink::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "supportsFormat" -> pcmSupported
            "getFormatSupport" -> if (pcmSupported) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
            else -> error("Unexpected delegate call: " + method.name)
        }
    } as AudioSink
    private val sink = PcmOnlyAudioSink(delegate)

    @Test
    fun rejectsEncodedPassthroughAndOffload() {
        for (mime in listOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_AAC)) {
            val format = Format.Builder().setSampleMimeType(mime).build()
            assertFalse(sink.supportsFormat(format))
            assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(format))
            assertEquals(AudioOffloadSupport.DEFAULT_UNSUPPORTED, sink.getFormatOffloadSupport(format))
        }
    }

    @Test
    fun delegatesPcmSupportToActualSink() {
        val format =
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .setChannelCount(2)
                .setSampleRate(48000)
                .build()
        pcmSupported = true
        assertTrue(sink.supportsFormat(format))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format))
    }

    @Test
    fun settingIsOptInAndPreservesExistingPreferences() {
        val preference = AppPreference.ForcePcmAudio
        val original = AppPreferences.getDefaultInstance()
        assertFalse(preference.getter(original))
        val enabled = preference.setter(original, true)
        assertTrue(preference.getter(enabled))
        assertEquals(original.playbackPreferences.playerBackend, enabled.playbackPreferences.playerBackend)
        assertFalse(preference.getter(preference.setter(enabled, false)))
    }
    @Test
    fun corePlayerRestoresSavedPcmAudioAndDisablesOffloadAndTunneling() {
        val context = RuntimeEnvironment.getApplication()
        val original = AppPreferences.getDefaultInstance()
        val enabled = AppPreference.ForcePcmAudio.setter(original, true)
        val output = videoAudioOutput(enabled)
        assertTrue(output.forcePcmAudio)
        assertTrue(output.disableAudioOffload)
        assertEquals(false, output.tunneling)
        // Media3 declares buildAudioSink protected. Exercise the exact Core
        // renderer instance without widening production method visibility.
        val buildAudioSink = WholphinRenderersFactory::class.java.getDeclaredMethod(
            "buildAudioSink",
            Context::class.java,
            Boolean::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
        ).apply { isAccessible = true }
        val sink = buildAudioSink.invoke(coreVideoRenderers(context, enabled), context, false, false) as? AudioSink
        assertTrue(sink is PcmOnlyAudioSink)
        val ac3 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build()
        assertFalse(requireNotNull(sink).supportsFormat(ac3))
        val selector = playbackTrackSelector(context, output.tunneling, output.disableAudioOffload)
        assertFalse(selector.parameters.tunnelingEnabled)
        assertEquals(
            AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
            selector.parameters.audioOffloadPreferences.audioOffloadMode,
        )
        assertFalse(videoAudioOutput(original).forcePcmAudio)
        assertFalse(buildAudioSink.invoke(coreVideoRenderers(context, original), context, false, false) is PcmOnlyAudioSink)
    }

}
