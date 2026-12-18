package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.media.GuangqiDspWatch.DspState
import org.junit.Assert.*
import org.junit.Test

class GuangqiDspWatchTest {
    @Test fun logsTheFirstStateAndEachChangeOnly() {
        assertEquals("Audio: DSP state policy=0(android) source=27",
            GuangqiDspWatch.describeChange(null, DspState(0, 27)))
        assertNull(GuangqiDspWatch.describeChange(DspState(0, 27), DspState(0, 27)))
        assertEquals("Audio: DSP state changed policy=2(radio) source=unknown was policy=0(android) source=27",
            GuangqiDspWatch.describeChange(DspState(0, 27), DspState(2, null)))
        assertEquals("9(other)", GuangqiDspWatch.policyLabel(9))
    }
}
