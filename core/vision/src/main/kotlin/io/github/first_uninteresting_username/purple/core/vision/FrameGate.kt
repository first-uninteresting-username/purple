package io.github.first_uninteresting_username.purple.core.vision

import kotlin.math.abs

/**
 * Decides which camera/screen frames go to Live (PLAN.md "`:core:vision`": ~1 fps, skip unchanged
 * frames to save TPM). A frame passes when [minIntervalMs] has passed since the last sent one and
 * it differs from it (mean luma difference of a 16×16 signature ≥ [threshold]), or when
 * [keepAliveMs] passed without sending anything.
 */
class FrameGate(
    private val minIntervalMs: Long = 1000,
    private val threshold: Double = 0.02,
    private val keepAliveMs: Long = 10_000,
) {
    private var lastAt = Long.MIN_VALUE
    private var lastSig: ByteArray? = null

    fun offer(nowMs: Long, signature: ByteArray): Boolean {
        if (lastAt != Long.MIN_VALUE && nowMs - lastAt < minIntervalMs) return false
        val prev = lastSig
        val changed = prev == null || difference(prev, signature) >= threshold
        if (!changed && nowMs - lastAt < keepAliveMs) return false
        lastAt = nowMs
        lastSig = signature
        return true
    }

    fun reset() {
        lastAt = Long.MIN_VALUE
        lastSig = null
    }

    companion object {
        const val SIG = 16

        /** Mean absolute luma difference, 0..1. */
        fun difference(a: ByteArray, b: ByteArray): Double {
            if (a.size != b.size) return 1.0
            var sum = 0L
            for (i in a.indices) sum += abs((a[i].toInt() and 0xff) - (b[i].toInt() and 0xff))
            return sum.toDouble() / (a.size * 255.0)
        }

        /** 16×16 average-luma signature of ARGB pixels. */
        fun signature(argb: IntArray, width: Int, height: Int): ByteArray {
            val out = ByteArray(SIG * SIG)
            for (sy in 0 until SIG) for (sx in 0 until SIG) {
                val x0 = sx * width / SIG; val x1 = maxOf(x0 + 1, (sx + 1) * width / SIG)
                val y0 = sy * height / SIG; val y1 = maxOf(y0 + 1, (sy + 1) * height / SIG)
                var sum = 0L; var n = 0
                var y = y0
                while (y < y1) {
                    var x = x0
                    while (x < x1) {
                        val p = argb[y * width + x]
                        sum += (299 * ((p shr 16) and 0xff) + 587 * ((p shr 8) and 0xff) + 114 * (p and 0xff)) / 1000
                        n++; x += 2
                    }
                    y += 2
                }
                out[sy * SIG + sx] = (sum / maxOf(n, 1)).toInt().toByte()
            }
            return out
        }

        /** Target size keeping aspect ratio so the longer side is ≤ [max]. */
        fun scaled(width: Int, height: Int, max: Int = 768): Pair<Int, Int> {
            val longer = maxOf(width, height)
            if (longer <= max) return width to height
            return (width * max / longer) to (height * max / longer)
        }
    }
}
