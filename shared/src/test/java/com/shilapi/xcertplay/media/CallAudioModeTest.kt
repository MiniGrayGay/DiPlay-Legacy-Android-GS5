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

    @Test fun anOpenStandingMicrophoneKeepsTheCallOutOfTheMode() {
        assertEquals(CallAudioMode.Decision.SKIP_STANDING,
            CallAudioMode.decide(communicationModeSetting = true, downlinkViaMusic = false, standingMicrophone = true))
        assertTrue(CallAudioMode.decide(communicationModeSetting = true, downlinkViaMusic = false, standingMicrophone = false).enter)
        assertEquals(CallAudioMode.Decision.SKIP_DOWNLINK_VIA_MUSIC,
            CallAudioMode.decide(communicationModeSetting = true, downlinkViaMusic = true, standingMicrophone = true))
    }
}
