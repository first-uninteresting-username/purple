package io.github.first_uninteresting_username.purple.core.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AudioFocusPolicyTest {
    private val p = AudioFocusPolicy()

    @Test fun `starts playing at full volume`() {
        assertThat(p.state).isEqualTo(AudioFocusState(outputPaused = false, outputVolume = 1f, endSession = false))
    }

    @Test fun `duck request lowers our volume`() {
        p.on(FocusInput.Focus(FocusChange.LossTransientCanDuck))
        assertThat(p.state.outputVolume).isEqualTo(AudioFocusPolicy.DUCK_VOLUME)
        assertThat(p.state.outputPaused).isFalse()
        p.on(FocusInput.Focus(FocusChange.Gain))
        assertThat(p.state.outputVolume).isEqualTo(1f)
    }

    @Test fun `transient loss pauses output and gain resumes it`() {
        p.on(FocusInput.Focus(FocusChange.LossTransient))
        assertThat(p.state.outputPaused).isTrue()
        p.on(FocusInput.Focus(FocusChange.Gain))
        assertThat(p.state.outputPaused).isFalse()
    }

    @Test fun `permanent loss (music started) keeps Purple talking and asks for focus again`() {
        p.on(FocusInput.Focus(FocusChange.LossTransientCanDuck))
        p.on(FocusInput.Focus(FocusChange.Loss))
        assertThat(p.state.outputPaused).isFalse()
        assertThat(p.state.outputVolume).isEqualTo(1f)
        assertThat(p.state.focusLost).isTrue()
        assertThat(p.state.endSession).isFalse()
        p.on(FocusInput.Focus(FocusChange.Gain))
        assertThat(p.state.focusLost).isFalse()
    }

    @Test fun `ringing or a call ends the session`() {
        for (mode in listOf(PhoneMode.Ringing, PhoneMode.InCall, PhoneMode.InCommunication)) {
            val policy = AudioFocusPolicy()
            policy.on(FocusInput.Mode(mode))
            assertThat(policy.state.endSession).isTrue()
            assertThat(policy.state.outputPaused).isTrue()
        }
    }

    @Test fun `end is sticky`() {
        p.on(FocusInput.Mode(PhoneMode.InCall))
        p.on(FocusInput.Mode(PhoneMode.Normal))
        p.on(FocusInput.Focus(FocusChange.Gain))
        assertThat(p.state.endSession).isTrue()
    }

    @Test fun `normal mode changes nothing`() {
        p.on(FocusInput.Mode(PhoneMode.Normal))
        assertThat(p.state).isEqualTo(AudioFocusState())
    }

    @Test fun `focus request denied pauses output`() {
        p.on(FocusInput.RequestDenied)
        assertThat(p.state.outputPaused).isTrue()
    }

    @Test fun `request delayed then granted resumes`() {
        p.on(FocusInput.RequestDenied)
        p.on(FocusInput.Focus(FocusChange.Gain))
        assertThat(p.state.outputPaused).isFalse()
    }
}
