package io.github.first_uninteresting_username.purple.core.live.state

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.Earcon
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.FlushPlayback
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.HapticTick
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect.Notice
import io.github.first_uninteresting_username.purple.core.live.state.SessionEvent.*
import org.junit.Test

class SessionReducerTest {

    private fun SessionState.after(vararg events: SessionEvent): SessionState =
        events.fold(this) { s, e -> SessionReducer.reduce(s, e).state }

    private fun SessionState.effectsOf(event: SessionEvent) = SessionReducer.reduce(this, event).effects

    private val listening = SessionState.Initial.after(Start, SetupComplete)

    // --- main loop ---------------------------------------------------------------------------

    @Test fun `starts idle`() {
        assertThat(SessionState.Initial.phase).isEqualTo(Phase.Idle)
        assertThat(SessionState.Initial.presence).isEqualTo(Presence.Hidden)
    }

    @Test fun `start connects then listens with the listen earcon`() {
        val connecting = SessionState.Initial.after(Start)
        assertThat(connecting.phase).isEqualTo(Phase.Connecting)
        assertThat(connecting.presence).isEqualTo(Presence.Connecting)
        val t = SessionReducer.reduce(connecting, SetupComplete)
        assertThat(t.state.phase).isEqualTo(Phase.Listening)
        assertThat(t.state.presence).isEqualTo(Presence.Listening)
        assertThat(t.effects).containsExactly(Earcon(EarconKind.ListenStart))
    }

    @Test fun `full conversational turn`() {
        val speaking = listening.after(UserActivityStart)
        assertThat(speaking.presence).isEqualTo(Presence.UserSpeaking)
        val thinking = speaking.after(UserActivityEnd)
        assertThat(thinking.phase).isEqualTo(Phase.ModelThinking)
        assertThat(thinking.presence).isEqualTo(Presence.Thinking)
        val talking = thinking.after(ModelOutput)
        assertThat(talking.phase).isEqualTo(Phase.ModelSpeaking)
        assertThat(talking.presence).isEqualTo(Presence.Speaking)
        assertThat(talking.after(TurnComplete).phase).isEqualTo(Phase.Listening)
    }

    @Test fun `model may speak without an explicit end of user activity`() {
        assertThat(listening.after(UserActivityStart, ModelOutput).phase).isEqualTo(Phase.ModelSpeaking)
        // proactive speech / scheduled tool result from Listening
        assertThat(listening.after(ModelOutput).phase).isEqualTo(Phase.ModelSpeaking)
    }

    @Test fun `turn complete while user speaks keeps user speaking`() {
        assertThat(listening.after(UserActivityStart, TurnComplete).phase).isEqualTo(Phase.UserSpeaking)
    }

    // --- barge-in -----------------------------------------------------------------------------

    @Test fun `user barge-in flushes playback`() {
        val talking = listening.after(UserActivityStart, UserActivityEnd, ModelOutput)
        val t = SessionReducer.reduce(talking, UserActivityStart)
        assertThat(t.state.phase).isEqualTo(Phase.UserSpeaking)
        assertThat(t.effects).contains(FlushPlayback)
    }

    @Test fun `server interruption flushes playback and goes to user speaking`() {
        val talking = listening.after(ModelOutput)
        val t = SessionReducer.reduce(talking, ServerInterrupted)
        assertThat(t.state.phase).isEqualTo(Phase.UserSpeaking)
        assertThat(t.effects).containsExactly(FlushPlayback)
    }

    @Test fun `tap interrupt mutes model output until turn complete`() {
        val talking = listening.after(ModelOutput)
        val t = SessionReducer.reduce(talking, TapInterrupt)
        assertThat(t.state.phase).isEqualTo(Phase.Listening)
        assertThat(t.effects).containsExactly(FlushPlayback)
        assertThat(t.state.dropModelOutput).isTrue()
        // trailing audio of the interrupted turn is dropped, not played
        val trailing = SessionReducer.reduce(t.state, ModelOutput)
        assertThat(trailing.state.phase).isEqualTo(Phase.Listening)
        assertThat(trailing.effects).containsExactly(FlushPlayback)
        val done = trailing.state.after(TurnComplete)
        assertThat(done.dropModelOutput).isFalse()
        assertThat(done.after(ModelOutput).phase).isEqualTo(Phase.ModelSpeaking)
    }

    @Test fun `user speaking clears the drop flag`() {
        val dropped = listening.after(ModelOutput, TapInterrupt)
        val s = dropped.after(UserActivityStart)
        assertThat(s.dropModelOutput).isFalse()
    }

    @Test fun `tap interrupt while thinking also returns to listening`() {
        val thinking = listening.after(UserActivityStart, UserActivityEnd)
        assertThat(thinking.after(TapInterrupt).phase).isEqualTo(Phase.Listening)
    }

    // --- tools ----------------------------------------------------------------------------------

    @Test fun `tool start ticks haptics and is tracked until finished`() {
        val t = SessionReducer.reduce(listening, ToolStarted("c1", ToolActivity.General))
        assertThat(t.effects).containsExactly(HapticTick)
        assertThat(t.state.toolsRunning).isEqualTo(1)
        assertThat(t.state.after(ToolFinished("c1")).toolsRunning).isEqualTo(0)
    }

    @Test fun `several tools run at once`() {
        val s = listening.after(ToolStarted("a", ToolActivity.Search), ToolStarted("b", ToolActivity.General))
        assertThat(s.toolsRunning).isEqualTo(2)
        assertThat(s.after(ToolFinished("a")).toolsRunning).isEqualTo(1)
    }

    @Test fun `finishing an unknown tool is a no-op`() {
        val s = listening.after(ToolStarted("a", ToolActivity.General))
        assertThat(SessionReducer.reduce(s, ToolFinished("zzz")).state).isEqualTo(s)
    }

    @Test fun `duplicate tool start does not double count`() {
        val s = listening.after(ToolStarted("a", ToolActivity.General))
        val t = SessionReducer.reduce(s, ToolStarted("a", ToolActivity.General))
        assertThat(t.state.toolsRunning).isEqualTo(1)
        assertThat(t.effects).isEmpty()
    }

    @Test fun `server cancellation removes tools and their pending confirmation`() {
        val s = listening.after(
            ToolStarted("a", ToolActivity.Acting),
            ToolStarted("b", ToolActivity.Search),
            ConfirmationRequested(ConfirmationRequest("a", "Send message to Ana?")),
        )
        val after = s.after(ToolsCancelled(listOf("a")))
        assertThat(after.toolsRunning).isEqualTo(1)
        assertThat(after.confirmation).isNull()
    }

    @Test fun `presence shows searching and acting while the model is otherwise idle`() {
        assertThat(listening.after(ToolStarted("s", ToolActivity.Search)).presence).isEqualTo(Presence.Searching)
        assertThat(listening.after(ToolStarted("x", ToolActivity.Acting)).presence).isEqualTo(Presence.Acting)
        assertThat(
            listening.after(ToolStarted("s", ToolActivity.Search), ToolStarted("x", ToolActivity.Acting)).presence,
        ).isEqualTo(Presence.Acting)
        // a quick general tool reads as thinking
        assertThat(listening.after(ToolStarted("g", ToolActivity.General)).presence).isEqualTo(Presence.Thinking)
    }

    @Test fun `voices win over background tool activity`() {
        val searching = listening.after(ToolStarted("s", ToolActivity.Search))
        assertThat(searching.after(ModelOutput).presence).isEqualTo(Presence.Speaking)
        assertThat(searching.after(UserActivityStart).presence).isEqualTo(Presence.UserSpeaking)
    }

    @Test fun `tools are ignored when no session is live`() {
        assertThat(SessionState.Initial.after(ToolStarted("a", ToolActivity.General)).toolsRunning).isEqualTo(0)
    }

    // --- confirmation ---------------------------------------------------------------------------

    @Test fun `confirmation request plays the confirm earcon and wins presence`() {
        val req = ConfirmationRequest("c9", "Call Mum?")
        val t = SessionReducer.reduce(listening.after(ModelOutput), ConfirmationRequested(req))
        assertThat(t.effects).containsExactly(Earcon(EarconKind.ConfirmPrompt))
        assertThat(t.state.confirmation).isEqualTo(req)
        assertThat(t.state.presence).isEqualTo(Presence.Confirm)
    }

    @Test fun `resolving the matching confirmation clears it, others are ignored`() {
        val s = listening.after(ConfirmationRequested(ConfirmationRequest("c9", "Call Mum?")))
        assertThat(s.after(ConfirmationResolved("other")).confirmation).isNotNull()
        assertThat(s.after(ConfirmationResolved("c9")).confirmation).isNull()
    }

    // --- reconnect ------------------------------------------------------------------------------

    @Test fun `go away shows reconnecting and setup complete restores listening`() {
        val talking = listening.after(ModelOutput)
        val t = SessionReducer.reduce(talking, ConnectionInterrupted(InterruptCause.GoAway))
        assertThat(t.state.reconnecting).isTrue()
        assertThat(t.state.presence).isEqualTo(Presence.Reconnecting)
        assertThat(t.effects).containsExactly(Notice(NoticeKind.Reconnecting))
        val back = SessionReducer.reduce(t.state, SetupComplete)
        assertThat(back.state.reconnecting).isFalse()
        assertThat(back.state.phase).isEqualTo(Phase.Listening)
        assertThat(back.effects).containsExactly(Notice(NoticeKind.Reconnected))
    }

    @Test fun `network drop flushes playback`() {
        val talking = listening.after(ModelOutput)
        val t = SessionReducer.reduce(talking, ConnectionInterrupted(InterruptCause.NetworkLost))
        assertThat(t.effects).containsExactly(Notice(NoticeKind.Reconnecting), FlushPlayback).inOrder()
    }

    @Test fun `repeated interruptions announce reconnecting once`() {
        val s = listening.after(ConnectionInterrupted(InterruptCause.GoAway))
        assertThat(s.effectsOf(ConnectionInterrupted(InterruptCause.NetworkLost))).isEmpty()
    }

    @Test fun `tools survive a reconnect`() {
        val s = listening.after(ToolStarted("r", ToolActivity.Search), ConnectionInterrupted(InterruptCause.GoAway), SetupComplete)
        assertThat(s.toolsRunning).isEqualTo(1)
    }

    @Test fun `connection lost while still connecting is a failure`() {
        val s = SessionState.Initial.after(Start, ConnectionInterrupted(InterruptCause.NetworkLost))
        assertThat(s.phase).isEqualTo(Phase.Error(ErrorReason.Network))
    }

    // --- errors ---------------------------------------------------------------------------------

    @Test fun `failure goes to error, clears overlays and plays the error earcon`() {
        val busy = listening.after(
            ModelOutput,
            ToolStarted("a", ToolActivity.Search),
            ConfirmationRequested(ConfirmationRequest("a", "x")),
            ConnectionInterrupted(InterruptCause.GoAway),
        )
        val t = SessionReducer.reduce(busy, Failed(ErrorReason.RateLimited))
        assertThat(t.state.phase).isEqualTo(Phase.Error(ErrorReason.RateLimited))
        assertThat(t.state.toolsRunning).isEqualTo(0)
        assertThat(t.state.confirmation).isNull()
        assertThat(t.state.reconnecting).isFalse()
        assertThat(t.state.presence).isEqualTo(Presence.Error)
        assertThat(t.effects).containsExactly(FlushPlayback, Earcon(EarconKind.Error)).inOrder()
    }

    @Test fun `retry from error reconnects`() {
        val err = listening.after(Failed(ErrorReason.InvalidKey))
        assertThat(err.after(Start).phase).isEqualTo(Phase.Connecting)
    }

    @Test fun `dismiss from error goes straight to idle without earcon`() {
        val err = listening.after(Failed(ErrorReason.NoNetworkPermission))
        val t = SessionReducer.reduce(err, EndRequested(EndCause.User))
        assertThat(t.state).isEqualTo(SessionState.Initial)
        assertThat(t.effects).isEmpty()
    }

    @Test fun `second failure keeps the first reason`() {
        val err = listening.after(Failed(ErrorReason.InvalidKey))
        assertThat(err.after(Failed(ErrorReason.Network)).phase).isEqualTo(Phase.Error(ErrorReason.InvalidKey))
    }

    // --- ending ---------------------------------------------------------------------------------

    @Test fun `user end plays the end earcon and closes to idle`() {
        val t = SessionReducer.reduce(listening.after(ModelOutput), EndRequested(EndCause.User))
        assertThat(t.state.phase).isEqualTo(Phase.Ending)
        assertThat(t.effects).containsExactly(FlushPlayback, Earcon(EarconKind.SessionEnd)).inOrder()
        assertThat(t.state.after(Closed)).isEqualTo(SessionState.Initial)
    }

    @Test fun `silence timeout ends only when the timer is running`() {
        assertThat(listening.silenceTimerRunning).isTrue()
        assertThat(listening.after(EndRequested(EndCause.SilenceTimeout)).phase).isEqualTo(Phase.Ending)
        val busy = listening.after(ToolStarted("r", ToolActivity.Search))
        assertThat(busy.silenceTimerRunning).isFalse()
        assertThat(busy.after(EndRequested(EndCause.SilenceTimeout))).isEqualTo(busy)
    }

    @Test fun `silence timer pauses for sharing, confirmation, reconnect and non-listening phases`() {
        assertThat(listening.after(MediaSharingChanged(true)).silenceTimerRunning).isFalse()
        assertThat(listening.after(MediaSharingChanged(true), MediaSharingChanged(false)).silenceTimerRunning).isTrue()
        assertThat(listening.after(ConfirmationRequested(ConfirmationRequest("a", "x"))).silenceTimerRunning).isFalse()
        assertThat(listening.after(ConnectionInterrupted(InterruptCause.GoAway)).silenceTimerRunning).isFalse()
        assertThat(listening.after(UserActivityStart).silenceTimerRunning).isFalse()
        assertThat(listening.after(ModelOutput).silenceTimerRunning).isFalse()
        assertThat(SessionState.Initial.silenceTimerRunning).isFalse()
    }

    @Test fun `unexpected close while live is a network interruption`() {
        val t = SessionReducer.reduce(listening, Closed)
        assertThat(t.state.reconnecting).isTrue()
    }

    @Test fun `ending ignores everything but closed`() {
        val ending = listening.after(EndRequested(EndCause.User))
        for (e in allEvents().filter { it != Closed }) {
            assertThat(SessionReducer.reduce(ending, e).state).isEqualTo(ending)
        }
    }

    // --- exhaustive properties ------------------------------------------------------------------

    @Test fun `every event in every reachable state keeps the invariants`() {
        for (s in reachableStates()) {
            for (e in allEvents()) {
                val next = SessionReducer.reduce(s, e).state
                assertInvariants(next, "after $e from $s")
            }
        }
    }

    @Test fun `idle only reacts to start`() {
        for (e in allEvents()) {
            val t = SessionReducer.reduce(SessionState.Initial, e)
            if (e == Start) assertThat(t.state.phase).isEqualTo(Phase.Connecting)
            else assertThat(t.state).isEqualTo(SessionState.Initial)
        }
    }

    @Test fun `every presence value is reachable`() {
        val seen = reachableStates().map { it.presence }.toSet()
        assertThat(seen).containsExactlyElementsIn(Presence.entries)
    }

    @Test fun `every reachable state can end`() {
        for (s in reachableStates()) {
            val ended = s.after(EndRequested(EndCause.User), Closed)
            assertThat(ended).isEqualTo(SessionState.Initial)
        }
    }

    private fun assertInvariants(s: SessionState, ctx: String) {
        if (s.phase == Phase.Idle) assertThat(s).isEqualTo(SessionState.Initial)
        if (s.phase is Phase.Error || s.phase == Phase.Ending) {
            assertWithMessage(ctx).that(s.tools).isEmpty()
            assertWithMessage(ctx).that(s.confirmation).isNull()
            assertWithMessage(ctx).that(s.reconnecting).isFalse()
        }
        if (s.phase == Phase.Connecting) assertWithMessage(ctx).that(s.reconnecting).isFalse()
        s.confirmation?.let { assertWithMessage(ctx).that(s.phase.isLive).isTrue() }
        if (s.silenceTimerRunning) assertWithMessage(ctx).that(s.phase).isEqualTo(Phase.Listening)
    }

    private fun allEvents(): List<SessionEvent> = listOf(
        Start, SetupComplete, UserActivityStart, UserActivityEnd, ModelOutput, TurnComplete,
        ServerInterrupted, TapInterrupt,
        ToolStarted("a", ToolActivity.General), ToolStarted("s", ToolActivity.Search), ToolStarted("x", ToolActivity.Acting),
        ToolFinished("a"), ToolFinished("s"), ToolsCancelled(listOf("x", "a")),
        ConfirmationRequested(ConfirmationRequest("x", "Send?")), ConfirmationResolved("x"),
        ConnectionInterrupted(InterruptCause.GoAway), ConnectionInterrupted(InterruptCause.NetworkLost),
        Failed(ErrorReason.RateLimited), MediaSharingChanged(true), MediaSharingChanged(false),
        EndRequested(EndCause.User), EndRequested(EndCause.SilenceTimeout), Closed,
    )

    /** Breadth-first closure of all states reachable from Initial within a few steps. */
    private fun reachableStates(depth: Int = 4): Set<SessionState> {
        var frontier = setOf(SessionState.Initial)
        val seen = frontier.toMutableSet()
        repeat(depth) {
            frontier = frontier.flatMap { s -> allEvents().map { SessionReducer.reduce(s, it).state } }.filter { seen.add(it) }.toSet()
        }
        return seen
    }
}
