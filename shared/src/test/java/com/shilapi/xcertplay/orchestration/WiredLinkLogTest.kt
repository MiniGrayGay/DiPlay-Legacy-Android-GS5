package com.shilapi.xcertplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WiredLinkLogTest {
    private var now = 0L
    private val lines = mutableListOf<String>()
    private val link = WiredLinkLog(nowMs = { now }) { lines += it }
    private val frame = byteArrayOf(-1, 0x5a, 0, 28, 64, 7, 9, 10, 0, 0)

    private fun pastTheHandshake() {
        repeat(WiredLinkLog.FULL_FRAMES.toInt()) { link.read(frame); link.writeStarted(frame); link.writeEnded(frame, true) }
        now += 5_000
        link.read(null)
        lines.clear()
    }

    @Test fun theHandshakeIsLoggedFrameByFrame() {
        link.read(frame)
        link.writeStarted(frame)
        link.writeEnded(frame, true)
        assertEquals(listOf("wired link RX bytes=10 length=28 flags=64 seq=7 ack=9 session=10",
            "wired link TX begin bytes=10 length=28 flags=64 seq=7 ack=9 session=10",
            "wired link TX completed bytes=10"), lines)
    }

    @Test fun laterFramesBecomeOneLinePerWindow() {
        pastTheHandshake()
        repeat(50) { now += 100; link.read(frame) }
        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].startsWith("wired link windowMs=5000 rx=50 rxBytes=500 tx=0 "))
        assertTrue(lines[0], "lastRx=[bytes=10 length=28 flags=64 seq=7" in lines[0])
    }

    @Test fun slowAndFailedWritesKeepTheirOwnLine() {
        pastTheHandshake()
        link.writeStarted(frame); now += 300; link.writeEnded(frame, true)
        link.writeStarted(frame); now += 10; link.writeEnded(frame, false)
        assertTrue(lines[0].startsWith("wired link TX slow ms=300 "))
        assertTrue(lines[1].startsWith("wired link TX failed ms=10 "))
        assertEquals(2, lines.size)
    }

    @Test fun aWriteThatNeverReturnsShowsWhileReadsTimeOut() {
        pastTheHandshake()
        link.writeStarted(frame)
        now += 5_000
        link.read(null)
        assertTrue(lines.single(), "txPendingMs=5000" in lines.single())
    }

    @Test fun aQuietLinkLogsNothing() {
        pastTheHandshake()
        repeat(200) { now += 100; link.read(null) }
        link.finish()
        assertTrue(lines.isEmpty())
    }
}
