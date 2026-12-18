package com.shilapi.xcertplay.orchestration

import org.junit.Assert.*
import org.junit.Test

class RepetitiveLogFolderTest {
    @Test fun firstOfEachKeyLogsThenCountsEveryWindow() {
        var now = 0L
        val folder = RepetitiveLogFolder("iAP tunnel iap2 rx counts", nowMs = { now })
        assertEquals(listOf("iAP tunnel iap2 rx=0x5001"), folder.offer("0x5001", "iAP tunnel iap2 rx=0x5001"))
        assertEquals(listOf("iAP tunnel iap2 rx=0x5201"), folder.offer("0x5201", "iAP tunnel iap2 rx=0x5201"))
        repeat(24) { now += 200; assertTrue(folder.offer("0x5001", "x").isEmpty()) }
        now = 5_000
        assertTrue(folder.offer("0x5201", "y").isEmpty())
        now = 5_200
        val line = folder.offer("0x5001", "x").single()
        assertEquals("iAP tunnel iap2 rx counts windowMs=5000 0x5001=25 0x5201=1", line)
        assertTrue(folder.flush().isEmpty())
    }

    @Test fun keepsTheSlowestElapsedTimeAndFlushesTheRest() {
        var now = 0L
        val folder = RepetitiveLogFolder("RTSP folded", nowMs = { now })
        folder.offer("feedback", "first")
        folder.offer("feedback", "x", elapsedMs = 3)
        now = 1_000
        folder.offer("feedback", "x", elapsedMs = 40)
        assertEquals(listOf("RTSP folded windowMs=1000 feedback=2 feedbackMaxMs=40"), folder.flush())
    }

    @Test fun onlyBareForwardedFramesAreFolded() {
        assertEquals("0x5201", RepetitiveLogFolder.bareIapRxId("iap2 rx=0x5201"))
        assertNull(RepetitiveLogFolder.bareIapRxId("iap2 rx=0x5702 request-wifi-configuration"))
        assertNull(RepetitiveLogFolder.bareIapRxId("iap2 tx=0x4301 carplay-start-session"))
    }
}
