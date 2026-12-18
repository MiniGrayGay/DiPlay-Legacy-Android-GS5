package com.shilapi.xcertplay.orchestration

/**
 * Folds high-rate debug lines (periodic iAP2 rx, RTSP /feedback heartbeats) into one count line
 * per window, so they no longer crowd the exported diplay.log. The first message of each key in
 * a run still logs in full, so a new message id is never hidden.
 */
internal class RepetitiveLogFolder(
    private val label: String,
    private val windowMillis: Long = 5_000,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val seen = HashSet<String>()
    private val counts = LinkedHashMap<String, Long>()
    private val maxMs = HashMap<String, Long>()
    private var windowStartMs = 0L

    init { require(windowMillis > 0) }

    /**
     * Returns what to log now: [message] itself the first time [key] is seen, then nothing but a
     * count line once a window has passed. [elapsedMs], when given, is kept as the window maximum.
     */
    @Synchronized fun offer(key: String, message: String, elapsedMs: Long? = null): List<String> {
        if (seen.add(key)) return listOf(message)
        val now = nowMs()
        if (counts.isEmpty()) windowStartMs = now
        counts[key] = (counts[key] ?: 0L) + 1
        if (elapsedMs != null) maxMs[key] = maxOf(maxMs[key] ?: 0L, elapsedMs)
        return if (now - windowStartMs >= windowMillis) listOf(countLine(now)) else emptyList()
    }

    /** The pending count line, if any; for the end of a session. */
    @Synchronized fun flush(): List<String> = if (counts.isEmpty()) emptyList() else listOf(countLine(nowMs()))

    private fun countLine(now: Long): String {
        val line = "$label windowMs=${(now - windowStartMs).coerceAtLeast(0)} " +
            counts.entries.joinToString(" ") { (key, count) ->
                "$key=$count" + (maxMs[key]?.let { " ${key}MaxMs=$it" } ?: "")
            }
        counts.clear()
        maxMs.clear()
        windowStartMs = now
        return line
    }

    companion object {
        private val BARE_IAP_RX = Regex("iap2 rx=(0x[0-9a-f]{4})")

        /** The message id of a forwarded iAP2 frame logged without a name, else null. */
        fun bareIapRxId(message: String): String? = BARE_IAP_RX.matchEntire(message)?.groupValues?.get(1)
    }
}
