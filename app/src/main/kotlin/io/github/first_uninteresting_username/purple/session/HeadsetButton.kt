package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.live.state.Phase
import io.github.first_uninteresting_username.purple.core.live.state.SessionState

/**
 * A press of the headset / car media button during a session (PLAN.md "Headset / car voice
 * button"): cut the model off while it talks or thinks, end the session while it listens. Long
 * press is the system's voice-command intent, which starts a session (TalkActivity).
 */
object HeadsetButton {
    enum class Action { Interrupt, End, None }

    fun action(s: SessionState): Action = when {
        s.confirmation != null -> Action.None // never answer a confirmation by accident
        s.phase == Phase.ModelSpeaking || s.phase == Phase.ModelThinking -> Action.Interrupt
        s.phase == Phase.Listening || s.phase == Phase.UserSpeaking || s.phase == Phase.Connecting -> Action.End
        s.phase is Phase.Error -> Action.End
        else -> Action.None
    }
}
