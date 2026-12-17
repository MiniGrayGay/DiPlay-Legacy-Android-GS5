package com.shilapi.xcertplay.media

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Guangqi head unit, `docs/SELF_MIX_PLAN.md` stage 2: DiPlay mixes guidance into its own output
 * instead of asking the car for its navigation source 27.
 *
 * The car keeps the DSP in its media mode, so everything DiPlay plays goes through the DSP at the
 * media volume, with the music stream at full scale (0 dB). To sound as loud as the car's own
 * navigation mode, where the DSP sits at a fixed step 20 and guidance follows the navigation level
 * on the speaker tone curve, guidance is multiplied in PCM by
 *
 * ```
 * gain = DSP[20] + tone(navigation level) + trim − DSP[media level]
 * ```
 *
 * (D4). Media 10, navigation 15 gives +2.0 dB; media 20 gives −15 dB; media 5 gives +12 dB, the
 * most allowed. Navigation level 0 mutes guidance, as in the car. Above 0 dB a limiter keeps peaks
 * at −1 dBFS and recovers in 100 ms. That the car's guidance also passes the DSP at step 20 is an
 * assumption, to be compared by ear with the car's navigation mode.
 *
 * Pure functions only; [GuangqiGuidanceMix] runs it.
 */
object GuangqiSelfMix {
    /** `DspService.DSP_VOLUME_TABLE`: dB for DSP volume steps 0-30. */
    private val DSP_VOLUME_DB = intArrayOf(
        -100, -70, -55, -45, -40, -37, -35, -33, -31, -29, -27, -25, -23, -21, -19, -17,
        -15, -13, -12, -11, -10, -9, -8, -7, -6, -5, -4, -3, -2, -1, 0,
    )

    /** The DSP step `DspService` holds while the car's own navigation mode plays. */
    const val DSP_GUIDANCE_LEVEL = 20

    /** Media and navigation levels run 0-30 in `DspManager`. */
    const val MAX_LEVEL = 30

    /** The most guidance is raised above the music stream; more would only clip. */
    const val MAX_GAIN_DB = 12f

    /** Fixed correction to the target, 0 until the car shows a steady difference. */
    const val TRIM_DB = 0f

    /** The limiter keeps peaks below this: −1 dBFS. */
    const val LIMIT_DBFS = -1f
    const val LIMIT_RELEASE_MILLIS = 100

    /** D5: music down and back up around a prompt, in steps of [DUCK_STEP_MILLIS]. */
    const val DUCK_DOWN_MILLIS = 300L
    const val DUCK_UP_MILLIS = 500L
    const val DUCK_STEP_MILLIS = 20L

    /**
     * AOSP 4.4 `sSpeakerSonificationVolumeCurve`, which this ROM's unchanged `audio_policy.default.so`
     * uses for the navigation stream (5) on the speaker: volume position 0-100 to dB.
     */
    private val TONE_POINTS = intArrayOf(1, 33, 66, 100)
    private val TONE_DB = floatArrayOf(-29.7f, -20.1f, -10.2f, 0f)

    /** dB of DSP step [level], 0-30. */
    fun dspDb(level: Int): Int = DSP_VOLUME_DB[level.coerceIn(0, DSP_VOLUME_DB.lastIndex)]

    /** dB of navigation level [level] of [maxLevel] on the tone curve; −∞ for 0. */
    fun toneDb(level: Int, maxLevel: Int = MAX_LEVEL): Float {
        if (level <= 0 || maxLevel <= 0) return Float.NEGATIVE_INFINITY
        // As AudioPolicyManagerBase.volIndexToAmpl: (1 + 100 - 1) * index / max.
        val position = (1 + TONE_POINTS.last() - TONE_POINTS.first()) * level.coerceAtMost(maxLevel) / maxLevel
        if (position < TONE_POINTS.first()) return Float.NEGATIVE_INFINITY
        val segment = when {
            position < TONE_POINTS[1] -> 0
            position < TONE_POINTS[2] -> 1
            else -> 2
        }
        return TONE_DB[segment] + (position - TONE_POINTS[segment]) *
            (TONE_DB[segment + 1] - TONE_DB[segment]) / (TONE_POINTS[segment + 1] - TONE_POINTS[segment])
    }

    /**
     * The guidance gain in dB for these car levels, at most [MAX_GAIN_DB]; null when guidance is
     * muted (navigation level 0).
     */
    fun guidanceGainDb(mediaLevel: Int, navigationLevel: Int, trimDb: Float = TRIM_DB): Float? {
        val tone = toneDb(navigationLevel)
        if (tone == Float.NEGATIVE_INFINITY) return null
        val target = dspDb(DSP_GUIDANCE_LEVEL) + tone + trimDb
        return (target - dspDb(mediaLevel)).coerceAtMost(MAX_GAIN_DB)
    }

    /** Linear amplitude of [db]; 0 for −∞. */
    fun linear(db: Float): Float = if (db == Float.NEGATIVE_INFINITY) 0f else 10f.pow(db / 20f)

    /** dB of linear amplitude [gain]; −∞ for 0. */
    fun decibels(gain: Float): Float = if (gain <= 0f) Float.NEGATIVE_INFINITY else 20f * log10(gain)

    /**
     * Music volumes from [from] to [to] over [millis], one per [DUCK_STEP_MILLIS], ending on [to].
     * Equal steps in dB, so the fade sounds even; linear when either end is silent.
     */
    fun rampSteps(from: Float, to: Float, millis: Long, stepMillis: Long = DUCK_STEP_MILLIS): List<Float> {
        val count = (millis / stepMillis).toInt().coerceAtLeast(1)
        if (from == to) return listOf(to)
        val logScale = from > 0f && to > 0f
        return (1..count).map { step ->
            val t = step.toFloat() / count
            when {
                step == count -> to
                logScale -> linear(decibels(from) + (decibels(to) - decibels(from)) * t)
                else -> from + (to - from) * t
            }
        }
    }
}

/**
 * Guidance gain and the −1 dBFS limiter on interleaved PCM16-LE, in place. The limiter only runs
 * while the gain is above 0 dB: an instant cut on a peak that would pass [GuangqiSelfMix.LIMIT_DBFS],
 * then back up over [GuangqiSelfMix.LIMIT_RELEASE_MILLIS]. Used on one audio thread.
 */
internal class GuidanceGain(sampleRate: Int, channels: Int) {
    private val channels = channels.coerceAtLeast(1)
    private val ceiling = GuangqiSelfMix.linear(GuangqiSelfMix.LIMIT_DBFS) * FULL_SCALE
    /** Per frame: how much of the limiter's cut is still left after one frame of release. */
    private val release = exp(-1.0 / (GuangqiSelfMix.LIMIT_RELEASE_MILLIS / 1000.0 * sampleRate.coerceAtLeast(1))).toFloat()
    /** The limiter's own gain, 1 when nothing is cut. */
    private var limiter = 1f

    /** Frames the limiter cut since the last [takeLimitedFrames]; for the log. */
    private var limitedFrames = 0

    fun reset() {
        limiter = 1f
        limitedFrames = 0
    }

    fun takeLimitedFrames(): Int = limitedFrames.also { limitedFrames = 0 }

    /** Multiplies [length] bytes at [offset] by [gain]; silence for 0. */
    fun apply(data: ByteArray, offset: Int, length: Int, gain: Float) {
        if (gain == 1f && limiter == 1f) return
        val frameBytes = channels * 2
        val end = offset + length - length % frameBytes
        var frame = offset
        while (frame < end) {
            if (gain <= 0f) {
                for (i in frame until frame + frameBytes) data[i] = 0
                frame += frameBytes
                continue
            }
            var applied = gain
            if (gain > 1f) {
                var peak = 0
                for (c in 0 until channels) {
                    val magnitude = abs(sample(data, frame + c * 2))
                    if (magnitude > peak) peak = magnitude
                }
                val wanted = if (peak * gain > ceiling) ceiling / (peak * gain) else 1f
                limiter = if (wanted < limiter) wanted else wanted - (wanted - limiter) * release
                if (wanted < 1f) limitedFrames++
                applied = gain * limiter
            } else {
                limiter = 1f
            }
            for (c in 0 until channels) {
                val at = frame + c * 2
                val scaled = Math.round(sample(data, at) * applied).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                data[at] = scaled.toByte()
                data[at + 1] = (scaled shr 8).toByte()
            }
            frame += frameBytes
        }
    }

    private fun sample(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xff) or (data[at + 1].toInt() shl 8)).toShort().toInt()

    private companion object {
        const val FULL_SCALE = 32768f
    }
}
