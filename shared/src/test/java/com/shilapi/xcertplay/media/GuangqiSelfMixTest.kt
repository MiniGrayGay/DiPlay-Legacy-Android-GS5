package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GuangqiSelfMixTest {
    @Test
    fun planExamples() {
        // docs/SELF_MIX_PLAN.md D4.
        assertEquals(2.0f, GuangqiSelfMix.guidanceGainDb(mediaLevel = 10, navigationLevel = 15)!!, 0.05f)
        assertEquals(-15.0f, GuangqiSelfMix.guidanceGainDb(mediaLevel = 20, navigationLevel = 15)!!, 0.05f)
        assertEquals(12.0f, GuangqiSelfMix.guidanceGainDb(mediaLevel = 5, navigationLevel = 15)!!, 0.05f)
    }

    @Test
    fun aboveTheCarsNavigationStepGuidanceFollowsTheMediaLevel() {
        // DspService leaves the main volume alone when media is at 20 or more.
        assertEquals(-15.0f, GuangqiSelfMix.guidanceGainDb(mediaLevel = 25, navigationLevel = 15)!!, 0.05f)
        assertEquals(25, GuangqiSelfMix.raisedLevel(25, 30))
        assertEquals(0f, GuangqiSelfMix.raisedGainDb(25, 30, 25)!!, 0.05f)
    }

    @Test
    fun navigationLevelZeroMutes() {
        assertNull(GuangqiSelfMix.guidanceGainDb(mediaLevel = 10, navigationLevel = 0))
        assertNull(GuangqiSelfMix.raisedGainDb(10, 0, 10))
        assertEquals(10, GuangqiSelfMix.raisedLevel(10, 0))
    }

    @Test
    fun theCarIsRaisedToTheFirstStepThatNeedsNoGain() {
        // The 2026-12-27 drive: navigation 16, media 7 and 8, target -24.1 dB.
        for (media in 7..11) {
            assertEquals(12, GuangqiSelfMix.raisedLevel(media, 16))
            assertEquals(-1.1f, GuangqiSelfMix.raisedGainDb(media, 16, 12)!!, 0.05f)
        }
        // The target is met exactly: no step more for a rounding error.
        assertEquals(11, GuangqiSelfMix.raisedLevel(7, 15))
        // Loud enough already: the car stays, guidance is lowered.
        assertEquals(15, GuangqiSelfMix.raisedLevel(15, 16))
        assertEquals(-7.1f, GuangqiSelfMix.raisedGainDb(15, 16, 15)!!, 0.05f)
    }

    @Test
    fun raisedGuidanceIsAsLoudAsInTheCarsNavigationModeAndNeverRaisedInPcm() {
        for (media in 0..30) for (navi in 1..30) {
            val level = GuangqiSelfMix.raisedLevel(media, navi)
            val gain = GuangqiSelfMix.raisedGainDb(media, navi, level)!!
            assertTrue(level in media..maxOf(media, GuangqiSelfMix.DSP_GUIDANCE_LEVEL))
            assertTrue(gain <= 0f)
            assertEquals(maxOf(GuangqiSelfMix.dspDb(20), GuangqiSelfMix.dspDb(media)) + GuangqiSelfMix.toneDb(navi),
                GuangqiSelfMix.dspDb(level) + gain, 0.06f)
        }
    }

    @Test
    fun theRestOfTheSoundComesDownByWhatTheCarGoesUp() {
        for (media in 0..20) for (level in media..20) {
            assertEquals(GuangqiSelfMix.dspDb(media).toFloat(),
                GuangqiSelfMix.dspDb(level) + GuangqiSelfMix.decibels(GuangqiSelfMix.compensation(media, level)), 0.01f)
        }
        assertEquals(1f, GuangqiSelfMix.compensation(10, 10), 0f)
        assertEquals("never louder than full", 1f, GuangqiSelfMix.compensation(12, 7), 0f)
    }

    @Test
    fun theLimiterIsDrivenOnlyByLargeGains() {
        assertEquals(0f, GuangqiSelfMix.driveDb(-10f), 0f)
        assertEquals(0f, GuangqiSelfMix.driveDb(4f), 0f)
        assertEquals(2.9f, GuangqiSelfMix.driveDb(6.9f), 0.001f)
        assertEquals(5f, GuangqiSelfMix.driveDb(12f), 0f)
    }

    @Test
    fun gainNeverAboveTwelveDecibels() {
        for (media in 0..30) for (navi in 1..30) {
            assertTrue(GuangqiSelfMix.guidanceGainDb(media, navi)!! <= GuangqiSelfMix.MAX_GAIN_DB)
        }
    }

    @Test
    fun toneCurveEndsAndMiddle() {
        assertEquals(0f, GuangqiSelfMix.toneDb(30), 0.01f)
        assertEquals(-15.0f, GuangqiSelfMix.toneDb(15), 0.05f)
        assertEquals(Float.NEGATIVE_INFINITY, GuangqiSelfMix.toneDb(0), 0f)
    }

    @Test
    fun trimMovesTheTarget() {
        assertEquals(5.0f, GuangqiSelfMix.guidanceGainDb(10, 15, trimDb = 3f)!!, 0.05f)
    }

    @Test
    fun rampEndsOnTargetInEvenDecibelSteps() {
        val down = GuangqiSelfMix.rampSteps(1f, GuangqiSelfMix.linear(-6f), 300L)
        assertEquals(15, down.size)
        assertEquals(GuangqiSelfMix.linear(-6f), down.last(), 0f)
        assertEquals(-0.4f, GuangqiSelfMix.decibels(down.first()), 0.01f)
        val up = GuangqiSelfMix.rampSteps(GuangqiSelfMix.linear(-6f), 1f, 500L)
        assertEquals(25, up.size)
        assertEquals(1f, up.last(), 0f)
        assertEquals(listOf(1f), GuangqiSelfMix.rampSteps(1f, 1f, 300L))
    }

    @Test
    fun nothingPassesTheLimit() {
        val ceiling = GuangqiSelfMix.linear(GuangqiSelfMix.LIMIT_DBFS) * 32768f
        val random = java.util.Random(1)
        for (rate in listOf(8_000, 44_100)) {
            val gain = GuidanceGain(rate, channels = 2)
            // Noise with single full-scale peaks out of quiet: the hardest case for a limiter.
            val pcm = stereo(List(rate) { if (random.nextInt(200) == 0) 32_767 else (random.nextGaussian() * 3_000).toInt().coerceIn(-32_768, 32_767) })
            packets(pcm, 240) { data, offset, length -> gain.apply(data, offset, length, GuangqiSelfMix.linear(17f)) }
            assertTrue(samples(pcm).all { abs(it) <= ceiling + 1 })
        }
    }

    @Test
    fun theCutIsInPlaceBeforeThePeakPlaysAndFadesInSmoothly() {
        val rate = 8_000
        val gain = GuidanceGain(rate, channels = 1)
        val delay = rate * GuangqiSelfMix.LIMIT_LOOKAHEAD_MILLIS / 1000
        val pcm = mono(List(400) { if (it == 200) 32_000 else 4_000 })
        gain.apply(pcm, 0, pcm.size, 2f)
        val out = samples(pcm)
        assertEquals("the peak plays one lookahead later, at the limit",
            GuangqiSelfMix.linear(GuangqiSelfMix.LIMIT_DBFS) * 32768f, out[200 + delay].toFloat(), 3f)
        assertEquals("untouched until the peak is seen", 8_000, out[199])
        // The level around it bends by at most one window's share per sample, not in one jump.
        for (i in 200 until 200 + delay) assertTrue(out[i] <= out[i - 1] && out[i - 1] - out[i] < 8_000 / delay)
    }

    @Test
    fun quietGuidanceIsRaisedByTheFullGainAndDelayed() {
        val gain = GuidanceGain(sampleRate = 44_100, channels = 2)
        val pcm = stereo(List(1_000) { 1_000 })
        packets(pcm, 60) { data, offset, length -> gain.apply(data, offset, length, GuangqiSelfMix.linear(6f)) }
        val delay = 44_100 * GuangqiSelfMix.LIMIT_LOOKAHEAD_MILLIS / 1000
        val out = samples(pcm)
        assertTrue(out.take(delay * 2).all { it == 0 })
        assertTrue(out.drop(delay * 2).all { abs(it - 1_995) <= 1 })
        assertTrue(gain.takeStats()!!.endsWith("/0.0"))
        assertNull("nothing since", gain.takeStats())
    }

    @Test
    fun limiterRecoversAfterAPeak() {
        val gain = GuidanceGain(sampleRate = 8_000, channels = 1)
        val loud = mono(List(80) { 30_000 })
        gain.apply(loud, 0, loud.size, 2f)
        // Five release times later: the full gain again.
        val quiet = mono(List(8 * 5 * GuangqiSelfMix.LIMIT_RELEASE_MILLIS + 200) { 1_000 })
        gain.apply(quiet, 0, quiet.size, 2f)
        assertEquals(2_000.0, samples(quiet).last().toDouble(), 20.0)
    }

    @Test
    fun attenuationIsNotLimitedAndZeroIsSilence() {
        val gain = GuidanceGain(sampleRate = 1_000, channels = 1)
        val pcm = mono(List(20) { if (it % 2 == 0) 32_767 else -32_768 })
        gain.apply(pcm, 0, pcm.size, 0.5f)
        val delay = GuangqiSelfMix.LIMIT_LOOKAHEAD_MILLIS
        samples(pcm).drop(delay).forEach { assertEquals(16_384.0, abs(it).toDouble(), 1.0) }
        val muted = mono(List(20) { 32_000 })
        gain.apply(muted, 0, muted.size, 0f)
        assertTrue(samples(muted).drop(delay).all { it == 0 })
    }

    @Test
    fun guidanceWithoutGainPassesUntouched() {
        val gain = GuidanceGain(sampleRate = 8_000, channels = 1)
        val pcm = mono(listOf(1, -2, 32_767, -32_768))
        gain.apply(pcm, 0, pcm.size, 1f)
        assertEquals(listOf(1, -2, 32_767, -32_768), samples(pcm))
    }

    /** In packets of [bytes], as the iPhone sends them; the last one shorter. */
    private fun packets(pcm: ByteArray, bytes: Int, block: (ByteArray, Int, Int) -> Unit) {
        var at = 0
        while (at < pcm.size) {
            block(pcm, at, minOf(bytes, pcm.size - at))
            at += bytes
        }
    }

    private fun stereo(values: List<Int>) = mono(values.flatMap { listOf(it, it) })

    private fun mono(values: List<Int>) = ByteArray(values.size * 2).also { out ->
        values.forEachIndexed { i, v ->
            out[i * 2] = v.toByte()
            out[i * 2 + 1] = (v shr 8).toByte()
        }
    }

    private fun samples(data: ByteArray) = (0 until data.size / 2).map {
        ((data[it * 2].toInt() and 0xff) or (data[it * 2 + 1].toInt() shl 8)).toShort().toInt()
    }
}
