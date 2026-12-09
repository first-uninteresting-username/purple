package io.github.first_uninteresting_username.purple.core.tools

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test

class ToolDispatcherTest {
    private val lock = MutableLock()
    private val confirmer = FakeConfirmer()
    private val unlocker = FakeUnlocker(lock = lock)
    private val observer = RecordingObserver()

    private fun dispatcher(vararg tools: Tool, caps: ModelToolCaps = ModelToolCaps.FastMode, enabled: Map<String, Boolean> = emptyMap()) =
        ToolDispatcher(
            registry = ToolRegistry(tools.toList()).withEnabled(enabled),
            confirmer = confirmer,
            unlocker = unlocker,
            lockState = lock,
            observer = observer,
            caps = { caps },
        )

    private fun call(name: String, id: String = "c1", args: JsonObject = JsonObject(emptyMap())) = ToolCall(id, name, args)

    private val JsonObject.error get() = this["error"]?.jsonPrimitive?.content

    @Test fun `read tool runs silently and returns its result`() = runTest {
        val t = FakeTool("quick_search", presentation = ToolPresentation.Search)
        val r = dispatcher(t).dispatch(call("quick_search", args = buildJsonObject { put("q", "x") }))
        assertThat(r.id).isEqualTo("c1")
        assertThat(r.name).isEqualTo("quick_search")
        assertThat(r.response["ok"]?.jsonPrimitive?.boolean).isTrue()
        assertThat(confirmer.prompts).isEmpty()
        assertThat(t.calls.single()["q"]?.jsonPrimitive?.content).isEqualTo("x")
        assertThat(observer.events).containsExactly("start:c1:Search", "finish:c1").inOrder()
    }

    @Test fun `unknown tool returns an error to the model`() = runTest {
        val r = dispatcher().dispatch(call("nope"))
        assertThat(r.response.error).contains("Unknown tool")
        assertThat(observer.events).isEmpty()
    }

    @Test fun `disabled tool returns an error without running`() = runTest {
        val t = FakeTool("quick_search")
        val r = dispatcher(t, enabled = mapOf("quick_search" to false)).dispatch(call("quick_search"))
        assertThat(r.response.error).contains("disabled")
        assertThat(t.calls).isEmpty()
    }

    @Test fun `side effect asks for confirmation and runs when approved`() = runTest {
        val t = FakeTool("call_contact", sideEffect = SideEffect.Calls)
        val r = dispatcher(t).dispatch(call("call_contact", args = buildJsonObject { put("q", "Mum") }))
        assertThat(confirmer.prompts.single().toolName).isEqualTo("call_contact")
        assertThat(confirmer.prompts.single().sideEffect).isEqualTo(SideEffect.Calls)
        assertThat(t.calls).hasSize(1)
        assertThat(r.response.error).isNull()
        assertThat(observer.events).containsExactly("start:c1:General", "confirm?:c1", "confirmed:c1", "finish:c1").inOrder()
    }

    @Test fun `denied confirmation does not run and tells the model`() = runTest {
        confirmer.decision = ConfirmationDecision.Denied
        val t = FakeTool("call_contact", sideEffect = SideEffect.Calls)
        val r = dispatcher(t).dispatch(call("call_contact"))
        assertThat(t.calls).isEmpty()
        assertThat(r.response.error).contains("declined")
    }

    @Test fun `confirm args are stripped before the tool runs`() = runTest {
        val t = FakeTool("draft_sms", sideEffect = SideEffect.Sends)
        dispatcher(t).dispatch(call("draft_sms", args = buildJsonObject { put("q", "hi"); put(CONFIRM_ARG, true) }))
        assertThat(t.calls.single().keys).containsExactly("q")
    }

    @Test fun `don't ask again skips later confirmations in this session`() = runTest {
        confirmer.decision = ConfirmationDecision.ApprovedForSession
        val t = FakeTool("draft_sms", sideEffect = SideEffect.Sends)
        val d = dispatcher(t)
        d.dispatch(call("draft_sms", "1"))
        d.dispatch(call("draft_sms", "2"))
        assertThat(confirmer.prompts).hasSize(1)
        assertThat(t.calls).hasSize(2)
        assertThat(d.policy.skipConfirmations).isTrue()
    }

    @Test fun `model-requested confirmation still asks when confirmations are off`() = runTest {
        val t = FakeTool("draft_sms", sideEffect = SideEffect.Sends)
        val d = dispatcher(t)
        d.policy.skipConfirmations = true
        d.dispatch(call("draft_sms", "1"))
        assertThat(confirmer.prompts).isEmpty()
        d.dispatch(call("draft_sms", "2", buildJsonObject { put(CONFIRM_ARG, true) }))
        assertThat(confirmer.prompts).hasSize(1)
        assertThat(confirmer.prompts.single().requestedByModel).isTrue()
    }

    @Test fun `locked device asks for unlock before personal tools`() = runTest {
        lock.locked = true
        val t = FakeTool("find_contact", lockScreenAllowed = false)
        val r = dispatcher(t).dispatch(call("find_contact"))
        assertThat(unlocker.requests).isEqualTo(1)
        assertThat(t.calls).hasSize(1)
        assertThat(r.response.error).isNull()
    }

    @Test fun `unlock refused returns an error`() = runTest {
        lock.locked = true
        unlocker.grants = false
        val t = FakeTool("find_contact", lockScreenAllowed = false)
        val r = dispatcher(t).dispatch(call("find_contact"))
        assertThat(t.calls).isEmpty()
        assertThat(r.response.error).contains("unlock")
    }

    @Test fun `lock-screen tools run while locked without unlock`() = runTest {
        lock.locked = true
        val t = FakeTool("set_timer", sideEffect = SideEffect.Creates, lockScreenAllowed = true)
        dispatcher(t).dispatch(call("set_timer"))
        assertThat(unlocker.requests).isEqualTo(0)
        assertThat(t.calls).hasSize(1)
    }

    @Test fun `tool exceptions become error results`() = runTest {
        val t = FakeTool("boom") { throw IllegalStateException("kaput") }
        val r = dispatcher(t).dispatch(call("boom"))
        assertThat(r.response.error).contains("kaput")
        assertThat(observer.events.last()).isEqualTo("finish:c1")
    }

    @Test fun `tool error results are passed through`() = runTest {
        val t = FakeTool("exa") { ToolResult.Error("Exa is out of credits") }
        assertThat(dispatcher(t).dispatch(call("exa")).response.error).isEqualTo("Exa is out of credits")
    }

    @Test fun `cancellation propagates and still reports finish`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val t = FakeTool("slow") { gate.await(); ToolResult.Ok(JsonObject(emptyMap())) }
        val d = dispatcher(t)
        val job = async { d.dispatch(call("slow")) }
        testScheduler.runCurrent()
        job.cancel(CancellationException("server cancelled"))
        testScheduler.runCurrent()
        assertThat(job.isCancelled).isTrue()
        assertThat(observer.events).containsExactly("start:c1:General", "finish:c1").inOrder()
    }

    @Test fun `scheduling follows the tool in fast mode for non-blocking tools`() = runTest {
        val search = FakeTool("s", behavior = ToolBehavior.NonBlocking, scheduling = ResultScheduling.WhenIdle)
        val bookkeeping = FakeTool("b", behavior = ToolBehavior.NonBlocking, scheduling = ResultScheduling.Silent)
        val blocking = FakeTool("x", behavior = ToolBehavior.Blocking)
        val d = dispatcher(search, bookkeeping, blocking)
        assertThat(d.dispatch(call("s")).scheduling).isEqualTo(ResultScheduling.WhenIdle)
        assertThat(d.dispatch(call("b")).scheduling).isEqualTo(ResultScheduling.Silent)
        assertThat(d.dispatch(call("x")).scheduling).isNull()
    }

    @Test fun `thinking mode never sends scheduling`() = runTest {
        val search = FakeTool("s", behavior = ToolBehavior.NonBlocking, scheduling = ResultScheduling.WhenIdle)
        assertThat(dispatcher(search, caps = ModelToolCaps.ThinkingMode).dispatch(call("s")).scheduling).isNull()
    }

    @Test fun `errors from non-blocking tools are never silent`() = runTest {
        val t = FakeTool("s", behavior = ToolBehavior.NonBlocking, scheduling = ResultScheduling.Silent) { ToolResult.Error("bad") }
        assertThat(dispatcher(t).dispatch(call("s")).scheduling).isEqualTo(ResultScheduling.WhenIdle)
    }

    @Test fun `tool results wrap non-object payloads`() = runTest {
        val t = FakeTool("n") { ToolResult.Ok(buildJsonObject { put("result", JsonPrimitive(3)) }) }
        assertThat(dispatcher(t).dispatch(call("n")).response["result"]?.jsonPrimitive?.content).isEqualTo("3")
    }
}
