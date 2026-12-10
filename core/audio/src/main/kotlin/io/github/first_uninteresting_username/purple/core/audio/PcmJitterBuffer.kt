package io.github.first_uninteresting_username.purple.core.audio

import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Playback queue for the model's 16-bit mono PCM (PLAN.md "Audio & lifecycle").
 *
 * Network chunks arrive in bursts; the player thread pulls fixed-size blocks. Output starts only
 * once [prebufferMs] is queued (or the turn ended), and re-arms after an underrun, so a slow
 * network causes a short pause instead of crackle. [flush] (barge-in / tap-to-interrupt) drops
 * everything immediately. Thread-safe: one writer, one reader.
 */
class PcmJitterBuffer(
    private val sampleRate: Int = 24_000,
    private val prebufferMs: Int = 60,
    capacityMs: Int = 30_000,
) {
    private val lock = ReentrantLock()
    private val dataReady = lock.newCondition()
    private val chunks = ArrayDeque<ByteArray>()
    private var headOffset = 0
    private var size = 0
    private var primed = false
    private var turnEnded = false
    private val bytesPerMs = sampleRate * 2 / 1000
    private val prebufferBytes = prebufferMs * bytesPerMs
    private val capacityBytes = capacityMs * bytesPerMs

    /** Incremented by [flush]; a writer can tag chunks and drop ones from an older generation. */
    @Volatile var generation: Long = 0
        private set

    val bufferedMs: Int get() = lock.withLock { size / bytesPerMs }

    fun write(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        lock.withLock {
            chunks.addLast(pcm.copyOf())
            size += pcm.size
            turnEnded = false
            trimToCapacity()
            if (size >= prebufferBytes) primed = true
            if (readable() > 0) dataReady.signalAll()
        }
    }

    /** The model finished its turn: play out whatever is left even if under the prebuffer. */
    fun endOfTurn() = lock.withLock {
        turnEnded = true
        if (size > 0) primed = true
        dataReady.signalAll()
    }

    fun flush() = lock.withLock {
        chunks.clear()
        headOffset = 0
        size = 0
        primed = false
        turnEnded = false
        generation++
        dataReady.signalAll()
    }

    /**
     * Copies up to `dest.size` bytes (whole samples only) into [dest]; waits up to [timeoutMs] for
     * playable data. Returns the byte count, 0 when nothing is playable yet.
     */
    fun read(dest: ByteArray, timeoutMs: Long): Int = lock.withLock {
        var remainingNs = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (readable() == 0) {
            if (remainingNs <= 0) return 0
            remainingNs = dataReady.awaitNanos(remainingNs)
        }
        val want = minOf(dest.size, readable()) and 1.inv()
        var copied = 0
        while (copied < want) {
            val head = chunks.first
            val n = minOf(want - copied, head.size - headOffset)
            System.arraycopy(head, headOffset, dest, copied, n)
            copied += n
            headOffset += n
            if (headOffset == head.size) { chunks.removeFirst(); headOffset = 0 }
        }
        size -= copied
        // Drained (underrun or end of turn): the next audio waits for a fresh cushion again.
        if (size < 2) primed = false
        copied
    }

    private fun readable(): Int = if (primed) size and 1.inv() else 0

    private fun trimToCapacity() {
        var excess = size - capacityBytes
        while (excess > 0) {
            val head = chunks.first
            val n = minOf(excess, head.size - headOffset)
            headOffset += n
            size -= n
            excess -= n
            if (headOffset == head.size) { chunks.removeFirst(); headOffset = 0 }
        }
    }
}
