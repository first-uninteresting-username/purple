package io.github.first_uninteresting_username.purple.core.live.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds the current [SessionState] for observers (UI, silence timer, notification) and applies
 * events atomically. Callers perform the returned effects (flush audio, earcons, haptics, captions).
 */
class SessionStateMachine(initial: SessionState = SessionState.Initial) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val lock = Any()

    fun dispatch(event: SessionEvent): List<SessionEffect> = synchronized(lock) {
        val t = SessionReducer.reduce(_state.value, event)
        _state.value = t.state
        t.effects
    }
}
