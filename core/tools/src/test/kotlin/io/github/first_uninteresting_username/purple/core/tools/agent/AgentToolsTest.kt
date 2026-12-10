package io.github.first_uninteresting_username.purple.core.tools.agent

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolPresentation
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class AgentToolsTest {
    private val snap = UiSnapshot("org.signal", UiNode(1, "FrameLayout", children = listOf(
        UiNode(2, "TextView", text = "Ana", clickable = true),
        UiNode(3, "EditText", editable = true, hint = "Message"),
        UiNode(4, "ImageButton", description = "Send", clickable = true),
    )))

    private class Fake(val snap: UiSnapshot) : PhoneControl {
        override var available = true
        val log = mutableListOf<String>()
        override suspend fun snapshot() = snap
        override suspend fun tap(node: UiNode) = true.also { log += "tap:${node.id}" }
        override suspend fun type(node: UiNode, text: String) = true.also { log += "type:${node.id}:$text" }
        override suspend fun scroll(node: UiNode?, forward: Boolean) = true.also { log += "scroll:${node?.id}:$forward" }
        override suspend fun global(action: GlobalAction) = true.also { log += "global:${action.wire}" }
        override fun acting(node: UiNode?) { log += "acting:${node?.id}" }
    }

    private val fake = Fake(snap)
    private val stop = AgentStop()
    private val tools = AgentTools(fake, stop, settleMs = 0)
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })

    @Test fun `all agent tools act and need unlock, only tap_confirmed confirms`() {
        assertThat(tools.all.all { !it.spec.lockScreenAllowed && it.spec.presentation == ToolPresentation.Acting }).isTrue()
        assertThat(tools.all.filter { it.spec.sideEffect != SideEffect.None }.map { it.spec.name }).containsExactly("tap_confirmed")
        assertThat(tools.tapConfirmed.spec.confirmSummary!!(args("id" to "4", "what" to "send 'hi' to Ana"))).isEqualTo("Send 'hi' to Ana?")
    }

    @Test fun `read, tap, type return the new screen`() = runTest {
        val r = tools.readScreen.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        assertThat(r.value["screen"]!!.jsonPrimitive.content).contains("[4] Button \"Send\" (tap)")
        tools.tap.invoke(args("id" to "2"))
        tools.typeText.invoke(args("id" to "3", "text" to "running late"))
        assertThat(fake.log).containsExactly("acting:2", "tap:2", "acting:null", "acting:3", "type:3:running late", "acting:null").inOrder()
    }

    @Test fun `plain tap refuses side-effecting buttons`() = runTest {
        val e = tools.tap.invoke(args("id" to "4")) as ToolResult.Error
        assertThat(e.message).contains("tap_confirmed")
        assertThat(fake.log).isEmpty()
        tools.tapConfirmed.invoke(args("id" to "4", "what" to "send"))
        assertThat(fake.log).contains("tap:4")
    }

    @Test fun `global stop wins over everything`() = runTest {
        stop.stop()
        assertThat((tools.tap.invoke(args("id" to "2")) as ToolResult.Error).message).contains("stopped")
        assertThat((tools.globalAction.invoke(args("action" to "home")) as ToolResult.Error).message).contains("stopped")
        assertThat(fake.log).isEmpty()
    }

    @Test fun `service off and stale ids`() = runTest {
        assertThat((tools.tap.invoke(args("id" to "99")) as ToolResult.Error).message).contains("isn't on the screen")
        fake.available = false
        assertThat((tools.readScreen.invoke(JsonObject(emptyMap())) as ToolResult.Error).message).contains("accessibility")
    }
}
