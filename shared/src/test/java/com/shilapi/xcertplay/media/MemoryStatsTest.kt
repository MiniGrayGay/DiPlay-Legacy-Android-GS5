package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MemoryStatsTest {
    private fun sample(gc: Long, freed: Long, source: String = "dalvik") = MemoryStats.Sample(
        heapUsedBytes = 10 * 1024 * 1024,
        heapMaxBytes = 64 * 1024 * 1024,
        nativeHeapBytes = 5 * 1024 * 1024,
        gcCount = gc,
        freedBytes = freed,
        source = source,
    )

    @Test fun firstLineHasNoDelta() {
        assertEquals(
            "Memory: heapUsedKb=10240 heapMaxKb=65536 nativeHeapKb=5120 gc=0 freedKb=0 gcTotal=3 gcSource=dalvik",
            MemoryStats.format(sample(3, 2048), -1, -1),
        )
    }

    @Test fun laterLinesCountSinceThePreviousOne() {
        assertEquals(
            "Memory: heapUsedKb=10240 heapMaxKb=65536 nativeHeapKb=5120 gc=+4 freedKb=+6 gcTotal=7 gcSource=dalvik",
            MemoryStats.format(sample(7, 8 * 1024), 3, 2 * 1024),
        )
    }

    @Test fun unknownCountsStayUnknown() {
        assertEquals(
            "Memory: heapUsedKb=10240 heapMaxKb=65536 nativeHeapKb=5120 gc=-1 freedKb=-1 gcTotal=-1 gcSource=none",
            MemoryStats.format(sample(-1, -1, "none"), -1, -1),
        )
    }
}
