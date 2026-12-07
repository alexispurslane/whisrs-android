package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioMeterTest {

    private fun encodeSamples(vararg samples: Short): ByteArray {
        val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) buf.putShort(s)
        return buf.array()
    }

    @Test
    fun computesZeroRmsForSilenceAndEmptyBuffers() {
        assertEquals(0f, AudioMeter.computeRms(ByteArray(0)), 1e-6f)
        assertEquals(0f, AudioMeter.computeRms(ByteArray(1)), 1e-6f)
        assertEquals(0f, AudioMeter.computeRms(ByteArray(320)), 1e-6f)
    }

    @Test
    fun computesHalfScaleRmsForConstantHalfAmplitude() {
        val half = ShortArray(100) { 16384 }
        val rms = AudioMeter.computeRms(encodeSamples(*half))
        assertEquals(0.5f, rms, 0.002f)
    }

    @Test
    fun respectsExplicitByteLengthParameter() {
        val pcm = encodeSamples(0, 0, 32767, 32767)
        assertEquals(0f, AudioMeter.computeRms(pcm, length = 4), 1e-6f)
    }

    @Test
    fun mapsVisualLevelMonotonicallyWithinUnitRange() {
        val silent = AudioMeter.normalizeVisualLevel(0f)
        val quiet = AudioMeter.normalizeVisualLevel(0.01f)
        val speech = AudioMeter.normalizeVisualLevel(0.12f)
        val loud = AudioMeter.normalizeVisualLevel(0.8f)
        assertEquals(0f, silent, 1e-6f)
        assertTrue(quiet < speech)
        assertTrue(speech < loud)
        assertTrue(loud <= 1f)
    }
}
