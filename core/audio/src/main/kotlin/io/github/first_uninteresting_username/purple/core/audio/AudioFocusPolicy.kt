package io.github.first_uninteresting_username.purple.core.audio

/** Android `AudioManager.AUDIOFOCUS_*` changes, platform-free. */
enum class FocusChange { Gain, Loss, LossTransient, LossTransientCanDuck }

/** `AudioManager.getMode()` reduced to what matters for us. */
enum class PhoneMode { Normal, Ringing, InCall, InCommunication }

sealed interface FocusInput {
    data class Focus(val change: FocusChange) : FocusInput
    data class Mode(val mode: PhoneMode) : FocusInput
    /** `requestAudioFocus` returned FAILED or DELAYED (e.g. during a call). */
    data object RequestDenied : FocusInput
}

data class AudioFocusState(
    /** Hold model audio in the buffer (not dropped) until focus returns. */
    val outputPaused: Boolean = false,
    val outputVolume: Float = 1f,
    /** A call is ringing or active: end the assistant session. Sticky. */
    val endSession: Boolean = false,
    /**
     * Another app took focus for good (e.g. music the user asked for started). Purple keeps
     * talking and asks for focus again with its next reply, so it never goes mute for the rest of
     * the session waiting for a Gain that won't come.
     */
    val focusLost: Boolean = false,
)

/**
 * Audio focus decisions (PLAN.md "Audio & lifecycle"). Purple requests
 * `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, so other media ducks under the assistant. A short
 * interruption (navigation prompt…) pauses our output (keeping the mic open); a permanent loss
 * (another app starts playing) doesn't: focus is requested again at the next reply. A ringing or
 * active call (also a VoIP call in another app) ends the session.
 */
class AudioFocusPolicy {
    var state: AudioFocusState = AudioFocusState()
        private set

    fun on(input: FocusInput): AudioFocusState {
        if (state.endSession) return state
        state = when (input) {
            is FocusInput.Focus -> when (input.change) {
                FocusChange.Gain -> state.copy(outputPaused = false, outputVolume = 1f, focusLost = false)
                FocusChange.LossTransientCanDuck -> state.copy(outputPaused = false, outputVolume = DUCK_VOLUME)
                FocusChange.LossTransient -> state.copy(outputPaused = true)
                FocusChange.Loss -> state.copy(outputPaused = false, outputVolume = 1f, focusLost = true)
            }
            is FocusInput.Mode -> when (input.mode) {
                PhoneMode.Normal -> state
                PhoneMode.Ringing, PhoneMode.InCall, PhoneMode.InCommunication ->
                    state.copy(outputPaused = true, endSession = true)
            }
            FocusInput.RequestDenied -> state.copy(outputPaused = true)
        }
        return state
    }

    companion object {
        const val DUCK_VOLUME = 0.3f
    }
}
