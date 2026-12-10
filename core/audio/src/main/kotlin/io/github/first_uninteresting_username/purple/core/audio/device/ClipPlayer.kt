package io.github.first_uninteresting_username.purple.core.audio.device

import android.media.AudioFormat
import android.media.AudioTrack

/** Plays one short 24 kHz mono 16-bit PCM clip (voice previews); a new clip stops the previous one. */
class ClipPlayer {
    private var track: AudioTrack? = null

    @Synchronized
    fun play(pcm24k: ByteArray) {
        stop()
        if (pcm24k.size < 2) return
        val t = AudioTrack.Builder()
            .setAudioAttributes(PcmPlayer.ATTRIBUTES)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(PcmPlayer.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm24k.size and 1.inv())
            .build()
        t.write(pcm24k, 0, pcm24k.size and 1.inv())
        t.play()
        track = t
    }

    @Synchronized
    fun stop() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }
}
