package com.shilapi.xcertplay

import com.shilapi.xcertplay.hud.WheelIntegrationSettings
import com.shilapi.xcertplay.orchestration.GuangqiStandingMicrophone
import com.shilapi.xcertplay.orchestration.GuangqiVolumeTakeover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The defaults follow the settings 0.4.6.14-alpha4 was driven with. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GuangqiDefaultsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun whatTheCarRanWith() {
        assertTrue(AirPlayPersistence.loadDirectUsbfsMode(app))
        assertTrue(AirPlayPersistence.loadWiredKernelTun(app))
        assertTrue(AirPlayPersistence.loadCarplayAutoDisconnectBt(app))
        assertTrue(WheelIntegrationSettings.carPlayCallControls(app))
        assertTrue(GuangqiVolumeTakeover.enabled(app))
        assertFalse(GuangqiStandingMicrophone.enabled(app))
        assertEquals(300, AirPlayPersistence.loadMediaBufferMillis(app))
        assertFalse(AirPlayPersistence.loadCallEchoCancellation(app))
        assertFalse(AirPlayPersistence.loadCallMicCompatibility(app))
        assertFalse(AirPlayPersistence.loadCarBluetoothAudio(app))
    }

    @Test fun guangqiCallsEnterTheCommunicationModeUnlessTheStandingMicrophoneIsOpen() {
        assertTrue(AirPlayPersistence.loadCallCommunicationMode(app, guangqi = true))
        assertTrue(AirPlayPersistence.describeCallRouting(app, guangqi = true)
            .contains("communicationMode=true(guangqi:standing)"))
        // A value stored from the hidden row is no longer read there.
        AirPlayPersistence.saveCallCommunicationMode(app, false)
        assertTrue(AirPlayPersistence.loadCallCommunicationMode(app, guangqi = true))
        assertFalse(AirPlayPersistence.loadCallCommunicationMode(app, guangqi = false))
        assertTrue(AirPlayPersistence.describeCallRouting(app, guangqi = false).contains("communicationMode=false(user)"))
    }

    @Test fun otherHeadUnitsKeepTheEarlierModeChoice() {
        assertTrue(AirPlayPersistence.loadCallCommunicationMode(app, guangqi = false))
        AirPlayPersistence.saveCallMicCompatibility(app, true)
        assertFalse(AirPlayPersistence.loadCallCommunicationMode(app, guangqi = false))
    }

    @Test fun aSilentCallMicrophoneDoesNotChangeTheDriversSettings() {
        app.getSharedPreferences("xcertplay_airplay", android.content.Context.MODE_PRIVATE).edit()
            .putBoolean("call_mic_voice_communication_silent", true).apply()
        assertTrue(AirPlayPersistence.loadCallMicAutoFallback(app))
        assertFalse(AirPlayPersistence.loadCallMicCompatibility(app))
        assertTrue(AirPlayPersistence.loadCallCommunicationMode(app, guangqi = false))
        assertTrue(AirPlayPersistence.loadCallCommunicationMode(app, guangqi = true))
    }

    @Test fun guangqiNegotiatesTheRateItsOutputRunsAt() {
        assertEquals(44_100, AirPlayPersistence.loadAudioSampleRate(app, guangqi = true))
        assertEquals(48_000, AirPlayPersistence.loadAudioSampleRate(app, guangqi = false))
        // A rate stored earlier stays on both.
        AirPlayPersistence.saveAudioSampleRate(app, 48_000)
        assertEquals(48_000, AirPlayPersistence.loadAudioSampleRate(app, guangqi = true))
        AirPlayPersistence.saveAudioSampleRate(app, 44_100)
        assertEquals(44_100, AirPlayPersistence.loadAudioSampleRate(app, guangqi = false))
    }

    @Test fun anEarlierChoiceStays() {
        AirPlayPersistence.saveWiredKernelTun(app, false)
        WheelIntegrationSettings.setCarPlayCallControls(app, false)
        assertFalse(AirPlayPersistence.loadWiredKernelTun(app))
        assertFalse(WheelIntegrationSettings.carPlayCallControls(app))
    }
}
