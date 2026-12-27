package com.shilapi.xcertplay.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        var source = 18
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
        override fun currentSource(): Int = source
    }

    private val music = object : GuangqiGuidanceMix.Music {
        override fun setGuidanceDuck(volume: Float) { volumes += volume }
        override fun setRaiseCompensation(volume: Float) { others += nowMillis to volume }
        override fun setMusicMuted(muted: Boolean) { mutes += nowMillis to muted }
        override fun volumeLatencyMillis() = 93L
        override fun navigationLatencyMillis() = 550L
    }

    /** Volumes of DiPlay's other sound, and its own muting of music, with their times. */
    private val others = mutableListOf<Pair<Long, Float>>()
    private val mutes = mutableListOf<Pair<Long, Boolean>>()
    private val other: Float get() = others.lastOrNull()?.second ?: 1f

    /** The system process's side: what it is asked, answered as [own], [muted] and [refusal] say. */
    private inner class FakeLevel : CarPromptLevel {
        var own = 7
        var muted = false
        var refusal: String? = null
        var held = false
        var releasedAt = 0L
        var listener: CarPromptLevel.Listener? = null
        val asked = mutableListOf<String>()
        override fun hold(level: Int, delayMillis: Long, stepMillis: Long, listener: CarPromptLevel.Listener): CarPromptLevel.Answer {
            asked += "hold $level after $delayMillis"
            this.listener = listener
            held = refusal == null
            return CarPromptLevel.Answer(refusal, own, muted)
        }
        override fun renew(): Boolean = held
        override fun release(delayMillis: Long) {
            asked += "release after $delayMillis"
            releasedAt = nowMillis
            held = false
        }
    }

    private val level = FakeLevel()

    /** The 2026-12-27 drive: media 7, navigation 16. */
    private fun raisingMix(): GuangqiGuidanceMix {
        car.media = 7
        car.navigation = 16
        return mix { level }
    }

    /** Long enough for a prompt to end and everything to be back. */
    private fun end() = repeat(2_000) { advance(1) }

    private fun mix(carLevel: () -> CarPromptLevel? = { null }): GuangqiGuidanceMix {
        val handler = Handler(Looper.getMainLooper())
        val voice = GuangqiAssistantSource(car, handler, app.getSharedPreferences("voice", Context.MODE_PRIVATE))
        return GuangqiGuidanceMix(car, voice, handler, prefs, carLevel) { nowMillis * 1_000_000L }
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
        assertTrue(log.any { it.contains("guidance mix: media 10 (-27 dB) navi 15 (-15.0 dB): " +
            "car level not raised (volume hook not ready), gain +2.0 dB") })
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

    @Test fun raisesTheCarAndLowersTheRestByTheSame() {
        val mix = raisingMix()
        play(mix, 400)
        // DiPlay's own sound goes down first; it is heard 93 ms later, and only then the car goes up.
        assertEquals(listOf("hold 12 after 123"), level.asked)
        assertTrue("with the first packet", others.first().first <= 20L)
        assertEquals("one DSP step at a time", listOf(-2f, -4f, -6f, -8f, -10f),
            others.map { Math.round(GuangqiSelfMix.decibels(it.second)).toFloat() })
        assertEquals(-10f, GuangqiSelfMix.decibels(other), 0.01f)
        assertEquals("no gain, so no limiter", -1.1f, GuangqiSelfMix.decibels(mix.gain), 0.05f)
        assertTrue(log.any { it.contains("guidance mix: media 7 (-33 dB) navi 16 (-14.1 dB): " +
            "car level 7 → 12 (-23 dB), other sound -10 dB, gain -1.1 dB") })
        // The slider's 6 dB come on top, as before.
        assertEquals(GuangqiSelfMix.linear(-6f), volumes.last(), 0.001f)

        end()
        // The car goes down first, before DiPlay's sound is heard coming up.
        assertEquals(listOf("hold 12 after 123", "release after 63"), level.asked)
        assertEquals(1f, other, 0f)
        assertEquals(1f, volumes.last(), 0f)
        assertTrue(log.any { it.endsWith("guidance mix: car level back to 7") })
    }

    @Test fun aCarThatIsLoudEnoughStaysAsItIs() {
        car.media = 15
        level.own = 15
        val mix = mix { level }
        car.navigation = 16
        play(mix, 400)
        assertEquals("held all the same, for the volume keys", listOf("hold 15 after 123"), level.asked)
        assertTrue(others.isEmpty())
        assertEquals(-7.1f, GuangqiSelfMix.decibels(mix.gain), 0.05f)
        assertTrue(log.any { it.contains("car level stays, gain -7.1 dB") })
    }

    @Test fun withoutTheCarsVolumeThePromptIsRaisedInPcm() {
        level.refusal = "reversing (rvc 2)"
        val mix = raisingMix()
        play(mix, 400)
        assertTrue(others.isEmpty())
        assertEquals("what is wanted, and what the limiter takes back", 8.9f + 4.9f, GuangqiSelfMix.decibels(mix.gain), 0.1f)
        assertTrue(log.any { it.contains("car level not raised (reversing (rvc 2)), gain +8.9 dB and +4.9 dB into the limiter") })
        end()
        assertEquals("never held, never given back", listOf("hold 12 after 123"), level.asked)
    }

    @Test fun anotherPlayerOnTheCarIsNeverMadeLouder() {
        car.source = 10
        val mix = raisingMix()
        play(mix, 400)
        assertTrue(level.asked.isEmpty())
        assertTrue(mix.gain > 1f)
        assertTrue(log.any { it.contains("car level not raised (car source 10 is playing)") })
    }

    @Test fun anotherPlayerThatStartsDuringThePromptEndsTheRaise() {
        val mix = raisingMix()
        play(mix, 400)
        car.source = 11
        play(mix, 1_200)
        assertEquals("release after 63", level.asked.last())
        assertEquals(1f, other, 0f)
        assertTrue(mix.gain > 1f)
    }

    @Test fun whenTheCarTakesItsLevelBackTheRestFollowsAtOnce() {
        val mix = raisingMix()
        play(mix, 400)
        level.held = false
        level.listener!!.onLost("car policy 5")
        ShadowLooper.idleMainLooper()
        assertEquals(1f, other, 0f)
        assertTrue("the prompt goes on, raised in PCM", mix.gain > 1f)
        assertTrue(log.any { it.contains("car level not raised (car policy 5)") })
        end()
        assertEquals("nothing left to give back", listOf("hold 12 after 123"), level.asked)
    }

    @Test fun aLossNobodyToldOfIsFoundOut() {
        val mix = raisingMix()
        play(mix, 400)
        level.held = false
        play(mix, 1_200)
        assertEquals(1f, other, 0f)
        assertTrue(mix.gain > 1f)
    }

    @Test fun aVolumeKeyDuringThePromptMovesThePromptOnly() {
        val mix = raisingMix()
        play(mix, 400)
        level.listener!!.onNavigationLevel(20)
        play(mix, 400)
        // Navigation 20 is −10.2 dB on the tone curve: target −20 dB, DSP step 14 is −19 dB.
        assertEquals("hold 14 after 123", level.asked.last())
        assertEquals("the music as it was", -33f, GuangqiSelfMix.dspDb(14) + GuangqiSelfMix.decibels(other), 0.01f)
        assertTrue(mix.gain in 0.8f..1f)

        level.listener!!.onNavigationLevel(10)
        play(mix, 400)
        assertEquals("downwards the car goes first", "hold 9 after 63", level.asked.last())
        assertEquals(-33f, GuangqiSelfMix.dspDb(9) + GuangqiSelfMix.decibels(other), 0.01f)
        end()
        assertEquals(1f, other, 0f)
    }

    @Test fun navigationLevelZeroDuringThePromptMutesIt() {
        val mix = raisingMix()
        play(mix, 400)
        level.listener!!.onNavigationLevel(0)
        play(mix, 400)
        assertEquals(0f, mix.gain, 0f)
        assertEquals("hold 7 after 63", level.asked.last())
        assertEquals(1f, other, 0f)
    }

    @Test fun withTheCarMutedOnlyThePromptIsHeard() {
        level.muted = true
        val mix = raisingMix()
        play(mix, 400)
        assertEquals(listOf(true), mutes.map { it.second })
        assertTrue("with the first packet, long before the channel opens", mutes.first().first <= 20L)
        assertTrue(log.any { it.contains("car media muted, music silent and open for the prompt") })
        end()
        assertEquals(2, mutes.size)
        assertFalse(mutes.last().second)
        assertTrue("music is back only once the mute is closed again", mutes.last().first >= level.releasedAt + 63)
        assertTrue(log.any { it.endsWith("car level back to 7, mute closed") })
    }

    @Test fun mutingAndUnmutingDuringThePrompt() {
        val mix = raisingMix()
        play(mix, 400)
        level.listener!!.onMute(true)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(true), mutes.map { it.second })
        level.listener!!.onMute(false)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(true, false), mutes.map { it.second })
        assertTrue(mix.gain in 0.8f..1f)
    }

    @Test fun volumeFollowingSpeedCountsAsTheCarsOwnLevel() {
        // The driver's media level is 7; at speed the car plays it at step 9.
        level.own = 9
        val mix = raisingMix()
        play(mix, 400)
        assertEquals(12, level.asked.last().split(" ")[1].toInt())
        assertEquals(-6f, GuangqiSelfMix.decibels(other), 0.01f)
        end()
        assertEquals(1f, other, 0f)
    }

    @Test fun aPromptThatStartsWhileTheLastOneGoesBack() {
        val mix = raisingMix()
        play(mix, 400)
        // Long enough for the release to have begun, not for it to be over.
        while (level.asked.none { it.startsWith("release") }) advance(1)
        advance(30)
        play(mix, 400)
        assertEquals("hold 12 after 123", level.asked.last())
        assertEquals(-10f, GuangqiSelfMix.decibels(other), 0.01f)
        end()
        assertEquals(1f, other, 0f)
    }

    @Test fun closingTheAudioGivesTheLevelBackAtOnce() {
        level.muted = true
        val mix = raisingMix()
        play(mix, 400)
        mix.releaseNow()
        ShadowLooper.idleMainLooper()
        assertEquals("release after 0", level.asked.last())
        assertEquals(1f, other, 0f)
        assertFalse(mutes.last().second)
    }

    @Test fun overTheRadioTheCarIsNotRaised() {
        car.policy = 2
        val mix = raisingMix()
        play(mix, 200)
        assertTrue(level.asked.isEmpty())
        assertEquals(1f, mix.gain, 0f)
    }
}
