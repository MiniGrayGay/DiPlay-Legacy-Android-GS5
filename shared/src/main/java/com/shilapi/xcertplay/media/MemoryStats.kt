package com.shilapi.xcertplay.media

import android.annotation.SuppressLint
import android.os.Build
import android.os.Debug
import com.shilapi.xcertplay.compat.realSdkInt
import java.util.concurrent.atomic.AtomicLong

/**
 * One process-wide memory line for the exported report, at most every [INTERVAL_NS]. The report
 * never sees logcat, so Dalvik's own GC lines are not in it; this keeps heap size and GC counts
 * next to the audio stats they may explain (todo item 16: per-packet allocations on the i.MX6).
 *
 * GC counts: Dalvik (real API < 21) only counts once allocation counting is on, so the first call
 * turns it on; ART reports them through getRuntimeStat from API 23. Elsewhere gc is -1.
 */
internal object MemoryStats {
    private const val INTERVAL_NS = 30_000_000_000L
    private val lastLineNs = AtomicLong(0L)
    @Volatile private var countingStarted = false
    private var lastGcCount = -1L
    private var lastFreedBytes = -1L

    internal data class Sample(
        val heapUsedBytes: Long,
        val heapMaxBytes: Long,
        val nativeHeapBytes: Long,
        /** Cumulative; -1 when this runtime does not report it. */
        val gcCount: Long,
        /** Cumulative; -1 when this runtime does not report it. */
        val freedBytes: Long,
        val source: String,
    )

    /** The line to report now, or null while the previous one is still recent. */
    fun lineIfDue(nowNs: Long = System.nanoTime()): String? {
        val last = lastLineNs.get()
        if (last != 0L && nowNs - last < INTERVAL_NS) return null
        if (!lastLineNs.compareAndSet(last, nowNs)) return null
        val sample = runCatching { sample() }.getOrNull() ?: return null
        synchronized(this) {
            val line = format(sample, lastGcCount, lastFreedBytes)
            lastGcCount = sample.gcCount
            lastFreedBytes = sample.freedBytes
            return line
        }
    }

    internal fun format(sample: Sample, previousGcCount: Long, previousFreedBytes: Long): String {
        fun delta(now: Long, before: Long) = when {
            now < 0 -> "-1"
            before < 0 -> "0"
            else -> "+${(now - before).coerceAtLeast(0)}"
        }
        val freedKb = if (sample.freedBytes < 0) -1L else sample.freedBytes / 1024
        val beforeFreedKb = if (previousFreedBytes < 0) -1L else previousFreedBytes / 1024
        return "Memory: heapUsedKb=${sample.heapUsedBytes / 1024} heapMaxKb=${sample.heapMaxBytes / 1024} " +
            "nativeHeapKb=${sample.nativeHeapBytes / 1024} gc=${delta(sample.gcCount, previousGcCount)} " +
            "freedKb=${delta(freedKb, beforeFreedKb)} gcTotal=${sample.gcCount} gcSource=${sample.source}"
    }

    // getRuntimeStat is API 23; the branch is gated on the real API (some ROMs fake SDK_INT).
    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    private fun sample(): Sample {
        val runtime = Runtime.getRuntime()
        val api = realSdkInt()
        var gcCount = -1L
        var freed = -1L
        val source: String
        when {
            api < Build.VERSION_CODES.LOLLIPOP -> {
                if (!countingStarted) {
                    countingStarted = true
                    Debug.startAllocCounting()
                }
                gcCount = Debug.getGlobalGcInvocationCount().toLong()
                freed = Debug.getGlobalFreedSize().toLong()
                source = "dalvik"
            }
            api >= Build.VERSION_CODES.M -> {
                gcCount = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L
                source = "art"
            }
            else -> source = "none"
        }
        return Sample(
            heapUsedBytes = runtime.totalMemory() - runtime.freeMemory(),
            heapMaxBytes = runtime.maxMemory(),
            nativeHeapBytes = Debug.getNativeHeapAllocatedSize(),
            gcCount = gcCount,
            freedBytes = freed,
            source = source,
        )
    }
}
