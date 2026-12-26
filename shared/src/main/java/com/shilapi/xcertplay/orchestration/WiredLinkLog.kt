package com.shilapi.xcertplay.orchestration

/**
 * The wired iAP2 link in the session log. One line per frame made up three quarters of diplay.log, so
 * only the first [FULL_FRAMES] frames each way (the handshake), slow writes and failed writes are
 * logged one by one; the rest become one line every [windowMillis].
 *
 * A write that never returns has no line of its own any more: the count line, which reads keep
 * producing, shows it as `txPendingMs`.
 */
internal class WiredLinkLog(
    private val windowMillis: Long = 5_000,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit,
) {
    private var rxTotal = 0L
    private var txTotal = 0L
    private var rxFrames = 0
    private var rxBytes = 0L
    private var txFrames = 0
    private var txBytes = 0L
    private var txMaxMs = 0L
    private var lastRx = "none"
    private var lastTx = "none"
    private var txStartedMs = -1L
    private var windowStartMs = nowMs()

    @Synchronized fun writeStarted(bytes: ByteArray) {
        txStartedMs = nowMs()
        txTotal++
        lastTx = summary(bytes)
        if (txTotal <= FULL_FRAMES) log("wired link TX begin $lastTx")
    }

    @Synchronized fun writeEnded(bytes: ByteArray, completed: Boolean) {
        val elapsed = (nowMs() - txStartedMs).coerceAtLeast(0)
        txStartedMs = -1L
        txFrames++
        txBytes += bytes.size
        txMaxMs = maxOf(txMaxMs, elapsed)
        when {
            !completed -> log("wired link TX failed ms=$elapsed ${summary(bytes)}")
            txTotal <= FULL_FRAMES -> log("wired link TX completed bytes=${bytes.size}")
            elapsed >= SLOW_WRITE_MILLIS -> log("wired link TX slow ms=$elapsed ${summary(bytes)}")
        }
        countIfDue()
    }

    /** After every read, also one that timed out ([bytes] null), so the count line keeps coming. */
    @Synchronized fun read(bytes: ByteArray?) {
        if (bytes != null) {
            rxTotal++
            rxFrames++
            rxBytes += bytes.size
            lastRx = summary(bytes)
            if (rxTotal <= FULL_FRAMES) log("wired link RX $lastRx")
        }
        countIfDue()
    }

    /** The counts not logged yet; for the end of the link. */
    @Synchronized fun finish() = count(nowMs())

    private fun countIfDue() {
        val now = nowMs()
        if (now - windowStartMs >= windowMillis) count(now)
    }

    private fun count(now: Long) {
        val pending = txStartedMs >= 0
        if (rxFrames > 0 || txFrames > 0 || pending) {
            log("wired link windowMs=${now - windowStartMs} rx=$rxFrames rxBytes=$rxBytes tx=$txFrames txBytes=$txBytes " +
                "txMaxMs=$txMaxMs " + (if (pending) "txPendingMs=${now - txStartedMs} " else "") +
                "lastRx=[$lastRx] lastTx=[$lastTx]")
        }
        rxFrames = 0
        rxBytes = 0
        txFrames = 0
        txBytes = 0
        txMaxMs = 0
        windowStartMs = now
    }

    companion object {
        const val FULL_FRAMES = 40L
        const val SLOW_WRITE_MILLIS = 250L

        /** Packet header only, never certificate or challenge data. */
        fun summary(bytes: ByteArray): String {
            if (bytes.size < 9 || bytes[0].toInt() and 0xff != 0xff ||
                bytes[1].toInt() and 0xff != 0x5a) return "bytes=${bytes.size}"
            fun value(index: Int) = bytes[index].toInt() and 0xff
            return "bytes=${bytes.size} length=${(value(2) shl 8) or value(3)} " +
                "flags=${value(4)} seq=${value(5)} ack=${value(6)} session=${value(7)}"
        }
    }
}
