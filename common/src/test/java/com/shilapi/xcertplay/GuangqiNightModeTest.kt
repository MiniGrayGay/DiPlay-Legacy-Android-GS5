package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class GuangqiNightModeTest {
    @Test fun guangqiFollowsHeadlightsAndDropsTheSystemChoice() {
        assertEquals(
            listOf(
                CarPlayNightMode.AMBIENT,
                CarPlayNightMode.SCHEDULE,
                CarPlayNightMode.NIGHT,
                CarPlayNightMode.DAY,
            ),
            GuangqiHiddenSettings.modes(true),
        )
        assertEquals(CarPlayNightMode.AMBIENT, GuangqiHiddenSettings.mode(true, CarPlayNightMode.SYSTEM))
        assertEquals(CarPlayNightMode.AMBIENT, GuangqiHiddenSettings.mode(true, CarPlayNightMode.AMBIENT))
        assertEquals(CarPlayNightMode.SCHEDULE, GuangqiHiddenSettings.mode(true, CarPlayNightMode.SCHEDULE))
        assertEquals(CarPlayNightMode.NIGHT, GuangqiHiddenSettings.mode(true, CarPlayNightMode.NIGHT))
    }

    @Test fun otherHeadUnitsKeepEveryMode() {
        assertEquals(CarPlayNightMode.entries, GuangqiHiddenSettings.modes(false))
        assertEquals(CarPlayNightMode.SYSTEM, GuangqiHiddenSettings.mode(false, CarPlayNightMode.SYSTEM))
    }
}
