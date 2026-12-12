package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmGainRamperTest {
    private fun constantStereoPcm(frames: Int, value: Short): ByteArray {
        val out = ByteArray(frames * 4)
        val lo = (value.toInt() and 0xff).toByte()
        val hi = ((value.toInt() shr 8) and 0xff).toByte()
        var i = 0
        while (i < out.size) {
            out[i] = lo
            out[i + 1] = hi
            i += 2
        }
        return out
    }

    private fun readSample(buf: ByteArray, sampleIndex: Int): Short {
        val i = sampleIndex * 2
        return ((buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)).toShort()
    }

    @Test
    fun unityGainLeavesBufferUntouched() {
        val ramper = PcmGainRamper(initialVolumePercent = 100)
        val buf = constantStereoPcm(64, 10_000)
        val expected = buf.copyOf()
        ramper.processPcm16(buf, 0, buf.size, sampleRate = 48_000, channels = 2)
        assertArrayEquals(expected, buf)
    }

    @Test
    fun zeroPercentMutesBufferCompletely() {
        val ramper = PcmGainRamper(initialVolumePercent = 0)
        val buf = constantStereoPcm(64, 12_000)
        ramper.processPcm16(buf, 0, buf.size, sampleRate = 48_000, channels = 2)
        assertTrue(buf.all { it == 0.toByte() })
    }

    @Test
    fun sliderChangeRampsSmoothlyWithoutStepJump() {
        val ramper = PcmGainRamper(initialVolumePercent = 100)
        ramper.setUserVolumePercent(50, rampMs = 20) // 960 frames at 48 kHz
        val buf = constantStereoPcm(1000, 10_000)
        ramper.processPcm16(buf, 0, buf.size, sampleRate = 48_000, channels = 2)

        val firstLeft = readSample(buf, 0).toInt()
        val firstRight = readSample(buf, 1).toInt()
        val midLeft = readSample(buf, 480 * 2).toInt()
        val lastLeft = readSample(buf, 999 * 2).toInt()

        // Stereo channels share identical gain per frame
        assertEquals(firstLeft, firstRight)
        // Smooth transition rather than an immediate jump to 5000
        assertTrue("Expected gradual start near 10000, got $firstLeft", firstLeft in 9900..10000)
        assertTrue("Expected midpoint near 7500, got $midLeft", midLeft in 7400..7600)
        assertEquals(5000, lastLeft)
        assertEquals(0.5, ramper.currentGain(), 1e-4)
    }

    @Test
    fun duckAndUnduckComposeWithUserVolumeAndRampSmoothly() {
        val ramper = PcmGainRamper(initialVolumePercent = 120)
        assertEquals(1.2, ramper.currentGain(), 1e-4)

        // Duck to 0.2 over 50 ms (2400 frames at 48 kHz) -> target = 0.24
        ramper.setDuckGain(0.2, rampMs = 50)
        val duckBuf = constantStereoPcm(2500, 10_000)
        ramper.processPcm16(duckBuf, 0, duckBuf.size, sampleRate = 48_000, channels = 2)
        assertEquals(0.24, ramper.currentGain(), 1e-4)
        assertEquals(2400, readSample(duckBuf, 2499 * 2).toInt())

        // Unduck back to 1.0 over 50 ms -> target = 1.20
        ramper.setDuckGain(1.0, rampMs = 50)
        val unduckBuf = constantStereoPcm(2500, 10_000)
        ramper.processPcm16(unduckBuf, 0, unduckBuf.size, sampleRate = 48_000, channels = 2)
        assertEquals(1.2, ramper.currentGain(), 1e-4)
        assertEquals(12_000, readSample(unduckBuf, 2499 * 2).toInt())
    }

    @Test
    fun boostedPeaksBendBelowFullScaleInsteadOfClipping() {
        val ramper = PcmGainRamper(initialVolumePercent = 150)
        val loud = constantStereoPcm(16, 30_000)
        ramper.processPcm16(loud, 0, loud.size, sampleRate = 48_000, channels = 2)
        val out = readSample(loud, 0).toInt()
        // Hard clipping would give 32767; the limiter keeps it above the knee and below full scale.
        assertTrue("got $out", out > PcmGainRamper.LIMIT_KNEE && out < 32_767)

        val negative = constantStereoPcm(16, (-30_000).toShort())
        PcmGainRamper(initialVolumePercent = 150).processPcm16(negative, 0, negative.size, 48_000, 2)
        assertEquals(-out, readSample(negative, 0).toInt())
    }

    @Test
    fun boostedQuietSamplesAreScaledExactly() {
        val ramper = PcmGainRamper(initialVolumePercent = 150)
        val buf = constantStereoPcm(16, 10_000)
        ramper.processPcm16(buf, 0, buf.size, sampleRate = 48_000, channels = 2)
        assertEquals(15_000, readSample(buf, 0).toInt())
    }

    @Test
    fun theLimiterIsSmoothAndMonotonic() {
        var previous = PcmGainRamper.clampScaled(PcmGainRamper.LIMIT_KNEE, boosted = true)
        assertEquals(PcmGainRamper.LIMIT_KNEE, previous)
        for (scaled in PcmGainRamper.LIMIT_KNEE + 1..60_000 step 7) {
            val next = PcmGainRamper.clampScaled(scaled, boosted = true)
            assertTrue(next >= previous && next < 32_767)
            assertTrue("jump at $scaled", next - previous <= 7)
            previous = next
        }
    }

    @Test
    fun atOrBelowUnityTheOutputIsTheOldHardClamp() {
        assertEquals(32_767, PcmGainRamper.clampScaled(40_000, boosted = false))
        assertEquals(-32_768, PcmGainRamper.clampScaled(-40_000, boosted = false))
        assertEquals(30_000, PcmGainRamper.clampScaled(30_000, boosted = false))
    }

    @Test
    fun resolveVolumePercentMapsAllFourChannelsIncludingType101Default() {
        fun fmt(type: Int, audioType: String) = AudioFormat(
            codec = AudioCodecKind.LPCM,
            sampleRate = 48_000,
            channels = 2,
            payloadType = type,
            audioType = audioType,
        )
        assertEquals(70, AndroidMediaSink.resolveVolumePercent(fmt(102, "media"), 70, 80, 90, 110))
        assertEquals(80, AndroidMediaSink.resolveVolumePercent(fmt(101, "default"), 70, 80, 90, 110))
        assertEquals(80, AndroidMediaSink.resolveVolumePercent(fmt(100, "alert"), 70, 80, 90, 110))
        assertEquals(90, AndroidMediaSink.resolveVolumePercent(fmt(100, "telephony"), 70, 80, 90, 110))
        assertEquals(110, AndroidMediaSink.resolveVolumePercent(fmt(100, "speechRecognition"), 70, 80, 90, 110))
        assertEquals(110, AndroidMediaSink.resolveVolumePercent(fmt(100, "assistant"), 70, 80, 90, 110))
    }

    @Test
    fun volumeFollowsTheChannelTheStreamIsRoutedTo() {
        fun fmt(type: Int, audioType: String) = AudioFormat(
            codec = AudioCodecKind.LPCM,
            sampleRate = 48_000,
            channels = 2,
            payloadType = type,
            audioType = audioType,
        )
        val automotive = AudioChannelMappingMode.AUTOMOTIVE_BUS
        // "default" on another payload type is still routed to navigation; it used to play at 100%.
        assertEquals(80, AndroidMediaSink.resolveVolumePercent(fmt(100, "default"), 70, 80, 90, 110))
        // "compatibility" goes to navigation on the mobile mapping and to media on the automotive bus.
        assertEquals(80, AndroidMediaSink.resolveVolumePercent(fmt(100, "compatibility"), 70, 80, 90, 110))
        assertEquals(70, AndroidMediaSink.resolveVolumePercent(fmt(100, "compatibility"), 70, 80, 90, 110, automotive))
        // Unknown types follow the payload type: main high audio is media, the rest navigation.
        assertEquals(70, AndroidMediaSink.resolveVolumePercent(fmt(102, "other"), 70, 80, 90, 110))
        assertEquals(80, AndroidMediaSink.resolveVolumePercent(fmt(100, "other"), 70, 80, 90, 110))
        // A call downlink played on the music stream still uses the call volume.
        assertEquals(90, AndroidMediaSink.resolveVolumePercent(fmt(100, "telephony"), 70, 80, 90, 110,
            telephonyDownlinkViaMusic = true))
    }
}
