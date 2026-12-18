package com.shilapi.xcertplay

import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class DiagnosticLogSectionTest {
    private fun millis(text: String) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(text)!!.time

    @Test fun sideLogsCarryTheirDateAndSayWhenTheyPredateTheSession() {
        val start = DiagnosticLogSection.parseSessionStart("DiPlay log started 2026-12-18 09:41:00.000 pid=1 path=[path]")
        assertEquals(millis("2026-12-18 09:41:00"), start)
        assertEquals(
            "--- self-test.log (last modified 2026-12-17 15:53:02, before the current session) ---",
            DiagnosticLogSection.header("self-test.log", millis("2026-12-17 15:53:02"), start),
        )
        assertEquals(
            "--- bluetooth-diagnostic.log (last modified 2026-12-18 09:45:00) ---",
            DiagnosticLogSection.header("bluetooth-diagnostic.log", millis("2026-12-18 09:45:00"), start),
        )
        assertEquals("--- diplay.log ---", DiagnosticLogSection.header("diplay.log", millis("2026-12-18 10:00:00"), start))
        assertNull(DiagnosticLogSection.parseSessionStart("12:00:00.000  something"))
    }
}
