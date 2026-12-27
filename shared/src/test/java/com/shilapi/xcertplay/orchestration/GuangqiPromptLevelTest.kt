package com.shilapi.xcertplay.orchestration

import android.os.Handler
import android.os.Looper
import android.os.Process
import com.shilapi.xcertplay.media.CarPromptLevel
import com.shilapi.xcertplay.media.GuangqiSelfMix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The part of [GuangqiPromptLevel] that decides, on a fake car and a fake clock, and the Binder calls
 * between it and [GuangqiPromptLevelClient].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GuangqiPromptLevelTest {
    private var now = 0L
    private var due = -1L

    private inner class FakeCar : GuangqiPromptLevel.Car {
        var own = 7
        /** What the DSP plays at; the car writes it too, as `DspService` does. */
        var dsp = 7
        var refusal: String? = null
        var muted = false
        var channelOpen = true
        val moves = mutableListOf<Pair<Long, Int>>()
        /** How often each call still fails. A failed raise is carried out all the same, the worst case. */
        val failures = mutableMapOf<String, Int>()
        val failed = mutableListOf<Pair<Long, String>>()
        private fun fail(call: String) {
            val left = failures[call] ?: 0
            if (left == 0) return
            failures[call] = left - 1
            failed += now to call
            throw IllegalStateException("$call failed")
        }
        override fun refusal(): String? {
            fail("refusal")
            return refusal
        }
        override fun ownLevel() = own
        override fun set(level: Int): Boolean {
            if (refusal != null) return false
            // Down, a failed call leaves the level where it is: louder than it should be, either way.
            if (level > dsp) dsp = level
            fail("set")
            dsp = level
            moves += now to level
            return true
        }
        override fun putBack(ownLevel: Int) {
            fail("putBack")
            dsp = ownLevel
        }
        override fun muted() = muted
        override fun open(): Boolean {
            if (refusal != null || !muted) return false
            channelOpen = true
            fail("open")
            return true
        }
        override fun close() {
            fail("close")
            if (muted) channelOpen = false
        }
        fun mute(on: Boolean) {
            muted = on
            channelOpen = !on
            if (!on) dsp = own
        }
    }

    private val car = FakeCar()
    private val hold = GuangqiPromptLevel.Hold(car)

    private fun hold(level: Int, delay: Long = 150) = hold.hold(level, delay, 20, now).also { due = now }

    private fun release(delay: Long = 30) {
        hold.release(delay, now)
        due = now
    }

    /** Runs the worker for [millis], coming exactly when it asked to. */
    private fun run(millis: Long, each: () -> Unit = {}) {
        val end = now + millis
        while (now < end) {
            if (due in 0..now) {
                val next = hold.step(now)
                due = if (next < 0) -1 else now + next
            }
            each()
            now++
        }
    }

    @Test fun goesUpOneStepAtATimeAfterTheDelayAndBack() {
        assertNull(hold(12))
        assertEquals(7, hold.ownLevel())
        run(400)
        assertEquals(listOf(150L to 8, 170L to 9, 190L to 10, 210L to 11, 230L to 12), car.moves)
        assertTrue(hold.held())
        car.moves.clear()
        val released = now
        release()
        assertFalse(hold.held())
        run(400)
        assertEquals(listOf(30L to 11, 50L to 10, 70L to 9, 90L to 8, 110L to 7), car.moves.map { it.first - released to it.second })
        assertEquals("nothing left to do", -1L, due)
    }

    @Test fun neverAboveTheCarsOwnNavigationStepNorBelowTheDriver() {
        hold(30)
        run(1_000)
        assertEquals(20, car.dsp)
        release()
        run(1_000)
        car.own = 25
        car.dsp = 25
        car.moves.clear()
        hold(12)
        run(1_000)
        assertEquals(25, car.dsp)
        assertTrue(car.moves.isEmpty())
    }

    /** DiPlay's side as `GuangqiGuidanceMix` does it: heard 93 ms late, one step every 20 ms. */
    @Test fun theMusicOnlyEverDipsNeverBursts() {
        val latency = 93L
        val music = java.util.TreeMap<Long, Int>().apply { put(-1_000L, 7) }
        fun steps(from: Int, to: Int) {
            music.tailMap(now, true).clear()
            val up = to > from
            var level = from
            var at = now
            while (level != to) { level += if (up) 1 else -1; music[at] = level; at += 20 }
        }
        val errors = mutableListOf<Float>()
        val watch = {
            val made = music.floorEntry(now - latency)!!.value
            // What music comes out at against what it should be.
            errors += GuangqiSelfMix.dspDb(car.dsp) - GuangqiSelfMix.dspDb(made).toFloat()
            Unit
        }
        repeat(3) { round ->
            hold(12, latency + GuangqiSelfMix.RAISE_SLACK_MILLIS)
            steps(music.floorEntry(now)!!.value, 12)
            run(1_000, watch)
            assertEquals(0f, errors.last(), 0f)
            if (round == 0) assertTrue("a lone prompt ${errors.minOrNull()}..${errors.maxOrNull()} dB",
                errors.minOrNull()!! >= -4f && errors.maxOrNull()!! == 0f)
            release(latency - GuangqiSelfMix.RAISE_SLACK_MILLIS)
            steps(12, 7)
            // The next prompt comes at a different point of the way back each time.
            run(20L + round * 45, watch)
        }
        run(1_000, watch)
        assertEquals(0f, errors.last(), 0f)
        assertTrue("louder than it was: ${errors.maxOrNull()} dB", errors.maxOrNull()!! <= 2f)
        assertTrue("dips ${errors.minOrNull()} dB", errors.minOrNull()!! >= -8f)
        assertTrue("and that only for a moment, when a prompt turns the way back around: ${errors.count { it > 0 }} ms",
            errors.count { it > 0 } <= 2 * latency)
    }

    @Test fun withoutASignOfLifeTheLevelGoesBack() {
        hold(12)
        run(4_000)
        assertTrue(hold.renew(now))
        run(4_900)
        assertEquals(12, car.dsp)
        run(500)
        assertEquals(7, car.dsp)
        assertEquals("no sign of life from DiPlay", hold.takeLost())
        assertNull("told once", hold.takeLost())
        assertFalse(hold.renew(now))
    }

    @Test fun reversingPutsTheLevelBackAtOnceAndRefusesTheNext() {
        hold(12)
        run(400)
        car.refusal = "reversing (rvc 2)"
        run(200)
        assertEquals(7, car.dsp)
        assertEquals("reversing (rvc 2)", hold.takeLost())
        assertEquals("reversing (rvc 2)", hold(12))
        assertFalse(hold.held())
    }

    @Test fun aDeadDiPlayLosesTheLevelAtOnce() {
        hold(12)
        run(400)
        hold.drop("DiPlay died", now)
        assertEquals(7, car.dsp)
        run(100)
        assertEquals(-1L, due)
    }

    @Test fun theDriversNewLevelIsWhatItGoesBackTo() {
        hold(12)
        run(400)
        // The car's own slider writes the DSP; the raise goes over it, and the end lands on the new level.
        car.own = 9
        car.dsp = 9
        run(210)
        assertEquals(12, car.dsp)
        release()
        run(400)
        assertEquals(9, car.dsp)
        assertEquals(-1L, due)
    }

    @Test fun aSpeedChangeOnTheWayBackEndsIt() {
        hold(12)
        run(400)
        release()
        run(60)
        car.own = 8
        car.dsp = 8
        car.moves.clear()
        run(200)
        assertEquals(8, car.dsp)
        assertTrue(car.moves.isEmpty())
    }

    @Test fun aNewTargetReplacesOneThatIsStillWaiting() {
        hold(16, delay = 150)
        run(50)
        hold(10, delay = 30)
        run(600)
        assertEquals("the older, later one is gone", 10, car.dsp)
        assertEquals(10, car.moves.maxOf { it.second })
    }

    @Test fun keysPressedInARowStillGetThrough() {
        repeat(8) { press ->
            hold(9 + press, delay = 150)
            run(100)
        }
        assertTrue("moving while the key is held: ${car.dsp}", car.dsp >= 13)
        run(400)
        assertEquals(16, car.dsp)
    }

    @Test fun aMutedChannelOpensOnceTheMusicIsSilentAndClosesAfterwards() {
        car.mute(true)
        assertNull(hold(12))
        assertTrue(hold.muted())
        run(149)
        assertFalse(car.channelOpen)
        run(10)
        assertTrue(car.channelOpen)
        assertEquals("in one go while nobody hears it", listOf(150L to 12), car.moves)
        run(300)
        release()
        run(29)
        assertTrue(car.channelOpen)
        run(10)
        assertFalse(car.channelOpen)
        assertEquals(7, car.dsp)
        run(300)
        assertTrue("the driver's mute is still on", car.muted)
        assertEquals(-1L, due)
    }

    @Test fun theMuteGoesBackHoweverThePromptEnds() {
        car.mute(true)
        hold(12)
        run(300)
        hold.drop("DiPlay died", now)
        assertFalse(car.channelOpen)
        assertEquals(7, car.dsp)

        hold(12)
        run(300)
        assertTrue(car.channelOpen)
        car.refusal = "reversing (rvc 2)"
        run(300)
        assertFalse(car.channelOpen)
    }

    @Test fun mutingDuringAPromptWaitsForDiPlaysMusicThenGoesOn() {
        hold(12)
        run(400)
        car.mute(true)
        // Seen within 200 ms; then the 150 ms that DiPlay's music takes to fall silent.
        run(100)
        assertEquals(true, hold.takeMuteChange())
        assertNull(hold.takeMuteChange())
        assertFalse(car.channelOpen)
        run(200)
        assertTrue(car.channelOpen)
        assertEquals(12, car.dsp)
        release()
        run(300)
        assertFalse(car.channelOpen)
    }

    @Test fun unmutingDuringAPromptKeepsTheRaise() {
        car.mute(true)
        hold(12)
        run(400)
        car.mute(false)
        assertEquals("the car sets its own level with an unmute", 7, car.dsp)
        run(200)
        assertEquals(false, hold.takeMuteChange())
        assertEquals(12, car.dsp)
        release()
        run(400)
        assertEquals(7, car.dsp)
        assertTrue("open, as the driver left it", car.channelOpen)
    }

    @Test fun aSecondMutedPromptRightAfterTheFirst() {
        car.mute(true)
        hold(12)
        run(400)
        release(30)
        run(10)
        hold(12)
        run(400)
        assertTrue(car.channelOpen)
        assertEquals(12, car.dsp)
        release(30)
        run(300)
        assertFalse(car.channelOpen)
        assertEquals(7, car.dsp)
    }

    /** Nothing raised, nothing open, nothing left to do. */
    private fun assertBack() {
        assertEquals(car.own, car.dsp)
        assertEquals(!car.muted, car.channelOpen)
        assertFalse(hold.held())
        assertEquals("the worker rests", -1L, due)
    }

    @Test fun aRaiseThatFailsHalfWayEndsTheHoldAndPutsTheLevelBack() {
        hold(12)
        run(180)
        assertTrue(car.dsp > 7)
        car.failures["set"] = 1
        run(100)
        assertBack()
        assertEquals("car call failed: java.lang.IllegalStateException: set failed", hold.takeLost())
        assertEquals("set failed", hold.takeFailure()!!.message)
        // The next prompt is raised again.
        assertNull(hold(12))
        run(400)
        assertEquals(12, car.dsp)
    }

    @Test fun theFirstStepCountsAsDoneEvenWhenItsCallFails() {
        car.failures["set"] = 1
        hold(12)
        run(400)
        assertEquals("one try, at step 8", listOf(150L to "set"), car.failed)
        assertBack()
    }

    @Test fun aCloseThatFailsOnTheWayBackIsDoneAgain() {
        car.mute(true)
        hold(12)
        run(400)
        assertTrue(car.channelOpen)
        car.failures["close"] = 2
        release()
        run(400)
        assertBack()
        assertEquals(listOf("close", "close"), car.failed.map { it.second })
        assertNull("DiPlay let go by itself", hold.takeLost())
    }

    @Test fun aStepDownThatFailsIsPutRight() {
        hold(12)
        run(400)
        release()
        run(60)
        assertTrue(car.dsp in 8..11)
        // Every one of the remaining steps, the very last to the driver's own level too.
        while (car.dsp > 8) run(1)
        car.failures["set"] = 1
        run(100)
        assertEquals(1, car.failed.size)
        assertBack()
    }

    @Test fun whatCannotBePutBackIsTriedAgain() {
        car.mute(true)
        hold(12)
        run(400)
        car.failures["set"] = 1
        car.failures["putBack"] = 3
        car.failures["close"] = 2
        // The driver's level moves while the car is raised, which makes the hold set its level again.
        car.own = 8
        run(1_000)
        assertBack()
        val at = car.failed.filter { it.second == "putBack" }.map { it.first }
        assertEquals("50 ms, then twice as long each time", listOf(50L, 100L), at.zipWithNext { a, b -> b - a })
    }

    @Test fun afterTheLastTryTheNextPromptTriesFirst() {
        hold(12)
        run(400)
        car.failures["set"] = 1
        car.failures["putBack"] = GuangqiPromptLevel.Hold.TRIES + 1
        car.own = 8
        run(20_000)
        assertEquals("not for ever", GuangqiPromptLevel.Hold.TRIES, car.failed.count { it.second == "putBack" })
        assertEquals(-1L, due)
        assertEquals("no raise on top of it", "the car's level could not be put back", hold(12))
        assertFalse(hold.held())
        run(1_000)
        assertBack()
        assertNull(hold(12))
        run(400)
        assertEquals(12, car.dsp)
    }

    @Test fun aFailureWhileAskingAgainEndsTheHoldToo() {
        hold(12)
        run(400)
        car.failures["refusal"] = 1
        assertEquals("car call failed: java.lang.IllegalStateException: refusal failed", hold(14))
        run(10)
        assertBack()
    }

    @Test fun aChannelThatOpensWithAnErrorIsClosedAgain() {
        car.mute(true)
        car.failures["open"] = 1
        hold(12)
        run(400)
        assertBack()
    }

    private class Told : CarPromptLevel.Listener {
        val all = mutableListOf<String>()
        override fun onLost(reason: String) { all += "lost: $reason" }
        override fun onNavigationLevel(level: Int) { all += "navigation $level" }
        override fun onMute(muted: Boolean) { all += "muted $muted" }
    }

    private fun idle(millis: Long) = ShadowLooper.idleMainLooper(millis, TimeUnit.MILLISECONDS)

    @Test fun diPlayReachesItOverBinder() {
        val service = GuangqiPromptLevel(car, Handler(Looper.getMainLooper()))
        val diplay = GuangqiPromptLevelClient(service)
        val told = Told()
        assertEquals(CarPromptLevel.Answer(null, 7), diplay.hold(12, 0, 20, told))
        assertTrue(service.held())
        idle(400)
        assertEquals(12, car.dsp)
        assertTrue(diplay.renew())

        service.navigationChanged(17)
        car.mute(true)
        idle(400)
        assertEquals(listOf("navigation 17", "muted true"), told.all)
        car.mute(false)
        idle(400)
        told.all.clear()

        diplay.release(0)
        idle(400)
        assertEquals(7, car.dsp)
        assertFalse(service.held())
        assertFalse(diplay.renew())
        assertTrue("a release is not a loss", told.all.isEmpty())
    }

    @Test fun diPlayIsToldWhenTheCarTakesOverOrRefuses() {
        val service = GuangqiPromptLevel(car, Handler(Looper.getMainLooper()))
        val diplay = GuangqiPromptLevelClient(service)
        val told = Told()
        diplay.hold(12, 0, 20, told)
        idle(400)
        car.refusal = "reversing (rvc 2)"
        idle(400)
        assertEquals(listOf("lost: reversing (rvc 2)"), told.all)
        assertFalse(service.held())
        assertEquals("reversing (rvc 2)", diplay.hold(12, 0, 20, told).refusal)
    }

    @Test fun diPlayIsToldWhenACallIntoTheCarFails() {
        val service = GuangqiPromptLevel(car, Handler(Looper.getMainLooper()))
        val diplay = GuangqiPromptLevelClient(service)
        val told = Told()
        car.mute(true)
        diplay.hold(12, 0, 20, told)
        idle(400)
        assertEquals(12, car.dsp)
        assertTrue(car.channelOpen)
        car.failures["set"] = 1
        car.failures["close"] = 1
        car.failures["putBack"] = 1
        car.own = 8
        idle(1_000)
        assertEquals(listOf("lost: car call failed: java.lang.IllegalStateException: set failed"), told.all)
        assertFalse(service.held())
        assertEquals(8, car.dsp)
        assertFalse(car.channelOpen)
    }

    @Test fun nobodyElseMayMoveTheVolume() {
        val service = GuangqiPromptLevel(car, Handler(Looper.getMainLooper()))
        try {
            ShadowBinder.setCallingUid(Process.myUid() + 1)
            assertEquals("no answer from the system process", GuangqiPromptLevelClient(service).hold(12, 0, 20, Told()).refusal)
        } finally {
            ShadowBinder.reset()
        }
        idle(400)
        assertTrue(car.moves.isEmpty())
    }
}
