package com.shilapi.xcertplay.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class GuangqiGuidanceMixTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences(GuangqiGuidanceMusic.PREFS, Context.MODE_PRIVATE)
    private var nowMillis = 0L
    private val calls = mutableListOf<String>()
    private val log = mutableListOf<String>()
    private val volumes = mutableListOf<Float>()

    private val car = object : GuangqiNavigationSource.CarAudioSourceApi {
        var policy = 0
        var media = 10
        var navigation = 15
        override fun request(sourceId: Int, onChange: (Int) -> Unit): Int {
            calls += "request $sourceId"
            policy = 3
            return 0x402
        }

        override fun abandon(sourceId: Int): Int {
            calls += "abandon $sourceId"
            policy = 2
            return 0
        }

        override fun dspPolicy(): Int = policy
        override fun levels(): Pair<Int, Int> = media to navigation
    }

    private val music = object : GuangqiGuidanceMix.Music {
        override fun setGuidanceDuck(volume: Float) { volumes += volume }
        override fun navigationLatencyMillis() = 550L
    }

    private fun mix(): GuangqiGuidanceMix {
        val handler = Handler(Looper.getMainLooper())
        val voice = GuangqiAssistantSource(car, handler, app.getSharedPreferences("voice", Context.MODE_PRIVATE))
        return GuangqiGuidanceMix(car, voice, handler, prefs) { nowMillis * 1_000_000L }
    }

    private fun advance(millis: Long) {
        nowMillis += millis
        ShadowLooper.idleMainLooper(millis, TimeUnit.MILLISECONDS)
    }

    /** A prompt playing for [millis]: audible PCM every 20 ms. */
    private fun play(mix: GuangqiGuidanceMix, millis: Long) {
        repeat((millis / 20).toInt()) {
            mix.onNavigationPcm({ log += it }, music, audible = true)
            advance(20)
        }
    }

    @Test fun mixesWithoutTheNavigationSource() {
        val mix = mix()
        mix.onNavigationPcm({ log += it }, music, audible = true)
        ShadowLooper.idleMainLooper()
        assertTrue(mix.awaitGate(0))
        assertEquals(GuangqiSelfMix.linear(2f), mix.gain, 0.01f)
        assertTrue(calls.isEmpty())
        assertTrue(log.any { it.contains("guidance mix: media 10 (-27 dB) navi 15 (-15.0 dB) gain +2.0 dB") })
    }

    @Test fun musicGoesDownAndComesBack() {
        val mix = mix()
        play(mix, 400)
        // 300 ms down to −6 dB in 20 ms steps.
        assertEquals(15, volumes.size)
        assertEquals(GuangqiSelfMix.linear(-6f), volumes.last(), 0.001f)
        advance(GuangqiNavigationSource.DEFAULT_RELEASE_MILLIS + 100)
        advance(GuangqiSelfMix.DUCK_UP_MILLIS)
        assertEquals(1f, volumes.last(), 0f)
        assertEquals(15 + 25, volumes.size)
    }

    @Test fun navigationLevelZeroMutesAndLeavesMusicAlone() {
        car.navigation = 0
        val mix = mix()
        play(mix, 200)
        assertEquals(0f, mix.gain, 0f)
        assertTrue(volumes.isEmpty())
    }

    @Test fun overTheRadioThePromptTakesTheVoiceSource() {
        car.policy = 2
        val mix = mix()
        mix.onNavigationPcm({ log += it }, music, audible = true)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("request ${GuangqiAssistantSource.SOURCE_CARLIFE_VR}"), calls)
        assertEquals(1f, mix.gain, 0f)
        // Plays once the DSP has left the radio and settled.
        advance(50 + GuangqiNavigationSource.GATE_SETTLE_MILLIS)
        assertTrue(mix.awaitGate(0))
        play(mix, 200)
        advance(GuangqiNavigationSource.DEFAULT_RELEASE_MILLIS + 100)
        assertEquals(listOf("request 25", "abandon 25"), calls)
        assertTrue(volumes.isEmpty())
    }

    @Test fun closingTheAudioPutsMusicBackAtOnce() {
        val mix = mix()
        play(mix, 100)
        mix.releaseNow()
        ShadowLooper.idleMainLooper()
        assertEquals(1f, volumes.last(), 0f)
    }
}
