package io.github.first_uninteresting_username.purple.core.audio.device

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import io.github.first_uninteresting_username.purple.core.audio.AmplitudeMeter
import io.github.first_uninteresting_username.purple.core.audio.PcmJitterBuffer
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Plays the model's 24 kHz mono PCM16 through an AudioTrack (`USAGE_ASSISTANT`) fed from a
 * [PcmJitterBuffer] by a dedicated thread. [flush] drops queued and in-track audio at once.
 */
class PcmPlayer(private val buffer: PcmJitterBuffer = PcmJitterBuffer(SAMPLE_RATE)) {
    private val meter = AmplitudeMeter(SAMPLE_RATE)
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()

    private val trackLock = Any()
    private var track: AudioTrack? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile var paused = false
    @Volatile private var attributes = ATTRIBUTES

    /**
     * Plays on `USAGE_VOICE_COMMUNICATION` (follows the selected communication device, e.g. a BT
     * headset) instead of `USAGE_ASSISTANT`. Rebuilds the track; queued audio is kept.
     */
    fun setVoiceCommunication(on: Boolean) {
        val want = if (on) VOICE_ATTRIBUTES else ATTRIBUTES
        if (want == attributes) return
        attributes = want
        if (!running) return
        running = false
        worker?.join(500)
        synchronized(trackLock) {
            track?.let { runCatching { it.stop() }; it.release() }
            track = null
        }
        start()
    }

    fun start() {
        if (running) return
        val minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(maxOf(minBuffer, BLOCK_BYTES * 4))
            .build()
        t.play()
        track = t
        running = true
        worker = thread(name = "purple-playback", priority = Thread.MAX_PRIORITY) { loop(t) }
    }

    fun enqueue(pcm: ByteArray) = buffer.write(pcm)

    fun endOfTurn() = buffer.endOfTurn()

    fun flush() {
        buffer.flush()
        synchronized(trackLock) {
            track?.let { it.pause(); it.flush(); it.play() }
        }
        meter.reset()
        _level.value = 0f
    }

    fun setVolume(volume: Float) {
        track?.setVolume(volume)
    }

    fun stop() {
        running = false
        buffer.flush()
        worker?.join(500)
        worker = null
        synchronized(trackLock) {
            track?.let { runCatching { it.stop() }; it.release() }
            track = null
        }
        meter.reset()
        _level.value = 0f
    }

    private fun loop(t: AudioTrack) {
        val block = ByteArray(BLOCK_BYTES)
        val silence = ByteArray(BLOCK_BYTES)
        while (running) {
            if (paused) {
                _level.value = meter.update(silence, silence.size)
                Thread.sleep(BLOCK_MS.toLong())
                continue
            }
            val n = buffer.read(block, timeoutMs = BLOCK_MS.toLong())
            if (n == 0) {
                _level.value = meter.update(silence, silence.size)
                continue
            }
            synchronized(trackLock) {
                if (running) t.write(block, 0, n, AudioTrack.WRITE_BLOCKING)
            }
            _level.value = meter.update(block, n)
        }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val BLOCK_MS = 20
        private const val BLOCK_BYTES = SAMPLE_RATE * 2 * BLOCK_MS / 1000

        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val VOICE_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
