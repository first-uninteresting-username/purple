package io.github.first_uninteresting_username.purple.core.audio.device

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import io.github.first_uninteresting_username.purple.core.audio.AudioFocusPolicy
import io.github.first_uninteresting_username.purple.core.audio.AudioFocusState
import io.github.first_uninteresting_username.purple.core.audio.FocusChange
import io.github.first_uninteresting_username.purple.core.audio.FocusInput
import io.github.first_uninteresting_username.purple.core.audio.PhoneMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` for the session (other media ducks) and watches the
 * audio mode for calls; decisions come from [AudioFocusPolicy]. Mode changes need no phone
 * permission (unlike TelephonyCallback).
 */
class AudioFocusController(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainExecutor = context.mainExecutor
    private var policy = AudioFocusPolicy()
    private val _state = MutableStateFlow(policy.state)
    val state: StateFlow<AudioFocusState> = _state.asStateFlow()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        focusChange(change)?.let { apply(FocusInput.Focus(it)) }
    }
    private val modeListener = AudioManager.OnModeChangedListener { mode -> apply(FocusInput.Mode(phoneMode(mode))) }

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(PcmPlayer.ATTRIBUTES)
        // We lower our own volume when asked to duck (policy decides), so the system doesn't.
        .setWillPauseWhenDucked(true)
        .setAcceptsDelayedFocusGain(true)
        .setOnAudioFocusChangeListener(focusListener, Handler(Looper.getMainLooper()))
        .build()

    fun start() {
        policy = AudioFocusPolicy()
        _state.value = policy.state
        apply(FocusInput.Mode(phoneMode(audioManager.mode)))
        audioManager.addOnModeChangedListener(mainExecutor, modeListener)
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            apply(FocusInput.RequestDenied)
        }
    }

    /** After a permanent loss: ask again (the model is about to speak), so other media ducks. */
    fun regainIfLost() {
        if (!_state.value.focusLost) return
        if (audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) apply(FocusInput.Focus(FocusChange.Gain))
    }

    fun stop() {
        audioManager.abandonAudioFocusRequest(request)
        audioManager.removeOnModeChangedListener(modeListener)
    }

    @Synchronized private fun apply(input: FocusInput) {
        _state.value = policy.on(input)
    }

    private fun focusChange(change: Int): FocusChange? = when (change) {
        AudioManager.AUDIOFOCUS_GAIN, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> FocusChange.Gain
        AudioManager.AUDIOFOCUS_LOSS -> FocusChange.Loss
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> FocusChange.LossTransient
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> FocusChange.LossTransientCanDuck
        else -> null
    }

    companion object {
        fun phoneMode(mode: Int): PhoneMode = when (mode) {
            AudioManager.MODE_RINGTONE -> PhoneMode.Ringing
            AudioManager.MODE_IN_CALL, AudioManager.MODE_CALL_SCREENING, AudioManager.MODE_CALL_REDIRECT -> PhoneMode.InCall
            AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_COMMUNICATION_REDIRECT -> PhoneMode.InCommunication
            else -> PhoneMode.Normal
        }
    }
}
