package io.github.first_uninteresting_username.purple.core.live.state

import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.Earcon
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.FlushPlayback
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.HapticTick
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.Notice
import io.github.first_uninteresting_username.purple.core.live.state.SessionEvent.*

/** Pure transition function. Events that don't apply in the current state leave it unchanged. */
object SessionReducer {

    fun reduce(s: SessionState, e: SessionEvent): Transition {
        val p = s.phase
        return when (e) {
            Start -> when (p) {
                Phase.Idle, is Phase.Error -> Transition(SessionState(phase = Phase.Connecting))
                else -> same(s)
            }

            SetupComplete -> when {
                p == Phase.Connecting -> Transition(s.copy(phase = Phase.Listening), listOf(Earcon(EarconKind.ListenStart)))
                p.isLive && s.reconnecting ->
                    Transition(s.copy(phase = Phase.Listening, reconnecting = false, dropModelOutput = false), listOf(Notice(NoticeKind.Reconnected)))
                else -> same(s)
            }

            UserActivityStart -> when (p) {
                Phase.Listening, Phase.ModelThinking -> Transition(s.copy(phase = Phase.UserSpeaking, dropModelOutput = false))
                Phase.ModelSpeaking -> Transition(s.copy(phase = Phase.UserSpeaking, dropModelOutput = false), listOf(FlushPlayback))
                else -> same(s)
            }

            UserActivityEnd -> if (p == Phase.UserSpeaking) Transition(s.copy(phase = Phase.ModelThinking)) else same(s)

            ModelOutput -> when {
                !p.isLive || s.reconnecting -> same(s)
                s.dropModelOutput -> Transition(s, listOf(FlushPlayback))
                p == Phase.ModelSpeaking -> same(s)
                else -> Transition(s.copy(phase = Phase.ModelSpeaking))
            }

            TurnComplete -> when (p) {
                Phase.ModelThinking, Phase.ModelSpeaking -> Transition(s.copy(phase = Phase.Listening, dropModelOutput = false))
                Phase.Listening -> if (s.dropModelOutput) Transition(s.copy(dropModelOutput = false)) else same(s)
                else -> same(s)
            }

            ServerInterrupted ->
                if (p == Phase.ModelSpeaking || p == Phase.ModelThinking) Transition(s.copy(phase = Phase.UserSpeaking), listOf(FlushPlayback))
                else same(s)

            TapInterrupt -> when (p) {
                Phase.ModelSpeaking, Phase.ModelThinking ->
                    Transition(s.copy(phase = Phase.Listening, dropModelOutput = true), listOf(FlushPlayback))
                else -> same(s)
            }

            is ToolStarted ->
                if (!p.isLive || e.callId in s.tools) same(s)
                else Transition(s.copy(tools = s.tools + (e.callId to e.activity)), listOf(HapticTick))

            is ToolFinished -> if (e.callId in s.tools) Transition(s.copy(tools = s.tools - e.callId)) else same(s)

            is ToolsCancelled -> {
                val confirmation = s.confirmation?.takeUnless { it.callId in e.callIds }
                val tools = s.tools - e.callIds.toSet()
                if (tools == s.tools && confirmation == s.confirmation) same(s)
                else Transition(s.copy(tools = tools, confirmation = confirmation))
            }

            is ConfirmationRequested ->
                if (p.isLive) Transition(s.copy(confirmation = e.request), listOf(Earcon(EarconKind.ConfirmPrompt))) else same(s)

            is ConfirmationResolved ->
                if (s.confirmation?.callId == e.callId) Transition(s.copy(confirmation = null)) else same(s)

            is ConnectionInterrupted -> interrupted(s, e.cause)

            is Failed -> when (p) {
                Phase.Idle, Phase.Ending, is Phase.Error -> same(s)
                else -> Transition(SessionState(phase = Phase.Error(e.reason)), listOf(FlushPlayback, Earcon(EarconKind.Error)))
            }

            is MediaSharingChanged ->
                if ((p.isLive || p == Phase.Connecting) && s.mediaSharing != e.sharing) Transition(s.copy(mediaSharing = e.sharing))
                else same(s)

            is EndRequested -> when {
                p == Phase.Idle || p == Phase.Ending -> same(s)
                p is Phase.Error -> Transition(SessionState.Initial)
                e.cause == EndCause.SilenceTimeout && !s.silenceTimerRunning -> same(s)
                else -> Transition(SessionState(phase = Phase.Ending), listOf(FlushPlayback, Earcon(EarconKind.SessionEnd)))
            }

            Closed -> when {
                p == Phase.Ending -> Transition(SessionState.Initial)
                p.isLive -> interrupted(s, InterruptCause.NetworkLost)
                p == Phase.Connecting -> reduce(s, Failed(ErrorReason.Network))
                else -> same(s)
            }
        }
    }

    private fun interrupted(s: SessionState, cause: InterruptCause): Transition = when {
        s.phase == Phase.Connecting -> reduce(s, Failed(ErrorReason.Network))
        !s.phase.isLive -> same(s)
        s.reconnecting -> same(s)
        else -> {
            val effects = buildList {
                add(Notice(NoticeKind.Reconnecting))
                if (cause == InterruptCause.NetworkLost) add(FlushPlayback)
            }
            Transition(s.copy(reconnecting = true), effects)
        }
    }

    private fun same(s: SessionState) = Transition(s)
}
