package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPlaybackTrimTest {
    private val trim = CallPlaybackTrim()
    private var head = 0L
    private var now = 0L

    /** One 7 ms packet with the head moving, as a consuming output does. */
    private fun next(waiting: Long, peak: Int, advance: Boolean = true): Boolean {
        if (advance) head += 112
        now += 7
        return trim.drop(waiting, 7, peak, head, now)
    }

    @Test fun nothingIsDroppedNearRealTime() {
        assertFalse(next(CallPlaybackTrim.TARGET_MILLIS, peak = 0))
        assertFalse(next(0, peak = 9_000))
        assertEquals(0L, trim.droppedMillis)
    }

    @Test fun aPauseIsShortenedAndSpeechIsNot() {
        assertTrue(next(250, peak = 100))
        assertFalse(next(250, peak = 9_000))
        assertEquals(7L, trim.droppedMillis)
    }

    @Test fun speechGoesOnlyWhenFarBehind() = assertTrue(next(301, peak = 9_000))

    @Test fun anOutputThatStopsConsumingIsWrittenAgainAndReportedOnce() {
        assertTrue(next(400, peak = 9_000))
        // The head stands still from here on; trimming must not lock the call silent.
        var dropped = 0
        var written = 0
        repeat(200) { if (next(400, peak = 9_000, advance = false)) dropped++ else written++ }
        assertTrue("dropped $dropped", dropped * 7 <= CallPlaybackTrim.STALL_MILLIS + 7)
        assertTrue(written > 100)
        assertTrue(trim.stallStarted())
        assertFalse(trim.stallStarted())
        assertEquals(1, trim.stalls)
    }

    @Test fun trimmingResumesOnceTheHeadMovesAgain() {
        repeat(100) { next(400, peak = 9_000, advance = false) }
        assertEquals(1, trim.stalls)
        assertTrue(next(400, peak = 9_000))
        repeat(100) { next(400, peak = 9_000, advance = false) }
        assertEquals(2, trim.stalls)
    }

    @Test fun theEndOfAStallIsReportedOnceWithItsLength() {
        assertTrue(next(400, peak = 9_000))
        repeat(100) { next(400, peak = 9_000, advance = false) }
        assertTrue(trim.stallStarted())
        assertEquals(-1L, trim.stallEndedAfterMillis())
        next(400, peak = 9_000)
        assertEquals(707L, trim.stallEndedAfterMillis())
        assertEquals(-1L, trim.stallEndedAfterMillis())
        next(400, peak = 9_000)
        assertEquals(-1L, trim.stallEndedAfterMillis())
    }

    @Test fun aLongRunOfDropsLetsAPacketThrough() {
        var run = 0
        var longest = 0
        repeat(400) {
            if (next(400, peak = 9_000)) { run++; longest = maxOf(longest, run) } else run = 0
        }
        assertTrue("longest run $longest", longest * 7 <= CallPlaybackTrim.MAX_CONSECUTIVE_DROP_MILLIS)
        assertEquals(0, trim.stalls)
    }
}
