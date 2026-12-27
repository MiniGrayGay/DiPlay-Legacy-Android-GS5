package com.shilapi.xcertplay

import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `getDefinedPacket(27)` replies. Field order is DEX alphabetical; booleans are ints. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class GuangqiHeadlightTest {
    private fun reply(vararg ints: Int): Parcel = Parcel.obtain().apply {
        ints.forEach(::writeInt)
        setDataPosition(0)
    }

    @Test fun theParkingLampPacketIsRead() {
        assertEquals("this car never sends LightStatus (13)", 27, GuangqiHeadlight.TYPE_LIGHT)
    }

    @Test fun pushFields() {
        assertEquals(true, GuangqiHeadlight.lampsFromFields(intArrayOf(1, 0)))
        assertEquals(false, GuangqiHeadlight.lampsFromFields(intArrayOf(0, 0)))
        assertEquals("the brake is not a lamp", false, GuangqiHeadlight.lampsFromFields(intArrayOf(0, 1)))
        assertNull(GuangqiHeadlight.lampsFromFields(intArrayOf(1)))
    }

    @Test fun theCurrentPacketIsReadTheSameWay() {
        // noException, hasPacket, type, lamps, brake
        assertEquals(true, GuangqiHeadlight.headlightsOn(reply(0, 1, 27, 1, 0)))
        assertEquals(false, GuangqiHeadlight.headlightsOn(reply(0, 1, 27, 0, 1)))
    }

    @Test fun missingOrForeignPacketsAreIgnored() {
        assertNull(GuangqiHeadlight.headlightsOn(reply(0, 0)))
        assertNull(GuangqiHeadlight.headlightsOn(reply(0, 1, 13, 1, 0)))
        assertNull(GuangqiHeadlight.headlightsOn(reply(-1, 1, 27, 1, 0)))
    }

    @Test fun missesAreLoggedOnceAfterFiveInARow() {
        val misses = MissedReadings(GuangqiHeadlight.MISSES_BEFORE_LOG)
        assertEquals(5, GuangqiHeadlight.MISSES_BEFORE_LOG)
        repeat(4) { assertFalse(misses.miss()) }
        assertTrue(misses.miss())
        repeat(20) { assertFalse(misses.miss()) }
        assertEquals(25, misses.reading())
        repeat(4) { assertFalse(misses.miss()) }
        assertEquals(0, misses.reading())
        repeat(4) { assertFalse(misses.miss()) }
        assertTrue(misses.miss())
    }

    @Test fun theMissLineSaysWhetherAReadingWasEverSeen() {
        assertTrue(GuangqiHeadlight.missMessage(null).contains("DiPlay stays dark"))
        assertTrue(GuangqiHeadlight.missMessage(false).contains("keeping the last one (headlights off)"))
        assertFalse(GuangqiHeadlight.missMessage(true).contains("stays dark"))
    }
}
