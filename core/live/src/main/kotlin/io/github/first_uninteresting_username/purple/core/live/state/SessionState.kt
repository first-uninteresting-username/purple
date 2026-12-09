package io.github.first_uninteresting_username.purple.core.live.state

/**
 * Single source of truth for an assistant session (PLAN.md "Session state machine").
 *
 * The main loop is [phase]; [tools], [confirmation], [reconnecting] and [mediaSharing] are overlays
 * that can be active in any live phase. UI reads [presence]; the silence timeout reads
 * [silenceTimerRunning]. Transitions happen only through [SessionReducer].
 */
data class SessionState(
    val phase: Phase = Phase.Idle,
    /** Running tool calls by call id. */
    val tools: Map<String, ToolActivity> = emptyMap(),
    val confirmation: ConfirmationRequest? = null,
    val reconnecting: Boolean = false,
    /** Camera or screen frames are being shared (pauses the silence timer). */
    val mediaSharing: Boolean = false,
    /** After a tap-to-interrupt, the rest of the interrupted model turn is dropped, not played. */
    val dropModelOutput: Boolean = false,
) {
    val toolsRunning: Int get() = tools.size

    val presence: Presence
        get() = when {
            phase == Phase.Idle || phase == Phase.Ending -> Presence.Hidden
            phase is Phase.Error -> Presence.Error
            confirmation != null -> Presence.Confirm
            reconnecting -> Presence.Reconnecting
            phase == Phase.Connecting -> Presence.Connecting
            phase == Phase.UserSpeaking -> Presence.UserSpeaking
            phase == Phase.ModelSpeaking -> Presence.Speaking
            ToolActivity.Acting in tools.values -> Presence.Acting
            ToolActivity.Search in tools.values -> Presence.Searching
            phase == Phase.ModelThinking || tools.isNotEmpty() -> Presence.Thinking
            else -> Presence.Listening
        }

    /** The "end after N seconds of silence" timer runs only while truly idle-listening. */
    val silenceTimerRunning: Boolean
        get() = phase == Phase.Listening && tools.isEmpty() && confirmation == null && !reconnecting && !mediaSharing

    companion object {
        val Initial = SessionState()
    }
}

sealed interface Phase {
    /** Connected (or reconnecting) and able to exchange turns. */
    val isLive: Boolean get() = false

    data object Idle : Phase
    data object Connecting : Phase
    data object Listening : Phase { override val isLive get() = true }
    data object UserSpeaking : Phase { override val isLive get() = true }
    data object ModelThinking : Phase { override val isLive get() = true }
    data object ModelSpeaking : Phase { override val isLive get() = true }
    data object Ending : Phase
    data class Error(val reason: ErrorReason) : Phase
}

/** What the presence shape shows (PLAN.md "Soft & calm" table; [Hidden] = no sheet). */
enum class Presence { Hidden, Connecting, Listening, UserSpeaking, Thinking, Searching, Speaking, Acting, Confirm, Reconnecting, Error }

/** How a running tool should look: web search, acting in other apps, or anything else. */
enum class ToolActivity { General, Search, Acting }

data class ConfirmationRequest(val callId: String, val summary: String)

/** Distinct user-facing failure messages (PLAN.md "Failures"). */
enum class ErrorReason { Network, NoNetworkPermission, InvalidKey, RateLimited, ModelUnavailable, ExaError, ExaOutOfCredits, Unknown }

enum class InterruptCause { GoAway, NetworkLost }

enum class EndCause { User, SilenceTimeout }

enum class EarconKind { ListenStart, SessionEnd, ConfirmPrompt, Error }

enum class NoticeKind { Reconnecting, Reconnected }

sealed interface SessionEvent {
    /** Invoke or retry. */
    data object Start : SessionEvent
    /** Server `setupComplete` (first connect or after reconnect). */
    data object SetupComplete : SessionEvent
    data object UserActivityStart : SessionEvent
    data object UserActivityEnd : SessionEvent
    /** Model audio or output transcription arrived. */
    data object ModelOutput : SessionEvent
    data object TurnComplete : SessionEvent
    /** Server `interrupted` (its VAD heard the user). */
    data object ServerInterrupted : SessionEvent
    /** User tapped the shape to cut the model off. */
    data object TapInterrupt : SessionEvent
    data class ToolStarted(val callId: String, val activity: ToolActivity) : SessionEvent
    data class ToolFinished(val callId: String) : SessionEvent
    data class ToolsCancelled(val callIds: List<String>) : SessionEvent
    data class ConfirmationRequested(val request: ConfirmationRequest) : SessionEvent
    data class ConfirmationResolved(val callId: String) : SessionEvent
    data class ConnectionInterrupted(val cause: InterruptCause) : SessionEvent
    data class Failed(val reason: ErrorReason) : SessionEvent
    data class MediaSharingChanged(val sharing: Boolean) : SessionEvent
    data class EndRequested(val cause: EndCause) : SessionEvent
    /** The socket closed (after Ending: normal; otherwise: unexpected). */
    data object Closed : SessionEvent
}

/** Side effects for the session controller to perform; the reducer itself stays pure. */
sealed interface SessionEffect {
    data object FlushPlayback : SessionEffect
    data object HapticTick : SessionEffect
    data class Earcon(val kind: EarconKind) : SessionEffect
    /** Shown in the captions ("reconnecting…", "reconnected"). */
    data class Notice(val kind: NoticeKind) : SessionEffect
}

data class Transition(val state: SessionState, val effects: List<SessionEffect> = emptyList())
