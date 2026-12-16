package com.shilapi.xcertplay.media

/**
 * Stream time measured on the RTP timestamp clock.
 *
 * The RTP clock is not always the decode rate: Opus is decoded at 48 kHz, but audioFormat
 * 0x10000000 and 0x20000000 count their timestamps at 16 and 24 kHz. Measuring those timestamps
 * against 48 kHz made a 1.8 s call backlog look like 600 ms, so the latency trim never fired.
 */
internal object RtpClock {
    /** The rate to measure RTP timestamps with: [rtpClockRate] when known, else the decode rate. */
    fun rate(rtpClockRate: Int, sampleRate: Int): Int = if (rtpClockRate > 0) rtpClockRate else sampleRate

    /** Milliseconds from [fromSample] to [toSample]; the Int subtraction keeps 32-bit wraparound. */
    fun spanMillis(fromSample: Int, toSample: Int, clockRate: Int): Long =
        if (clockRate <= 0) 0L else (toSample - fromSample).toLong() * 1_000L / clockRate

    /** A timestamp as unsigned 32-bit ticks, in microseconds. */
    fun timestampUs(sample: Int, clockRate: Int): Long =
        if (clockRate <= 0) 0L else (sample.toLong() and 0xffff_ffffL) * 1_000_000L / clockRate
}
