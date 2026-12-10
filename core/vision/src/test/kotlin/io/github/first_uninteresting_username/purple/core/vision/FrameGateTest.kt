package io.github.first_uninteresting_username.purple.core.vision

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FrameGateTest {
    private fun sig(v: Int) = ByteArray(256) { v.toByte() }

    @Test fun `at most one frame per second`() {
        val g = FrameGate()
        assertThat(g.offer(0, sig(10))).isTrue()
        assertThat(g.offer(500, sig(200))).isFalse()
        assertThat(g.offer(1000, sig(200))).isTrue()
    }

    @Test fun `unchanged frames are skipped until the keep-alive`() {
        val g = FrameGate()
        assertThat(g.offer(0, sig(10))).isTrue()
        assertThat(g.offer(2000, sig(11))).isFalse()
        assertThat(g.offer(9000, sig(10))).isFalse()
        assertThat(g.offer(10_000, sig(10))).isTrue()
    }

    @Test fun `signature averages luma per cell`() {
        val white = IntArray(64 * 32) { 0xffffffff.toInt() }
        assertThat(FrameGate.signature(white, 64, 32).all { (it.toInt() and 0xff) == 255 }).isTrue()
        val black = IntArray(64 * 32) { 0xff000000.toInt() }
        assertThat(FrameGate.difference(FrameGate.signature(white, 64, 32), FrameGate.signature(black, 64, 32))).isEqualTo(1.0)
    }

    @Test fun `frames are scaled to at most 768 px`() {
        assertThat(FrameGate.scaled(1920, 1080)).isEqualTo(768 to 432)
        assertThat(FrameGate.scaled(1080, 2400)).isEqualTo(345 to 768)
        assertThat(FrameGate.scaled(640, 480)).isEqualTo(640 to 480)
    }
}
