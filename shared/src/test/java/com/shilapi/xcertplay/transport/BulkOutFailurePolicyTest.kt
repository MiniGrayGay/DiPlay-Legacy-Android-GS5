package com.shilapi.xcertplay.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkOutFailurePolicyTest {
    /** Failures every [writeTimeoutMillis] as with LwipNcmBridge's 500 ms write timeout; when the run is given up. */
    private fun giveUpAt(writeTimeoutMillis: Long): Pair<Int, Long> {
        var failures = 0
        var elapsed = 0L
        while (true) {
            failures++
            if (BulkOutFailurePolicy.giveUp(failures, elapsed)) return failures to elapsed
            elapsed += writeTimeoutMillis
        }
    }

    @Test fun aDeadBulkOutIsGivenUpAfterAboutThreeSeconds() {
        val (failures, elapsed) = giveUpAt(500)
        assertEquals(7, failures)
        assertEquals(3_000L, elapsed)
    }

    @Test fun theResetAndReclaimRunBeforeGivingUp() {
        assertFalse(BulkOutFailurePolicy.giveUp(BulkOutFailurePolicy.RECLAIM_AT_FAILURE, 60_000))
        assertTrue(BulkOutFailurePolicy.giveUp(BulkOutFailurePolicy.RECLAIM_AT_FAILURE + 1, 3_000))
    }

    @Test fun fastFailuresStillStopAtTheCount() {
        assertEquals(BulkOutFailurePolicy.MAX_FAILURES, giveUpAt(1).first)
    }

    @Test fun theFirstWriteOutlastsTheSlowestStartSeen() {
        assertFalse(BulkOutFailurePolicy.giveUpFirstWrite(16_100))
        assertTrue(BulkOutFailurePolicy.giveUpFirstWrite(25_000))
    }

    @Test fun clearHaltOnlyOncePerRun() {
        assertTrue(BulkOutFailurePolicy.clearHalt(1))
        (2..25).forEach { assertFalse(BulkOutFailurePolicy.clearHalt(it)) }
    }

    @Test fun theReportKeepsTheLadderSteps() {
        assertTrue(BulkOutFailurePolicy.report(1, false))
        assertTrue(BulkOutFailurePolicy.report(2, false))
        assertTrue(BulkOutFailurePolicy.report(3, false))
        assertFalse(BulkOutFailurePolicy.report(4, false))
        assertTrue(BulkOutFailurePolicy.report(7, true))
    }
}
