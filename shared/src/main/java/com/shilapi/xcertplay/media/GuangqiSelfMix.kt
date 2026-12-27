package com.shilapi.xcertplay.media

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Guangqi head unit, `docs/SELF_MIX_PLAN.md` stage 2: DiPlay mixes guidance into its own output
 * instead of asking the car for its navigation source 27.
 *
 * The car keeps the DSP in its media mode, so everything DiPlay plays goes through the DSP at the
 * media volume, with the music stream at full scale (0 dB). A prompt should sound as loud as in the
 * car's own navigation mode, where the DSP plays at step 20, or at the media step when that is
 * higher (`DspService.doFadeIn`), and guidance follows the navigation level on the speaker tone curve:
 *
 * ```
 * target = max(DSP[20], DSP[media level]) + tone(navigation level) + trim
 * ```
 *
 * (D4). Two ways there:
 *
 * - The car's main volume is raised for the prompt to the lowest DSP step that reaches the target
 *   ([raisedLevel]), and everything else DiPlay plays is lowered by the same number of dB. Guidance
 *   itself needs no gain above 0 dB. Media 7, navigation 16: step 7 → 12, the rest −10 dB, guidance −1.1 dB.
 * - Where the level cannot be raised, guidance is raised in PCM ([guidanceGainDb]) into
 *   [GuidanceGain]'s limiter. Prompts from the iPhone peak at about −3 dBFS, so above 3 dB the
 *   limiter takes back most of it: in speech samples +8.9 dB sounds about 8 dB louder at best.
 *
 * Navigation level 0 mutes guidance, as in the car.
 *
 * Pure functions only; [GuangqiGuidanceMix] runs it.
 */
object GuangqiSelfMix {
    /** `DspService.DSP_VOLUME_TABLE`: dB for DSP volume steps 0-30. */
    private val DSP_VOLUME_DB = intArrayOf(
        -100, -70, -55, -45, -40, -37, -35, -33, -31, -29, -27, -25, -23, -21, -19, -17,
        -15, -13, -12, -11, -10, -9, -8, -7, -6, -5, -4, -3, -2, -1, 0,
    )

    /** The DSP step `DspService` raises the main volume to while the car's own navigation mode plays. */
    const val DSP_GUIDANCE_LEVEL = 20

    /** Media and navigation levels run 0-30 in `DspManager`. */
    const val MAX_LEVEL = 30

    /** The most guidance is raised in PCM above the music stream; more is only lost in the limiter. */
    const val MAX_GAIN_DB = 12f

    /**
     * The limiter takes loudness back as well as peaks. From this gain up, every dB gets another one
     * of drive, at most [MAX_DRIVE_DB]: measured on speech at 8 kHz, that makes +5 and +7 dB come out
     * as asked and +8.9 dB as about 8, still free of audible distortion.
     */
    const val DRIVE_FROM_DB = 4f
    const val MAX_DRIVE_DB = 5f

    /** Fixed correction to the target, 0 until the car shows a steady difference. */
    const val TRIM_DB = 0f

    /** The limiter keeps peaks below this. Music peaks at full scale too; the resampler does not overshoot. */
    const val LIMIT_DBFS = -0.2f
    const val LIMIT_LOOKAHEAD_MILLIS = 5
    const val LIMIT_RELEASE_MILLIS = 30

    /** D5: music down and back up around a prompt, in steps of [DUCK_STEP_MILLIS]. */
    const val DUCK_DOWN_MILLIS = 300L
    const val DUCK_UP_MILLIS = 500L
    const val DUCK_STEP_MILLIS = 20L

    /** Raising the car's volume: one DSP step (2 dB in the usual range) at a time, this far apart. */
    const val RAISE_STEP_MILLIS = 20L

    /**
     * How much later than DiPlay's own sound the car moves up, and how much earlier it moves down,
     * beside the output's latency (93 ms from the car's HAL, an upper bound). A mismatch is then a
     * dip of a few dB for a moment, not a burst.
     */
    const val RAISE_SLACK_MILLIS = 30L

    /** Float rounding: a DSP step this close below the target reaches it. */
    private const val SAME_DB = 0.05f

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
     * How loud a full-scale prompt comes out of the DSP, in the DSP table's dB; −∞ when guidance is
     * muted (navigation level 0).
     */
    fun targetDb(mediaLevel: Int, navigationLevel: Int, trimDb: Float = TRIM_DB): Float {
        val tone = toneDb(navigationLevel)
        if (tone == Float.NEGATIVE_INFINITY) return tone
        return maxOf(dspDb(DSP_GUIDANCE_LEVEL), dspDb(mediaLevel)) + tone + trimDb
    }

    /** The lowest DSP step, from [mediaLevel] up, at which guidance reaches its target without gain. */
    fun raisedLevel(mediaLevel: Int, navigationLevel: Int, trimDb: Float = TRIM_DB): Int {
        val target = targetDb(mediaLevel, navigationLevel, trimDb)
        var level = mediaLevel.coerceIn(0, MAX_LEVEL)
        while (level < DSP_GUIDANCE_LEVEL && dspDb(level) < target - SAME_DB) level++
        return level
    }

    /** The guidance gain in dB, 0 at most, with the DSP raised to [raisedLevel]; null when muted. */
    fun raisedGainDb(mediaLevel: Int, navigationLevel: Int, raisedLevel: Int, trimDb: Float = TRIM_DB): Float? {
        val target = targetDb(mediaLevel, navigationLevel, trimDb)
        if (target == Float.NEGATIVE_INFINITY) return null
        return (target - dspDb(raisedLevel)).coerceAtMost(0f)
    }

    /**
     * The guidance gain in dB with the DSP left at the media level, at most [MAX_GAIN_DB]; null when
     * guidance is muted.
     */
    fun guidanceGainDb(mediaLevel: Int, navigationLevel: Int, trimDb: Float = TRIM_DB): Float? {
        val target = targetDb(mediaLevel, navigationLevel, trimDb)
        if (target == Float.NEGATIVE_INFINITY) return null
        return (target - dspDb(mediaLevel)).coerceAtMost(MAX_GAIN_DB)
    }

    /** What to add to [gainDb] so that guidance gets that much louder in spite of the limiter. */
    fun driveDb(gainDb: Float): Float = (gainDb - DRIVE_FROM_DB).coerceIn(0f, MAX_DRIVE_DB)

    /** The volume of DiPlay's other sound that makes up for the DSP at [level] instead of [ownLevel]. */
    fun compensation(ownLevel: Int, level: Int): Float =
        if (level <= ownLevel) 1f else linear((dspDb(ownLevel) - dspDb(level)).toFloat())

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
 * Guidance gain and the peak limiter on interleaved PCM16-LE, in place, playing
 * [GuangqiSelfMix.LIMIT_LOOKAHEAD_MILLIS] late. The limiter sees a peak that long before it plays
 * and fades its cut in over that time, so nothing passes [GuangqiSelfMix.LIMIT_DBFS] and the
 * waveform is not bent; the cut then fades out over [GuangqiSelfMix.LIMIT_RELEASE_MILLIS]. It runs
 * only while the gain is above 0 dB. Nothing is allocated per packet. Used on one audio thread.
 *
 * What is still in the delay when a stream ends is not played; guidance streams end in silence.
 */
internal class GuidanceGain(sampleRate: Int, channels: Int) {
    private val channels = channels.coerceAtLeast(1)
    private val ceiling = GuangqiSelfMix.linear(GuangqiSelfMix.LIMIT_DBFS) * FULL_SCALE
    /** Frames between a peak being seen and played. */
    private val lookahead = (sampleRate.coerceAtLeast(1) * GuangqiSelfMix.LIMIT_LOOKAHEAD_MILLIS / 1000).coerceAtLeast(1)
    /** A cut is held, and averaged, over the lookahead and the peak's own frame. */
    private val window = lookahead + 1
    /** Per frame: how much of the limiter's cut is still left after one frame of release. */
    private val release = exp(-1.0 / (GuangqiSelfMix.LIMIT_RELEASE_MILLIS / 1000.0 * sampleRate.coerceAtLeast(1))).toFloat()

    /** Guidance with its gain on it, waiting out the lookahead. */
    private val delay = FloatArray(lookahead * this.channels)
    private var delayAt = 0
    /** False until a gain other than 1 is asked for: before that guidance passes untouched and undelayed. */
    private var delaying = false

    /** Gains that the peaks in the window need, deepest cut first; empty while nothing is too loud. */
    private val peakGains = FloatArray(window)
    private val peakFrames = IntArray(window)
    private var peakFirst = 0
    private var peakCount = 0
    private var frame = 0

    /** The limiter's gain before averaging, 1 when nothing is cut. */
    private var held = 1f
    /** The last [window] values of [held] in 1/65536, and their sum. Whole numbers, so the sum never drifts. */
    private val heldSteps = IntArray(window) { UNITY }
    private var heldAt = 0
    private var heldSum = window * UNITY
    private val perStep = 1f / (window * UNITY.toFloat())

    // For the log: energy of the first channel before and after, and the deepest cut.
    private var energyIn = 0.0
    private var energyOut = 0.0
    private var deepest = 1f

    /**
     * What the gain did since the last call, for the log: how much louder guidance really got
     * (energy after against before) and the limiter's deepest cut. Null when there was no sound.
     */
    fun takeStats(): String? {
        val before = energyIn
        val after = energyOut
        val cut = deepest
        energyIn = 0.0
        energyOut = 0.0
        deepest = 1f
        if (before <= 0.0 || after <= 0.0) return null
        return "%+.1f/%.1f".format(java.util.Locale.US, 10 * log10(after / before), GuangqiSelfMix.decibels(cut))
    }

    /** Multiplies [length] bytes at [offset] by [gain], limited when above 1; silence for 0. */
    fun apply(data: ByteArray, offset: Int, length: Int, gain: Float) {
        if (!delaying) {
            if (gain == 1f) return
            delaying = true
        }
        val channels = channels
        val delay = delay
        val limiting = gain > 1f
        val factor = if (gain > 0f) gain else 0f
        var delayAt = delayAt
        var held = held
        var before = 0f
        var after = 0f
        val end = offset + length - length % (channels * 2)
        var at = offset
        while (at < end) {
            // 1. How far the frame that comes in has to be cut.
            var wanted = 1f
            if (limiting) {
                var peak = 0
                for (c in 0 until channels) {
                    val value = sample(data, at + c * 2)
                    val magnitude = if (value < 0) -value else value
                    if (magnitude > peak) peak = magnitude
                }
                if (peak * factor > ceiling) wanted = ceiling / (peak * factor)
            }
            // 2. The deepest cut in the window, let go slowly, then averaged into a smooth fade.
            val deepestInWindow = window(wanted)
            held = if (deepestInWindow <= held) deepestInWindow else deepestInWindow - (deepestInWindow - held) * release
            if (held > NO_CUT) held = 1f
            if (held < deepest) deepest = held
            val step = (held * UNITY).toInt()
            heldSum += step - heldSteps[heldAt]
            heldSteps[heldAt] = step
            if (++heldAt == window) heldAt = 0
            val cut = heldSum * perStep
            // 3. The frame that is due leaves the delay with that cut, the new one takes its place.
            for (c in 0 until channels) {
                val value = sample(data, at)
                val due = delay[delayAt] * cut
                delay[delayAt] = value * factor
                if (++delayAt == delay.size) delayAt = 0
                val out = (if (due < 0f) due - 0.5f else due + 0.5f).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                data[at] = out.toByte()
                data[at + 1] = (out shr 8).toByte()
                if (c == 0) {
                    before += value.toFloat() * value
                    after += out.toFloat() * out
                }
                at += 2
            }
        }
        this.delayAt = delayAt
        this.held = held
        energyIn += before
        energyOut += after
    }

    /** Adds the gain this frame needs and returns the lowest one still in the window. */
    private fun window(wanted: Float): Float {
        val now = frame++
        if (peakCount > 0 && now - peakFrames[peakFirst] > lookahead) {
            if (++peakFirst == window) peakFirst = 0
            peakCount--
        }
        if (wanted < 1f) {
            // Shallower cuts before this one no longer matter: it is deeper and stays longer.
            while (peakCount > 0 && peakGains[(peakFirst + peakCount - 1) % window] >= wanted) peakCount--
            val last = (peakFirst + peakCount) % window
            peakGains[last] = wanted
            peakFrames[last] = now
            peakCount++
        }
        return if (peakCount > 0) peakGains[peakFirst] else 1f
    }

    private fun sample(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xff) or (data[at + 1].toInt() shl 8)).toShort().toInt()

    private companion object {
        const val FULL_SCALE = 32768f
        const val UNITY = 65536
        /** 0.001 dB: closer to no cut than a sample can show. */
        const val NO_CUT = 0.9999f
    }
}
