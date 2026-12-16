package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.AudioStreamId
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AndroidMediaSinkCloseTest {
    private val id = AudioStreamId(100, "media")
    private val format = AudioFormat(AudioCodecKind.LPCM, 48_000, 2, 100)

    private fun renderers(sink: AndroidMediaSink): Map<*, *> =
        AndroidMediaSink::class.java.getDeclaredField("audioRenderers").apply { isAccessible = true }.get(sink) as Map<*, *>

    @Test fun audioThatArrivesAfterCloseBuildsNoRenderer() {
        val sink = AndroidMediaSink(context = RuntimeEnvironment.getApplication())
        sink.close()
        sink.onAudioStarted(id, format, 0)
        sink.onAudioRtp(id, format, ByteArray(32), 0)
        assertTrue(renderers(sink).isEmpty())
    }
}
