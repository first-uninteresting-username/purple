package io.github.first_uninteresting_username.purple.core.live.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Test

class ResilientLiveSessionTest {
    private val setup = LiveSetup(model = "gemini-4-live", systemInstruction = "sys", tools = LiveTools(emptyList()))
    private val connector = FakeConnector()

    private class Harness(val session: ResilientLiveSession, val signals: MutableList<SessionSignal>, val job: Job)

    private fun TestScope.start(s: LiveSetup = setup, seed: List<HistoryTurn>? = null): Harness {
        val session = ResilientLiveSession(connector, s, CoroutineScope(coroutineContext + Job()), retryDelays = listOf(1.seconds, 2.seconds), initialSeed = seed)
        val signals = mutableListOf<SessionSignal>()
        val job = backgroundScope.launch { session.signals.collect { signals += it } }
        session.start()
        runCurrent()
        return Harness(session, signals, job)
    }

    private fun Harness.lifecycle() = signals.filter { it !is SessionSignal.Event || it.event == LiveEvent.SetupComplete }

    @Test fun `forwards events and tracks the resumption handle`() = runTest {
        val h = start()
        connector.last.emit(LiveEvent.OutputTranscript("hi"))
        connector.last.emit(LiveEvent.ResumptionHandle("h1"))
        runCurrent()
        assertThat(h.signals).containsExactly(
            SessionSignal.Event(LiveEvent.SetupComplete),
            SessionSignal.Event(LiveEvent.OutputTranscript("hi")),
            SessionSignal.Event(LiveEvent.ResumptionHandle("h1")),
        ).inOrder()
        assertThat(h.session.resumptionHandle).isEqualTo("h1")
        h.session.close()
    }

    @Test fun `an initial seed goes to the first connection only (continued conversation)`() = runTest {
        val h = start(seed = listOf(HistoryTurn(true, "Plan a trip to Kraków"), HistoryTurn(false, "Sure, when?")))
        assertThat(connector.last.sent).containsExactly("seed:2")
        connector.last.emit(LiveEvent.ResumptionHandle("h1"))
        connector.last.emit(LiveEvent.GoAway(null))
        connector.last.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        assertThat(connector.sessions).hasSize(2)
        assertThat(connector.last.sent).isEmpty()
        h.session.close()
    }

    @Test fun `go away switches at the next turn boundary using the handle`() = runTest {
        val h = start()
        val first = connector.last
        first.emit(LiveEvent.ResumptionHandle("h1"))
        first.emit(LiveEvent.GoAway(50.seconds))
        runCurrent()
        assertThat(connector.sessions).hasSize(1)
        assertThat(h.signals).contains(SessionSignal.Reconnecting(ReconnectCause.GoAway))
        first.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        assertThat(first.closed).isTrue()
        assertThat(connector.sessions).hasSize(2)
        assertThat(connector.last.setup.resumptionHandle).isEqualTo("h1")
        assertThat(h.signals.last()).isEqualTo(SessionSignal.Reconnected)
        h.session.close()
    }

    @Test fun `go away without a turn boundary switches before the deadline`() = runTest {
        val h = start()
        connector.last.emit(LiveEvent.GoAway(10.seconds))
        runCurrent()
        advanceTimeBy(6.seconds); runCurrent()
        assertThat(connector.sessions).hasSize(1)
        advanceTimeBy(2.seconds); runCurrent()
        assertThat(connector.sessions).hasSize(2)
        h.session.close()
    }

    @Test fun `dropped connection retries with backoff and the handle`() = runTest {
        val h = start()
        connector.last.emit(LiveEvent.ResumptionHandle("h7"))
        connector.last.fail(LiveFailure.Network)
        runCurrent()
        assertThat(h.signals).contains(SessionSignal.Reconnecting(ReconnectCause.Dropped))
        assertThat(connector.sessions).hasSize(1)
        advanceTimeBy(1.seconds); runCurrent()
        assertThat(connector.sessions).hasSize(2)
        assertThat(connector.last.setup.resumptionHandle).isEqualTo("h7")
        assertThat(h.signals.last()).isEqualTo(SessionSignal.Reconnected)
        h.session.close()
    }

    @Test fun `server closing without error is treated as a drop`() = runTest {
        val h = start()
        connector.last.drop()
        runCurrent(); advanceTimeBy(1.seconds); runCurrent()
        assertThat(connector.sessions).hasSize(2)
        h.session.close()
    }

    @Test fun `fatal failure ends with Failed`() = runTest {
        val h = start()
        connector.last.fail(LiveFailure.QuotaExceeded)
        runCurrent()
        assertThat(h.signals.last()).isInstanceOf(SessionSignal.Failed::class.java)
        assertThat((h.signals.last() as SessionSignal.Failed).failure).isEqualTo(LiveFailure.QuotaExceeded)
        assertThat(connector.sessions).hasSize(1)
    }

    @Test fun `invalid key on first connect fails immediately`() = runTest {
        connector.connectFailures += LiveFailure.InvalidKey
        val h = start()
        assertThat(h.signals.single()).isEqualTo(SessionSignal.Failed(LiveFailure.InvalidKey, "connect InvalidKey"))
    }

    @Test fun `network failures on connect are retried then give up`() = runTest {
        connector.connectFailures.addAll(listOf(LiveFailure.Network, LiveFailure.Network, LiveFailure.Network))
        val h = start()
        advanceTimeBy(10.seconds); runCurrent()
        assertThat(h.lifecycle()).containsExactly(
            SessionSignal.Reconnecting(ReconnectCause.Dropped),
            SessionSignal.Failed(LiveFailure.Network, "connect Network"),
        ).inOrder()
    }

    @Test fun `resume rejected reconnects without the handle`() = runTest {
        val h = start()
        connector.last.emit(LiveEvent.ResumptionHandle("h1"))
        runCurrent()
        connector.connectFailures += LiveFailure.ResumeRejected
        connector.last.fail(LiveFailure.Network)
        runCurrent(); advanceTimeBy(1.seconds); runCurrent()
        assertThat(connector.last.setup.resumptionHandle).isNull()
        h.session.close()
    }

    @Test fun `close ends the session`() = runTest {
        val h = start()
        h.session.close()
        runCurrent()
        assertThat(connector.last.closed).isTrue()
        assertThat(h.signals.last()).isEqualTo(SessionSignal.Ended)
    }

    @Test fun `audio is dropped and tool responses queued while reconnecting`() = runTest {
        val h = start()
        h.session.sendAudio(ByteArray(10))
        assertThat(connector.last.sent).containsExactly("audio:10")
        connector.autoSetupComplete = false
        connector.last.fail(LiveFailure.Network)
        runCurrent(); advanceTimeBy(1.seconds); runCurrent()
        val second = connector.last
        h.session.sendAudio(ByteArray(10))
        h.session.sendToolResponses(listOf(ToolResponse("c1", "t", JsonObject(emptyMap()), null)))
        assertThat(second.sent).isEmpty()
        second.emit(LiveEvent.SetupComplete)
        runCurrent()
        assertThat(second.sent).containsExactly("tool:c1")
        h.session.close()
    }

    @Test fun `thinking change within the same mode resumes with the handle`() = runTest {
        val h = start(setup.copy(thinkingLevel = ThinkingLevel.LOW))
        connector.last.emit(LiveEvent.ResumptionHandle("h1"))
        runCurrent()
        val plan = h.session.changeThinking(ThinkingLevel.HIGH, setup.tools, systemInstruction = "long answers") { error("must not reseed") }
        runCurrent()
        assertThat(plan).isEqualTo(ThinkingSwitch.Resume)
        assertThat(connector.last.setup.thinkingLevel).isEqualTo(ThinkingLevel.HIGH)
        assertThat(connector.last.setup.systemInstruction).isEqualTo("long answers")
        // The resumed session keeps its old instruction unless told: a context update follows setup.
        assertThat(connector.last.sent).containsExactly("context:true:false")
        assertThat(connector.last.setup.resumptionHandle).isEqualTo("h1")
        assertThat(h.signals).contains(SessionSignal.Reconnecting(ReconnectCause.Reconfigure))
        assertThat(h.signals.last()).isEqualTo(SessionSignal.Reconnected)
        h.session.close()
    }

    @Test fun `thinking escalation from fast mode reseeds a fresh session`() = runTest {
        val h = start()
        connector.last.emit(LiveEvent.ResumptionHandle("h1"))
        runCurrent()
        val plan = h.session.changeThinking(ThinkingLevel.LOW, setup.tools, systemInstruction = "short paragraph") {
            listOf(HistoryTurn(true, "remember HERON"), HistoryTurn(false, "ok"))
        }
        runCurrent()
        assertThat(plan).isEqualTo(ThinkingSwitch.Reseed)
        assertThat(connector.last.setup.resumptionHandle).isNull()
        assertThat(connector.last.setup.thinkingLevel).isEqualTo(ThinkingLevel.LOW)
        assertThat(connector.last.setup.systemInstruction).isEqualTo("short paragraph")
        assertThat(connector.last.sent).containsExactly("seed:2")
        h.session.close()
    }

    @Test fun `context update is sent live, or becomes a reconnect when unsupported`() = runTest {
        val h = start()
        h.session.updateContext(tools = LiveTools(emptyList()))
        assertThat(connector.last.sent).containsExactly("context:false:true")
        h.session.updateContext(systemInstruction = "new", supported = false)
        runCurrent()
        assertThat(connector.sessions).hasSize(2)
        assertThat(connector.last.setup.systemInstruction).isEqualTo("new")
        h.session.close()
    }
}
