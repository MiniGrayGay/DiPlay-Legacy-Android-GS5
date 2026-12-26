package com.shilapi.xcertplay.media

/**
 * Takes the delay a prompt picked up while the car switched to its guidance mode back out of the
 * pauses ([GuangqiNavigationSource] holds guidance for about half a second then). Without it every
 * switch inside one CarPlay guidance stream adds its wait to all later prompts.
 *
 * Only silence is dropped, only once a pause has lasted [KEEP_PAUSE_MILLIS], and only while more than
 * [TARGET_MILLIS] is waiting to be heard. Speech is never dropped here.
 */
internal class GuidanceCatchUp {
    private var dropped = 0f
    private var pauseMillis = 0f
    val droppedMillis: Long get() = dropped.toLong()

    /**
     * Whether to drop a packet of [packetMillis] that is [audible] or not, with [waitingMillis] of
     * guidance ahead of the listener (track buffer and queue).
     */
    fun drop(waitingMillis: Long, packetMillis: Float, audible: Boolean): Boolean {
        if (audible) {
            pauseMillis = 0f
            return false
        }
        if (pauseMillis < KEEP_PAUSE_MILLIS) {
            pauseMillis += packetMillis
            return false
        }
        if (waitingMillis <= TARGET_MILLIS) return false
        dropped += packetMillis
        return true
    }

    companion object {
        /** The guidance track starts with 128 ms and arrival gaps of 120 ms are common. */
        const val TARGET_MILLIS = 300L
        /** A pause between phrases keeps at least this much. */
        const val KEEP_PAUSE_MILLIS = 200f
    }
}
