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
    fun navigationLevelZeroMutes() {
        assertNull(GuangqiSelfMix.guidanceGainDb(mediaLevel = 10, navigationLevel = 0))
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
    fun limiterKeepsPeaksBelowMinusOneDbfs() {
        val gain = GuidanceGain(sampleRate = 44_100, channels = 2)
        val pcm = stereo(List(4_410) { if (it % 2 == 0) 30_000 else -30_000 })
        gain.apply(pcm, 0, pcm.size, GuangqiSelfMix.linear(12f))
        val ceiling = GuangqiSelfMix.linear(GuangqiSelfMix.LIMIT_DBFS) * 32768f
        assertTrue(samples(pcm).all { abs(it) <= ceiling + 1 })
        assertTrue(gain.takeLimitedFrames() > 0)
    }

    @Test
    fun quietGuidanceIsRaisedByTheFullGain() {
        val gain = GuidanceGain(sampleRate = 44_100, channels = 2)
        val pcm = stereo(List(100) { 1_000 })
        gain.apply(pcm, 0, pcm.size, GuangqiSelfMix.linear(6f))
        assertTrue(samples(pcm).all { abs(it - 1_995) <= 1 })
        assertEquals(0, gain.takeLimitedFrames())
    }

    @Test
    fun limiterRecoversAfterAPeak() {
        val gain = GuidanceGain(sampleRate = 1_000, channels = 1)
        val loud = mono(List(10) { 30_000 })
        gain.apply(loud, 0, loud.size, 2f)
        // 500 ms later, five release time constants: nearly the full gain again.
        val quiet = mono(List(500) { 1_000 })
        gain.apply(quiet, 0, quiet.size, 2f)
        assertEquals(2_000.0, samples(quiet).last().toDouble(), 20.0)
    }

    @Test
    fun attenuationAndMuteAreNotLimited() {
        val gain = GuidanceGain(sampleRate = 44_100, channels = 1)
        val pcm = mono(listOf(32_000, -32_000))
        gain.apply(pcm, 0, pcm.size, 0.5f)
        assertEquals(listOf(16_000, -16_000), samples(pcm))
        gain.apply(pcm, 0, pcm.size, 0f)
        assertEquals(listOf(0, 0), samples(pcm))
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
