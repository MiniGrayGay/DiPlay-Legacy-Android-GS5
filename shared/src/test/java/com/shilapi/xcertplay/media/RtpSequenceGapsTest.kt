package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Test

class RtpSequenceGapsTest {
    @Test fun countsSkippedAcrossWrapAndLatePackets() {
        val gaps = RtpSequenceGaps()
        listOf(65533, 65534, 1, 2, 2, 0, 5).forEach(gaps::onSequence)
        // 65535 and 0 missing at the wrap, then 3 and 4.
        assertEquals(4L, gaps.takeSkipped())
        // The duplicate 2 and the late 0.
        assertEquals(2L, gaps.takeLate())
        assertEquals(0L, gaps.takeSkipped())
    }

    @Test fun readsTheSequenceFromTheRtpHeaderAndIgnoresRestarts() {
        val gaps = RtpSequenceGaps()
        gaps.onPacket(byteArrayOf(0x80.toByte(), 96, 0x01, 0x00))
        gaps.onPacket(byteArrayOf(0x80.toByte(), 96, 0x01, 0x03))
        assertEquals(2L, gaps.takeSkipped())
        gaps.onSequence(256 + 3 + 10_000)
        assertEquals(0L, gaps.takeSkipped())
    }
}
