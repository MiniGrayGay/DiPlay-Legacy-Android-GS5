package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GuangqiCompositionRatioTest {
    private val props = mutableMapOf<String, String>()
    private val writes = mutableListOf<String>()
    private fun apply() = GuangqiCompositionRatio.apply({ props[it] ?: "" }) { name, value ->
        writes += value
        props[name] = value
    }

    @Test fun anUnsetRatioIsWrittenOnce() {
        assertTrue(apply().contains("restarts"))
        assertEquals("14", props["persist.sys.ratio"])
        apply()
        assertEquals(listOf("14"), writes)
    }

    @Test fun aValueSetByHandIsKept() {
        props["persist.sys.ratio"] = "2"
        assertEquals("Composition ratio: persist.sys.ratio=2", apply())
        assertEquals(emptyList<String>(), writes)
    }

    @Test fun aRefusedWriteIsReported() {
        assertTrue(GuangqiCompositionRatio.apply({ "" }) { _, _ -> }.contains("failed"))
        assertTrue(GuangqiCompositionRatio.apply({ "" }) { _, _ -> throw SecurityException() }.contains("failed"))
    }
}
