package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAudioModeTest {
    @Test fun theSettingAloneDecidesTheMode() {
        assertTrue(CallAudioMode.decide(communicationModeSetting = true, downlinkViaMusic = false).enter)
        assertEquals(CallAudioMode.Decision.SKIP_SETTING,
            CallAudioMode.decide(communicationModeSetting = false, downlinkViaMusic = false))
    }

    @Test fun theMusicStreamDownlinkNeverEntersTheMode() {
        val decision = CallAudioMode.decide(communicationModeSetting = true, downlinkViaMusic = true)
        assertFalse(decision.enter)
        assertEquals("downlink-via-music", decision.reason)
    }
}
