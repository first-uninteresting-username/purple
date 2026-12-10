package io.github.first_uninteresting_username.purple.core.audio.device

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.annotation.RawRes
import io.github.first_uninteresting_username.purple.core.audio.EarconConditions
import io.github.first_uninteresting_username.purple.core.audio.EarconPolicy
import io.github.first_uninteresting_username.purple.core.audio.RingerMode

/**
 * Plays the short earcon OGGs on the assistant stream via [SoundPool] (loaded once, low latency).
 * Whether and how loud comes from [EarconPolicy]; [sounds] maps the caller's earcon keys to raw
 * resources.
 */
class EarconPlayer<K>(context: Context, sounds: Map<K, Int>) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val pool = SoundPool.Builder()
        .setMaxStreams(2)
        .setAudioAttributes(ATTRIBUTES)
        .build()
    private val ids: Map<K, Int> = sounds.mapValues { (_, @RawRes res) -> pool.load(context, res, 1) }

    /** Plays [key] if the rules allow; returns whether it played. */
    fun play(key: K, enabled: Boolean, modelSpeaking: Boolean): Boolean {
        val volume = EarconPolicy.volume(
            EarconConditions(
                enabled = enabled,
                ringer = ringer(audioManager.ringerMode),
                phoneMode = AudioFocusController.phoneMode(audioManager.mode),
                modelSpeaking = modelSpeaking,
            ),
        ) ?: return false
        val id = ids[key] ?: return false
        return pool.play(id, volume, volume, 1, 0, 1f) != 0
    }

    fun release() = pool.release()

    private fun ringer(mode: Int): RingerMode = when (mode) {
        AudioManager.RINGER_MODE_SILENT -> RingerMode.Silent
        AudioManager.RINGER_MODE_VIBRATE -> RingerMode.Vibrate
        else -> RingerMode.Normal
    }

    companion object {
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
