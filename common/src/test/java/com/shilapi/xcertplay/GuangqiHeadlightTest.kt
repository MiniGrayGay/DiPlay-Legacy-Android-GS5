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

/** `getDefinedPacket(13)` replies. Field order is DEX alphabetical; booleans are ints. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class GuangqiHeadlightTest {
    private fun reply(vararg ints: Int): Parcel = Parcel.obtain().apply {
        ints.forEach(::writeInt)
        setDataPosition(0)
    }

    @Test fun pushFieldsUseTheSameBeamIndexes() {
        assertEquals(true, GuangqiHeadlight.lampsFromFields(intArrayOf(0, 0, 0, 0, 0, 1, 0, 0)))
        assertEquals(true, GuangqiHeadlight.lampsFromFields(intArrayOf(0, 0, 0, 1, 0, 0, 0, 0)))
        assertEquals(false, GuangqiHeadlight.lampsFromFields(intArrayOf(1, 1, 1, 0, 1, 0, 0, 1)))
        assertNull(GuangqiHeadlight.lampsFromFields(intArrayOf(0, 0, 1)))
    }

    @Test fun eitherBeamIsNight() {
        // noException, hasPacket, type, back fog, hazard, front fog, high, left corner, low
        assertTrue(GuangqiHeadlight.headlightsOn(reply(0, 1, 13, 0, 0, 0, 0, 0, 1)) == true)
        assertTrue(GuangqiHeadlight.headlightsOn(reply(0, 1, 13, 0, 0, 0, 1, 0, 0)) == true)
        assertFalse(GuangqiHeadlight.headlightsOn(reply(0, 1, 13, 1, 1, 1, 0, 1, 0)) == true)
    }

    @Test fun fogAndCorneringLampsAreNotHeadlights() {
        assertEquals(false, GuangqiHeadlight.headlightsOn(reply(0, 1, 13, 1, 1, 1, 0, 1, 0)))
    }

    @Test fun missingOrForeignPacketsAreIgnored() {
        assertNull(GuangqiHeadlight.headlightsOn(reply(0, 0)))
        assertNull(GuangqiHeadlight.headlightsOn(reply(0, 1, 5, 1, 0, 0, 1, 0, 1)))
        assertNull(GuangqiHeadlight.headlightsOn(reply(-1, 1, 13, 0, 0, 0, 1, 0, 1)))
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
