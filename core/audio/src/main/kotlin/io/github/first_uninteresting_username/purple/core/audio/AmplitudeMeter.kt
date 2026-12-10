package io.github.first_uninteresting_username.purple.core.audio

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Voice level for the presence shape: RMS of 16-bit little-endian PCM in dBFS, mapped from
 * [FLOOR_DB]..0 dBFS (a full-scale sine is -3 dBFS) to 0..1, then smoothed with a one-pole filter
 * whose time constant (~80 ms, PLAN.md "Visual design") is independent of the chunk size.
 */
class AmplitudeMeter(private val sampleRate: Int, private val timeConstantMs: Int = 80) {
    @Volatile var value: Float = 0f
        private set

    fun update(pcm: ByteArray, length: Int): Float {
        val samples = length / 2
        if (samples == 0) return value
        val dtMs = samples * 1000.0 / sampleRate
        val alpha = (1 - exp(-dtMs / timeConstantMs)).toFloat()
        value += alpha * (level(pcm, length) - value)
        return value
    }

    fun reset() { value = 0f }

    companion object {
        const val FLOOR_DB = -60.0
        /** A full-scale sine's RMS: -3.01 dBFS, treated as the top of the range. */
        private const val CEIL_DB = -3.01

        /** Instant level 0..1 of the first [length] bytes. */
        fun level(pcm: ByteArray, length: Int): Float {
            val samples = minOf(length, pcm.size) / 2
            if (samples == 0) return 0f
            var sum = 0.0
            for (i in 0 until samples) {
                val s = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
                val x = s.toShort() / 32768.0
                sum += x * x
            }
            val rms = sqrt(sum / samples)
            if (rms <= 0.0) return 0f
            val db = 20 * log10(rms)
            return ((db - FLOOR_DB) / (CEIL_DB - FLOOR_DB)).coerceIn(0.0, 1.0).toFloat()
        }
    }
}
