package com.github.damontecres.wholphin.services

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import com.github.damontecres.wholphin.preferences.AppPreference
import com.github.damontecres.wholphin.preferences.AppPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class PcmOnlyAudioSinkTest {
    private val delegate = mockk<AudioSink>()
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
        every { delegate.supportsFormat(format) } returns true
        every { delegate.getFormatSupport(format) } returns AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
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
}
