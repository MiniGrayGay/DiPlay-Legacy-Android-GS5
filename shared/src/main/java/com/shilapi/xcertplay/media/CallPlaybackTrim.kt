package com.shilapi.xcertplay.media

/**
 * Keeps a call's playback close to real time. The iPhone opens a call with a burst, and a network
 * gap ends in another; what is queued then is never played out, and the caller hears that much delay
 * to the end of the call. Quiet packets are dropped while more than [TARGET_MILLIS] is waiting, and
 * any packet above [MAX_MILLIS].
 *
 * The waiting time is "frames written − playback head". When the call output stops consuming (the
 * head stands still), dropping can never bring that number down: nothing more is written, so every
 * later packet is dropped and the whole call is silent. Trimming therefore only runs while the head
 * has moved within [STALL_MILLIS]; past that every packet is written again and [stallStarted] reports
 * the stall once. A run of drops is also capped at [MAX_CONSECUTIVE_DROP_MILLIS].
 */
internal class CallPlaybackTrim {
    var droppedMillis = 0L
        private set
    /** How many separate times the output stood still while trimming would have run. */
    var stalls = 0
        private set

    private var lastHead = -1L
    private var lastHeadAdvanceMillis = 0L
    private var consecutiveDropMillis = 0L
    private var stalled = false
    private var stallPending = false
    private var stallEndedPendingMillis = -1L

    /**
     * Whether to drop a packet of [packetMillis] whose loudest sample is [peak], with [waitingMillis]
     * ahead of it, the track's playback head at [headFrames], at [nowMillis] on a monotonic clock.
     */
    fun drop(waitingMillis: Long, packetMillis: Long, peak: Int, headFrames: Long, nowMillis: Long): Boolean {
        if (headFrames != lastHead) {
            if (stalled) stallEndedPendingMillis = nowMillis - lastHeadAdvanceMillis
            lastHead = headFrames
            lastHeadAdvanceMillis = nowMillis
            stalled = false
        }
        val wants = waitingMillis > MAX_MILLIS || (waitingMillis > TARGET_MILLIS && peak < QUIET_PEAK)
        if (!wants) {
            consecutiveDropMillis = 0L
            return false
        }
        if (nowMillis - lastHeadAdvanceMillis > STALL_MILLIS) {
            if (!stalled) {
                stalled = true
                stalls++
                stallPending = true
            }
            consecutiveDropMillis = 0L
            return false
        }
        if (consecutiveDropMillis + packetMillis > MAX_CONSECUTIVE_DROP_MILLIS) {
            consecutiveDropMillis = 0L
            return false
        }
        consecutiveDropMillis += packetMillis
        droppedMillis += packetMillis
        return true
    }

    /** True once for each stall, so the renderer can report it with its own state. */
    fun stallStarted(): Boolean = stallPending.also { stallPending = false }

    /**
     * Once for each reported stall, when the head moves again: how long it stood still, in ms.
     * -1 otherwise. Without it a report shows that a call's output stopped, not whether it came back.
     */
    fun stallEndedAfterMillis(): Long = stallEndedPendingMillis.also { stallEndedPendingMillis = -1L }

    companion object {
        /** Calls were seen with arrival gaps of 100 ms, at worst 217. */
        const val TARGET_MILLIS = 160L
        const val MAX_MILLIS = 300L
        /** -36 dBFS. */
        const val QUIET_PEAK = 520
        /** A head that has not moved for this long is not consuming; stop trimming. */
        const val STALL_MILLIS = 500L
        /** At most this much in one run of drops before a packet is written anyway. */
        const val MAX_CONSECUTIVE_DROP_MILLIS = 1_000L
    }
}
