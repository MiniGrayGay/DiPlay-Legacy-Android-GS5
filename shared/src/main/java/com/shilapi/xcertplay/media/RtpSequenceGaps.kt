package com.shilapi.xcertplay.media

import java.util.concurrent.atomic.AtomicLong

/**
 * Per-stream loss as the renderer sees it, for the audio stats line. There is no packet loss
 * concealment yet, so every missing sequence number is a frame skipped outright: the listener
 * hears a jump, not a patched-over gap. Late or duplicate packets are counted separately.
 *
 * [onPacket] runs on the UDP receive thread; [takeSkipped] and [takeLate] on the audio worker.
 */
internal class RtpSequenceGaps(private val maxForwardGap: Int = 3_000) {
    private var last = -1
    private val skipped = AtomicLong()
    private val late = AtomicLong()

    fun onPacket(rtp: ByteArray) {
        if (rtp.size < 4) return
        onSequence(((rtp[2].toInt() and 0xff) shl 8) or (rtp[3].toInt() and 0xff))
    }

    fun onSequence(seq: Int) {
        val previous = last
        if (previous < 0) {
            last = seq
            return
        }
        val delta = (seq - previous) and 0xffff
        when {
            delta == 0 || delta >= 0x8000 -> late.incrementAndGet()
            else -> {
                // A jump of about a minute or more is a sender restart, not loss.
                if (delta - 1 <= maxForwardGap) skipped.addAndGet((delta - 1).toLong())
                last = seq
            }
        }
    }

    fun takeSkipped(): Long = skipped.getAndSet(0)
    fun takeLate(): Long = late.getAndSet(0)
}
