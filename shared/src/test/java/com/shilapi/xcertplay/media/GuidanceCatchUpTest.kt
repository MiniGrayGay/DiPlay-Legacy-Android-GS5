package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidanceCatchUpTest {
    private val catchUp = GuidanceCatchUp()

    @Test fun speechIsNeverDropped() {
        repeat(1_000) { assertFalse(catchUp.drop(2_900, 7.5f, audible = true)) }
        assertEquals(0L, catchUp.droppedMillis)
    }

    @Test fun aPauseIsShortenedUntilTheDelayIsGone() {
        var waiting = 1_000f
        var kept = 0f
        // A 1.5 s pause in 7.5 ms packets, arriving as fast as the track plays.
        repeat(200) { if (catchUp.drop(waiting.toLong(), 7.5f, false)) waiting -= 7.5f else kept += 7.5f }
        assertTrue("$waiting", waiting in 290f..310f)
        assertTrue("$kept", kept >= GuidanceCatchUp.KEEP_PAUSE_MILLIS)
        assertEquals(1_000f - waiting, catchUp.droppedMillis.toFloat(), 1f)
    }

    @Test fun shortPausesInsideAPromptAreKept() {
        repeat(20) {
            repeat(20) { assertFalse(catchUp.drop(1_000, 7.5f, false)) }
            assertFalse(catchUp.drop(1_000, 7.5f, true))
        }
    }

    @Test fun withoutADelayNothingIsDropped() {
        repeat(400) { assertFalse(catchUp.drop(GuidanceCatchUp.TARGET_MILLIS, 7.5f, false)) }
    }
}
