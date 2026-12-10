package io.github.first_uninteresting_username.purple.core.audio

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Test

class AmplitudeMeterTest {
    /** 16-bit little-endian sine at [peak] (0..1 of full scale). */
    private fun sine(ms: Int, peak: Double, rate: Int = 16_000): ByteArray {
        val n = rate * ms / 1000
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val s = (sin(2 * PI * 440 * i / rate) * peak * Short.MAX_VALUE).toInt()
            out[2 * i] = (s and 0xff).toByte()
            out[2 * i + 1] = (s shr 8).toByte()
        }
        return out
    }

    @Test fun `silence is zero`() {
        assertThat(AmplitudeMeter.level(ByteArray(640), 640)).isEqualTo(0f)
    }

    @Test fun `full scale is close to one and quieter is lower`() {
        val loud = AmplitudeMeter.level(sine(20, 1.0), 640)
        val quiet = AmplitudeMeter.level(sine(20, 0.01), 640)
        assertThat(loud).isWithin(0.06f).of(1f)
        assertThat(quiet).isGreaterThan(0f)
        assertThat(quiet).isLessThan(loud)
    }

    @Test fun `below the floor is zero`() {
        // -70 dBFS peak is below the -60 dBFS floor.
        assertThat(AmplitudeMeter.level(sine(20, 0.0003), 640)).isEqualTo(0f)
    }

    @Test fun `level only reads the given length`() {
        val buf = sine(20, 1.0)
        assertThat(AmplitudeMeter.level(buf, 0)).isEqualTo(0f)
    }

    @Test fun `smoothing reaches about 63 percent after one time constant`() {
        val m = AmplitudeMeter(sampleRate = 16_000, timeConstantMs = 80)
        val chunk = sine(20, 1.0)
        val target = AmplitudeMeter.level(chunk, chunk.size)
        repeat(4) { m.update(chunk, chunk.size) } // 80 ms
        assertThat(m.value).isWithin(0.03f).of(target * 0.632f)
    }

    @Test fun `smoothing is frame-size independent`() {
        val a = AmplitudeMeter(sampleRate = 16_000, timeConstantMs = 80)
        val b = AmplitudeMeter(sampleRate = 16_000, timeConstantMs = 80)
        val ten = sine(10, 0.5)
        val forty = sine(40, 0.5)
        repeat(4) { a.update(ten, ten.size) }
        b.update(forty, forty.size)
        assertThat(a.value).isWithin(0.03f).of(b.value)
    }

    @Test fun `reset drops to zero`() {
        val m = AmplitudeMeter(sampleRate = 16_000)
        val c = sine(40, 1.0)
        m.update(c, c.size)
        m.reset()
        assertThat(m.value).isEqualTo(0f)
    }
}
