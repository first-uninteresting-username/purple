package io.github.first_uninteresting_username.purple.core.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PcmJitterBufferTest {
    // 24 kHz mono 16-bit: 48 bytes per ms.
    private fun ms(n: Int, value: Byte = 1) = ByteArray(n * 48) { value }

    @Test fun `holds output until the prebuffer is filled`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 60)
        b.write(ms(40))
        assertThat(b.read(ByteArray(960), timeoutMs = 0)).isEqualTo(0)
        b.write(ms(20))
        assertThat(b.read(ByteArray(960), timeoutMs = 0)).isEqualTo(960)
        assertThat(b.bufferedMs).isEqualTo(40)
    }

    @Test fun `end of turn releases a short tail without waiting for the prebuffer`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 60)
        b.write(ms(10))
        b.endOfTurn()
        assertThat(b.read(ByteArray(4800), timeoutMs = 0)).isEqualTo(480)
    }

    @Test fun `reads span chunks in order`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0)
        b.write(byteArrayOf(1, 2, 3, 4))
        b.write(byteArrayOf(5, 6))
        val dest = ByteArray(6)
        assertThat(b.read(dest, timeoutMs = 0)).isEqualTo(6)
        assertThat(dest).isEqualTo(byteArrayOf(1, 2, 3, 4, 5, 6))
    }

    @Test fun `partial reads keep the remainder`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0)
        b.write(byteArrayOf(1, 2, 3, 4, 5, 6))
        val dest = ByteArray(4)
        assertThat(b.read(dest, timeoutMs = 0)).isEqualTo(4)
        assertThat(b.read(dest, timeoutMs = 0)).isEqualTo(2)
        assertThat(dest[0]).isEqualTo(5.toByte())
    }

    @Test fun `reads never split a 16-bit sample`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0)
        b.write(byteArrayOf(1, 2, 3, 4))
        assertThat(b.read(ByteArray(3), timeoutMs = 0)).isEqualTo(2)
    }

    @Test fun `an odd trailing byte waits for its partner`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0)
        b.write(byteArrayOf(1, 2, 3))
        val dest = ByteArray(4)
        assertThat(b.read(dest, timeoutMs = 0)).isEqualTo(2)
        assertThat(b.read(dest, timeoutMs = 0)).isEqualTo(0)
        b.write(byteArrayOf(4))
        assertThat(b.read(dest, timeoutMs = 0)).isEqualTo(2)
        assertThat(dest.copyOf(2)).isEqualTo(byteArrayOf(3, 4))
    }

    @Test fun `flush drops everything and re-arms the prebuffer`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 60)
        b.write(ms(100))
        b.flush()
        assertThat(b.bufferedMs).isEqualTo(0)
        assertThat(b.read(ByteArray(960), timeoutMs = 0)).isEqualTo(0)
        b.write(ms(30))
        assertThat(b.read(ByteArray(960), timeoutMs = 0)).isEqualTo(0)
    }

    @Test fun `flush bumps the generation so a writer can drop stale audio`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0)
        val before = b.generation
        b.flush()
        assertThat(b.generation).isEqualTo(before + 1)
    }

    @Test fun `underrun re-arms the prebuffer mid-turn`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 60)
        b.write(ms(60))
        assertThat(b.read(ByteArray(60 * 48), timeoutMs = 0)).isEqualTo(60 * 48)
        assertThat(b.read(ByteArray(48), timeoutMs = 0)).isEqualTo(0)
        b.write(ms(20))
        assertThat(b.read(ByteArray(48), timeoutMs = 0)).isEqualTo(0)
    }

    @Test fun `a blocking read wakes up when data arrives`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0)
        val t = Thread { Thread.sleep(50); b.write(byteArrayOf(1, 2)) }
        t.start()
        assertThat(b.read(ByteArray(2), timeoutMs = 2_000)).isEqualTo(2)
        t.join()
    }

    @Test fun `a blocking read times out empty`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0)
        assertThat(b.read(ByteArray(2), timeoutMs = 20)).isEqualTo(0)
    }

    @Test fun `capacity drops the oldest audio instead of growing forever`() {
        val b = PcmJitterBuffer(sampleRate = 24_000, prebufferMs = 0, capacityMs = 100)
        b.write(ms(80, value = 1))
        b.write(ms(80, value = 2))
        assertThat(b.bufferedMs).isEqualTo(100)
        val dest = ByteArray(100 * 48)
        b.read(dest, timeoutMs = 0)
        assertThat(dest.first()).isEqualTo(1.toByte())
        assertThat(dest.last()).isEqualTo(2.toByte())
        assertThat(dest.count { it == 2.toByte() }).isEqualTo(80 * 48)
    }
}
