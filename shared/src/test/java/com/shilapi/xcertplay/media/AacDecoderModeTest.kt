package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.media.AacDecoderMode.*
import org.junit.Assert.assertEquals
import org.junit.Test

class AacDecoderModeTest {
    @Test
    fun jellyBeanTriesAdtsWithoutConfigFirst() {
        assertEquals(listOf(ADTS_WITHOUT_CSD0, RAW_WITH_CSD0, ADTS_WITH_CSD0), AacDecoderMode.order(17))
    }

    @Test
    fun guangqiKeepsOriginalConfigBeforeTryingAlternativesOnce() {
        for (sdk in listOf(19, 23)) {
            assertEquals(listOf(ADTS_WITH_CSD0, ADTS_WITHOUT_CSD0, RAW_WITH_CSD0), AacDecoderMode.order(sdk))
        }
    }
}
