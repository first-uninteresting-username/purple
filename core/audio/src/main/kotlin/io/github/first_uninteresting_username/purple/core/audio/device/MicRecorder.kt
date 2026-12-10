package io.github.first_uninteresting_username.purple.core.audio.device

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.annotation.RequiresPermission
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive

/**
 * Microphone as 16 kHz mono PCM16 chunks of [chunkMs]. `VOICE_COMMUNICATION` source so the
 * platform echo canceller keeps barge-in working while the model talks; AEC/NS/AGC effects are
 * attached explicitly when the device offers them.
 */
class MicRecorder(private val chunkMs: Int = 40) {
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun frames(): Flow<ByteArray> = flow {
        val chunkBytes = SAMPLE_RATE * 2 * chunkMs / 1000
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuffer, chunkBytes * 4))
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IOException("AudioRecord could not be initialised")
        }
        val effects = attachEffects(record.audioSessionId)
        try {
            record.startRecording()
            while (currentCoroutineContext().isActive) {
                val buf = ByteArray(chunkBytes)
                val n = record.read(buf, 0, chunkBytes, AudioRecord.READ_BLOCKING)
                if (n < 0) throw IOException("AudioRecord.read failed: $n")
                if (n > 0) emit(if (n == chunkBytes) buf else buf.copyOf(n))
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            effects.forEach { it.release() }
        }
    }.flowOn(Dispatchers.IO)

    private fun attachEffects(sessionId: Int): List<AudioEffect> = buildList {
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sessionId)?.let { add(it) }
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId)?.let { add(it) }
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sessionId)?.let { add(it) }
    }.onEach { runCatching { it.enabled = true } }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}
