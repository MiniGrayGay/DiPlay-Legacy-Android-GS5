package com.shilapi.xcertplay

import android.content.Context
import android.os.Looper
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GuangqiClusterGateTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val calls = mutableListOf<Boolean>()
    private val source = object : GuangqiClusterGate.ModeSource {
        var listener: ((Int) -> Unit)? = null
        var current: Int? = null
        override fun start(onMode: (Int) -> Unit) { listener = onMode }
        override fun stop() = Unit // a late push may still arrive
        override fun read(): Int? = current
    }

    private fun gate() = GuangqiClusterGate(context, {}, source) { calls += it; true }
    private fun mode(value: Int, thenMs: Long = GuangqiClusterGate.SETTLE_MS) {
        source.listener!!(value)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(thenMs))
    }

    @Test fun theChannelClosesOnlyAfterThePlaceholderWasComposed() {
        gate().start()
        mode(1, thenMs = 1_900)
        assertEquals(emptyList<Boolean>(), calls)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertEquals(listOf(true), calls)
        mode(1)
        assertEquals("no change, no call", listOf(true), calls)
    }

    @Test fun mediaAndPhoneOpenItAgain() {
        gate().start()
        mode(1)
        mode(5, thenMs = 0)
        assertEquals(listOf(true, false), calls)
        mode(6)
        assertEquals(listOf(true, false), calls)
        mode(1)
        assertEquals(listOf(true, false, true), calls)
    }

    @Test fun aModeTheServiceClosesItselfIsLeftAlone() {
        val gate = gate()
        gate.start()
        mode(1)
        mode(3)
        assertEquals(listOf(true), calls)
        gate.stop()
        assertEquals("not ours any more", listOf(true), calls)
    }

    @Test fun passingThroughNavigationDoesNotCloseIt() {
        gate().start()
        mode(1, thenMs = 500)
        mode(5)
        assertEquals(emptyList<Boolean>(), calls)
    }

    @Test fun closingThePlaceholderOpensItAndLatePushesAreIgnored() {
        val gate = gate()
        gate.start()
        mode(8)
        gate.stop()
        assertEquals(listOf(true, false), calls)
        mode(1)
        assertEquals(listOf(true, false), calls)
    }

    @Test fun anUnknownModeNeverClosesIt() {
        gate().start()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(emptyList<Boolean>(), calls)
    }

    @Test fun aChannelLeftClosedByAnEarlierProcessIsOpenedOnce() {
        gate().start()
        mode(1)
        calls.clear()
        source.current = 5
        gate().recover()
        gate().recover()
        assertEquals(listOf(false), calls)
    }

    @Test fun recoveryLeavesAModeTheServiceCloses() {
        gate().start()
        mode(1)
        calls.clear()
        source.current = 3
        gate().recover()
        assertEquals(emptyList<Boolean>(), calls)
    }

    @Test fun theModeIsTheSecondField() {
        assertEquals(6, GuangqiClusterGate.modeOf(intArrayOf(1, 6, 0, 4, 3)))
        assertNull(GuangqiClusterGate.modeOf(intArrayOf(1)))
    }
}
