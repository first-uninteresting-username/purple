package io.github.first_uninteresting_username.purple.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.live.state.ConfirmationRequest
import io.github.first_uninteresting_username.purple.core.live.state.ErrorReason
import io.github.first_uninteresting_username.purple.core.live.state.Phase
import io.github.first_uninteresting_username.purple.core.live.state.SessionState
import io.github.first_uninteresting_username.purple.session.HeadsetButton.Action
import org.junit.Test

class HeadsetButtonTest {
    private fun at(p: Phase) = HeadsetButton.action(SessionState(phase = p))

    @Test fun `interrupts the model, ends a listening session`() {
        assertThat(at(Phase.ModelSpeaking)).isEqualTo(Action.Interrupt)
        assertThat(at(Phase.ModelThinking)).isEqualTo(Action.Interrupt)
        assertThat(at(Phase.Listening)).isEqualTo(Action.End)
        assertThat(at(Phase.UserSpeaking)).isEqualTo(Action.End)
        assertThat(at(Phase.Error(ErrorReason.Network))).isEqualTo(Action.End)
        assertThat(at(Phase.Idle)).isEqualTo(Action.None)
    }

    @Test fun `never resolves a pending confirmation`() {
        val s = SessionState(phase = Phase.ModelSpeaking, confirmation = ConfirmationRequest("c", "Send?"))
        assertThat(HeadsetButton.action(s)).isEqualTo(Action.None)
    }
}
