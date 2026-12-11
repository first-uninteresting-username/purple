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

    private class Fake(var snap: UiSnapshot) : PhoneControl {
        override var available = true
        val log = mutableListOf<String>()
        /** Snapshots returned after a scroll action / a swipe (null = the screen doesn't change). */
        var afterScroll: UiSnapshot? = null
        var afterSwipe: UiSnapshot? = null
        var shot: ScreenShot? = null
        var prepared = 0
        override suspend fun snapshot() = snap
        override suspend fun tap(node: UiNode) = true.also { log += "tap:${node.id}" }
        override suspend fun tapAt(x: Int, y: Int) = true.also { log += "tapAt:$x,$y" }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) =
            true.also { log += "swipe:$x1,$y1>$x2,$y2"; afterSwipe?.let { snap = it } }
        override suspend fun type(node: UiNode, text: String) = true.also { log += "type:${node.id}:$text" }
        override suspend fun scroll(node: UiNode, forward: Boolean) = true.also { log += "scroll:${node.id}:$forward"; afterScroll?.let { snap = it } }
        override suspend fun global(action: GlobalAction) = true.also { log += "global:${action.wire}" }
        override suspend fun screenshot() = shot
        override suspend fun beforeActing() { prepared++ }
        override fun acting(node: UiNode?) { log += "acting:${node?.id}" }
    }

    private val fake = Fake(snap)
    private val stop = AgentStop()
    private val sent = mutableListOf<ByteArray>()
    private val tools = AgentTools(fake, stop, sendImage = { sent += it; true }, settleMs = 0)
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

    private fun list(id: Int, l: Int, t: Int, r: Int, b: Int, vararg items: String) =
        UiNode(id, "RecyclerView", scrollable = true, bounds = intArrayOf(l, t, r, b),
            children = items.mapIndexed { i, text -> UiNode(id * 10 + i, "TextView", text = text) })

    private fun feed(vararg items: String) = UiSnapshot("app", UiNode(1, "FrameLayout", bounds = intArrayOf(0, 0, 1000, 2000), children = listOf(
        list(2, 0, 100, 1000, 300, "chip a", "chip b"), // small horizontal carousel
        list(3, 0, 300, 1000, 2000, *items),            // the main feed
    )))

    @Test fun `scroll without id picks the main list, not the first carousel`() = runTest {
        fake.snap = feed("one", "two")
        fake.afterScroll = feed("three", "four")
        val r = tools.scroll.invoke(args("direction" to "down")) as ToolResult.Ok
        assertThat(fake.log).contains("scroll:3:true")
        assertThat(r.value["screen"]!!.jsonPrimitive.content).contains("three")
        assertThat(fake.prepared).isGreaterThan(0)
    }

    @Test fun `scroll falls back to a swipe over the list when the action moves nothing`() = runTest {
        fake.snap = feed("one", "two")
        fake.afterSwipe = feed("three", "four")
        tools.scroll.invoke(args("direction" to "down")) as ToolResult.Ok
        // Finger moves up over the feed (300..2000): from 3/4 to 1/4 of its height.
        assertThat(fake.log).contains("swipe:500,1575>500,725")
        fake.log.clear()
        fake.afterSwipe = null
        val e = tools.scroll.invoke(args("direction" to "up")) as ToolResult.Error
        assertThat(e.message).contains("didn't change")
        assertThat(fake.log).contains("swipe:500,725>500,1575")
    }

    @Test fun `look_at_screen sends the screenshot and x,y map onto its window`() = runTest {
        fake.shot = ScreenShot(byteArrayOf(1, 2, 3), intArrayOf(0, 100, 1081, 2101))
        val r = tools.lookAtScreen.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        assertThat(r.value["screenshot"]!!.jsonPrimitive.content).contains("sent")
        assertThat(sent).hasSize(1)
        tools.tap.invoke(args("x" to "500", "y" to "0"))
        tools.swipe.invoke(args("x1" to "0", "y1" to "1000", "x2" to "1000", "y2" to "1000"))
        assertThat(fake.log).containsAtLeast("tapAt:540,100", "swipe:0,2100>1080,2100").inOrder()
    }

    @Test fun `screenshot refused and missing coordinates are explained`() = runTest {
        assertThat((tools.lookAtScreen.invoke(JsonObject(emptyMap())) as ToolResult.Error).message).contains("block screenshots")
        assertThat((tools.tap.invoke(args("x" to "10")) as ToolResult.Error).message).contains("x and y")
    }

    @Test fun `tap_confirmed accepts a point`() = runTest {
        tools.tapConfirmed.invoke(args("x" to "0", "y" to "0", "what" to "pay"))
        assertThat(fake.log).contains("tapAt:0,0")
    }

    @Test fun `type_text without id uses the focused field`() = runTest {
        fake.snap = UiSnapshot("app", UiNode(1, "FrameLayout", children = listOf(
            UiNode(2, "EditText", editable = true), UiNode(3, "EditText", editable = true, focused = true),
        )))
        tools.typeText.invoke(args("text" to "hi"))
        assertThat(fake.log).contains("type:3:hi")
    }

    @Test fun `type_text on a label or container types into its field`() = runTest {
        fake.snap = UiSnapshot("app", UiNode(1, "FrameLayout", bounds = intArrayOf(0, 0, 1000, 2000), children = listOf(
            UiNode(2, "LinearLayout", bounds = intArrayOf(0, 1800, 1000, 2000), children = listOf(
                UiNode(3, "EditText", editable = true, bounds = intArrayOf(0, 1800, 900, 2000)),
            )),
            UiNode(4, "EditText", editable = true, bounds = intArrayOf(0, 100, 1000, 200)),
            UiNode(5, "TextView", text = "Search", bounds = intArrayOf(20, 120, 200, 180)),
            UiNode(6, "Button", text = "OK", bounds = intArrayOf(0, 500, 100, 600)),
        )))
        tools.typeText.invoke(args("id" to "2", "text" to "hi"))
        tools.typeText.invoke(args("id" to "5", "text" to "pizza"))
        assertThat(fake.log).containsAtLeast("type:3:hi", "type:4:pizza").inOrder()
        val err = tools.typeText.invoke(args("id" to "6", "text" to "x")) as ToolResult.Error
        assertThat(err.message).contains("[3]")
        assertThat((tools.typeText.invoke(args("text" to "x")) as ToolResult.Error).message).contains("give the id")
    }

    @Test fun `sparse screens hint at look_at_screen`() = runTest {
        fake.snap = UiSnapshot("game", UiNode(1, "SurfaceView"))
        val r = tools.readScreen.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        assertThat(r.value["hint"]!!.jsonPrimitive.content).contains("look_at_screen")
        val full = tools.readScreen.let { fake.snap = snap; it.invoke(JsonObject(emptyMap())) } as ToolResult.Ok
        assertThat(full.value["hint"]).isNull()
    }
}
