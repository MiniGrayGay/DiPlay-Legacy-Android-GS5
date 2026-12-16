package com.shilapi.xcertplay.hud

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class GuangqiVehicleLogTest {
    @After fun clearSink() {
        GuangqiVehicleLog.sink = null
    }

    @Test fun linesReachTheSessionLogSink() {
        val lines = mutableListOf<String>()
        GuangqiVehicleLog.sink = { lines += it }
        GuangqiVehicleLog.i("DiPlay-GQ-Speed", "gear DRIVE")
        GuangqiVehicleLog.w("DiPlay-GQ-Light", "headlight poll did not start", IllegalStateException("x"))
        assertEquals(
            listOf(
                "Vehicle: [DiPlay-GQ-Speed] gear DRIVE",
                "Vehicle: [DiPlay-GQ-Light] headlight poll did not start (IllegalStateException)",
            ),
            lines,
        )
    }

    @Test fun withoutASinkOnlyLogcatGetsTheLine() {
        GuangqiVehicleLog.i("DiPlay-GQ-Speed", "vehicle speed stopped")
    }

    @Test fun aFailingSinkDoesNotThrow() {
        GuangqiVehicleLog.sink = { throw IllegalStateException("closed") }
        GuangqiVehicleLog.w("DiPlay-GQ-Light", "vehicle service not available; day/night not sent to the phone")
    }
}
