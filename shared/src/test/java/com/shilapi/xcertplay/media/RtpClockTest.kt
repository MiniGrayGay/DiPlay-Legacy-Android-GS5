package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AudioStreamCodec
import org.junit.Assert.assertEquals
import org.junit.Test

class RtpClockTest {
    @Test
    fun opusCallsAt16kMeasureTheirBacklogOnTheRtpClock() {
        // Opus mono with a 16 kHz RTP clock: decoded at 48 kHz, stamped at 16 kHz.
        val format = AudioStreamCodec.fromFormatBits(0x10000000L, 100, "telephony")
        assertEquals(48_000, format.sampleRate)
        val clock = RtpClock.rate(format.rtpClockRate, format.sampleRate)
        assertEquals(16_000, clock)
        // 1.8 s of 16 kHz ticks is 1800 ms, not the 600 ms the decode rate would give.
        assertEquals(1_800L, RtpClock.spanMillis(0, 28_800, clock))
    }

    @Test
    fun anUnknownClockFallsBackToTheDecodeRate() {
        assertEquals(44_100, RtpClock.rate(0, 44_100))
        assertEquals(48_000, RtpClock.rate(48_000, 48_000))
    }

    @Test
    fun spansSurviveTimestampWraparound() {
        assertEquals(20L, RtpClock.spanMillis(Int.MAX_VALUE - 159, Int.MIN_VALUE + 160, 16_000))
        assertEquals(20L, RtpClock.spanMillis(-160, 160, 16_000))
    }

    @Test
    fun timestampsAreUnsignedTicksOnTheRtpClock() {
        assertEquals(1_000_000L, RtpClock.timestampUs(24_000, 24_000))
        assertEquals(0xffff_ffffL * 1_000_000L / 16_000, RtpClock.timestampUs(-1, 16_000))
        assertEquals(0L, RtpClock.timestampUs(1_000, 0))
    }
}
