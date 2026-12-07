package dev.alexispurslane.whisrs.core

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Pure PCM16 amplitude measurement and perceptual bar-level scaling for the voice strip.
 */
object AudioMeter {

    /** Normalized RMS level above which an audio chunk counts as active speech for auto-stop. */
    const val SPEECH_RMS_THRESHOLD: Float = 0.015f

    private const val SILENCE_FLOOR_RMS = 0.002f
    private const val FULL_SCALE_RMS = 0.35f

    /**
     * Computes normalized root-mean-square amplitude in `0f..1f` over the first [length] bytes
     * of signed 16-bit little-endian mono PCM.
     */
    fun computeRms(pcm16Le: ByteArray, length: Int = pcm16Le.size): Float {
        val usableBytes = length.coerceIn(0, pcm16Le.size) and 1.inv()
        if (usableBytes == 0) return 0f

        var sumSquares = 0.0
        var offset = 0
        while (offset < usableBytes) {
            val lo = pcm16Le[offset].toInt() and 0xFF
            val hi = pcm16Le[offset + 1].toInt()
            val sample = (hi shl 8) or lo
            val normalized = sample / 32768.0
            sumSquares += normalized * normalized
            offset += 2
        }
        val sampleCount = usableBytes / 2
        return sqrt(sumSquares / sampleCount).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Maps normalized linear [rms] onto a perceptual `0f..1f` visual level using logarithmic scaling.
     */
    fun normalizeVisualLevel(rms: Float): Float {
        if (rms <= SILENCE_FLOOR_RMS) return 0f
        val clamped = rms.coerceAtMost(FULL_SCALE_RMS)
        val level = (ln(clamped / SILENCE_FLOOR_RMS) / ln(FULL_SCALE_RMS / SILENCE_FLOOR_RMS)).toFloat()
        return level.coerceIn(0f, 1f)
    }
}
