package com.shilapi.xcertplay

import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * This process's own Dalvik GC lines (GC_FOR_ALLOC, GC_CONCURRENT, ...) for the exported report,
 * which otherwise never sees logcat. Pause times are only in these lines. An app reads its own
 * uid's logcat without READ_LOGS from Android 4.1 on. The logcat ring buffer is small, so this
 * covers the last minutes only: export soon after a stutter.
 */
internal object DalvikGcLog {
    private const val MAX_LINES = 200
    private const val DEADLINE_SECONDS = 5L

    fun report(): String {
        val task = FutureTask { collect() }
        Thread(task, "gc-log-export").apply { isDaemon = true; start() }
        return try {
            task.get(DEADLINE_SECONDS, TimeUnit.SECONDS)
        } catch (error: Exception) {
            task.cancel(true)
            "GC log unavailable: ${error.javaClass.simpleName}"
        }
    }

    private fun collect(): String {
        val process = ProcessBuilder("/system/bin/logcat", "-d", "-v", "time", "-s", "dalvikvm:D")
            .redirectErrorStream(true).start()
        val lines = try {
            process.inputStream.bufferedReader().useLines { all ->
                all.filter { "GC_" in it }.toList().takeLast(MAX_LINES)
            }
        } finally {
            process.destroy()
        }
        return format(lines)
    }

    internal fun format(lines: List<String>): String = buildString {
        appendLine("GC lines=${lines.size} (own process, last $MAX_LINES at most; absence is inconclusive)")
        lines.forEach { line -> DiagnosticRedactor.redact(line)?.let { appendLine(it) } }
    }
}
