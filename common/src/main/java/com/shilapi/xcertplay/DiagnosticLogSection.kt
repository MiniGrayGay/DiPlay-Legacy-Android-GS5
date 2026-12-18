package com.shilapi.xcertplay

import java.io.File
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Section headers for the log files in an exported report. `self-test.log` and
 * `bluetooth-diagnostic.log` are only written when the driver runs those screens, so they can be
 * days older than the session logs next to them. Their header names the file's last-modified time
 * and says when it predates the current diplay.log, so an old run is not read as this session's.
 */
internal object DiagnosticLogSection {
    private val STARTED = Regex("DiPlay log started ([0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3})")
    /** Files that are not rewritten with each session. */
    val SIDE_LOGS = setOf("bluetooth-diagnostic.log", CarSelfTestActivity.REPORT_NAME)

    /** When the current diplay.log started, from its first line; null when it cannot be told. */
    fun sessionStartMillis(logsDir: File): Long? = runCatching {
        File(logsDir, "diplay.log").bufferedReader().use { it.readLine() }
    }.getOrNull()?.let(::parseSessionStart)

    internal fun parseSessionStart(firstLine: String): Long? {
        val stamp = STARTED.find(firstLine)?.groupValues?.get(1) ?: return null
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).parse(stamp)?.time
        } catch (_: ParseException) {
            null
        }
    }

    fun header(name: String, lastModifiedMillis: Long, sessionStartMillis: Long?): String {
        if (name !in SIDE_LOGS) return "--- $name ---"
        if (lastModifiedMillis <= 0L) return "--- $name (last modified unknown) ---"
        val modified = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(lastModifiedMillis))
        val before = sessionStartMillis != null && lastModifiedMillis < sessionStartMillis
        return "--- $name (last modified $modified${if (before) ", before the current session" else ""}) ---"
    }
}
