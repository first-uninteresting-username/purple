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

    /**
     * A phone whose screen can change between reads: [script] screens are shown one per read once
     * set (the last one stays), like an app still loading. Actions log the service handle.
     */
    private class Fake(var snap: UiSnapshot) : PhoneControl {
        override var available = true
        val log = mutableListOf<String>()
        /** Snapshots returned after a scroll action / a swipe / a tap (null = the screen doesn't change). */
        var afterScroll: UiSnapshot? = null
        var afterSwipe: UiSnapshot? = null
        var afterTap: UiSnapshot? = null
        var script: ArrayDeque<UiSnapshot> = ArrayDeque()
        var shot: ScreenShot? = null
        var prepared = 0
        var submitOk = true
        var reads = 0
        override suspend fun snapshot(): UiSnapshot {
            reads++
            if (script.isNotEmpty()) snap = script.removeFirst()
            return snap
        }
        override suspend fun tap(node: UiNode) = true.also { log += "tap:${node.handle}"; afterTap?.let { snap = it } }
        override suspend fun tapAt(x: Int, y: Int) = true.also { log += "tapAt:$x,$y" }
        override suspend fun longPress(node: UiNode) = true.also { log += "long:${node.handle}" }
        override suspend fun longPressAt(x: Int, y: Int) = true.also { log += "longAt:$x,$y" }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) =
            true.also { log += "swipe:$x1,$y1>$x2,$y2"; afterSwipe?.let { snap = it } }
        override suspend fun type(node: UiNode, text: String) = true.also { log += "type:${node.handle}:$text" }
        override suspend fun submit(node: UiNode) = submitOk.also { log += "submit:${node.handle}" }
        override suspend fun scroll(node: UiNode, forward: Boolean) = true.also { log += "scroll:${node.handle}:$forward"; afterScroll?.let { snap = it } }
        override suspend fun global(action: GlobalAction) = true.also { log += "global:${action.wire}" }
        override suspend fun screenshot() = shot
        override suspend fun beforeActing() { prepared++ }
        override fun acting(node: UiNode?) { log += "acting:${node?.handle}" }
    }

    private val fake = Fake(snap)
    private val stop = AgentStop()
    private val tools = AgentTools(fake, stop, settle = Settle.Immediate)
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })
    private fun ToolResult.ok() = (this as ToolResult.Ok).value
    private fun ToolResult.err() = (this as ToolResult.Error).message
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun `all agent tools act and need unlock, only tap_confirmed confirms`() {
        assertThat(tools.all.all { !it.spec.lockScreenAllowed && it.spec.presentation == ToolPresentation.Acting }).isTrue()
        assertThat(tools.all.filter { it.spec.sideEffect != SideEffect.None }.map { it.spec.name }).containsExactly("tap_confirmed")
        assertThat(tools.tapConfirmed.spec.confirmSummary!!(args("id" to "4", "what" to "send 'hi' to Ana"))).isEqualTo("Send 'hi' to Ana?")
        assertThat(tools.readScreen.spec.description).contains("open_app")
    }

    @Test fun `read, tap, type report what they did`() = runTest {
        val r = tools.readScreen.invoke(JsonObject(emptyMap())).ok()
        assertThat(r.s("screen")).contains("[4] Button \"Send\" (tap)")
        assertThat(tools.tap.invoke(args("id" to "2")).ok().s("done")).isEqualTo("tapped [2] Text \"Ana\"")
        tools.typeText.invoke(args("id" to "3", "text" to "running late"))
        assertThat(fake.log).containsExactly("acting:2", "tap:2", "acting:null", "acting:3", "type:3:running late", "acting:null").inOrder()
    }

    @Test fun `no word list - a plain tap on Send goes through, tap_confirmed is the model choice`() = runTest {
        tools.tap.invoke(args("id" to "4")).ok()
        assertThat(fake.log).contains("tap:4")
    }

    @Test fun `global stop wins over everything`() = runTest {
        stop.stop()
        assertThat(tools.tap.invoke(args("id" to "2")).err()).contains("stopped")
        assertThat(tools.globalAction.invoke(args("action" to "home")).err()).contains("stopped")
        assertThat(fake.log).isEmpty()
    }

    @Test fun `service off and unknown ids`() = runTest {
        assertThat(tools.tap.invoke(args("id" to "99")).err()).contains("isn't on the screen")
        fake.available = false
        assertThat(tools.readScreen.invoke(JsonObject(emptyMap())).err()).contains("accessibility")
    }

    // Item 4: the same element keeps its id when the screen changes; gone ones are refused.

    private fun chat(vararg names: String, handles: Int = 10) = UiSnapshot("org.signal", UiNode(handles, "FrameLayout", bounds = intArrayOf(0, 0, 1000, 2000), children =
        names.mapIndexed { i, n -> UiNode(handles + 1 + i, "TextView", text = n, clickable = true, bounds = intArrayOf(0, 100 * i, 1000, 100 * i + 90)) },
    ))

    @Test fun `ids stay with their element when a new row pushes the list down`() = runTest {
        fake.snap = chat("Ana", "Bob")
        val first = tools.readScreen.invoke(JsonObject(emptyMap())).ok().s("screen")
        assertThat(first).contains("[3] Text \"Bob\"")
        // A message arrives: the service numbers everything again (handles shift), Bob is now 3rd.
        fake.snap = chat("Cy", "Ana", "Bob", handles = 50)
        tools.tap.invoke(args("id" to "3")).ok()
        assertThat(fake.log).contains("tap:53") // Bob's new handle, not whatever is 3rd now
    }

    @Test fun `an element that went away is refused, with what it was and the screen now`() = runTest {
        fake.snap = chat("Ana", "Bob")
        tools.readScreen.invoke(JsonObject(emptyMap()))
        fake.snap = chat("Ana")
        val e = tools.tap.invoke(args("id" to "3")).err()
        assertThat(e).contains("Element 3 (Text \"Bob\") isn't on the screen any more")
        assertThat(e).contains("- [3] Text \"Bob\"")
        assertThat(fake.log).isEmpty()
    }

    @Test fun `ids are never reused on another screen`() = runTest {
        fake.snap = chat("Ana", "Bob")
        tools.readScreen.invoke(JsonObject(emptyMap()))
        fake.snap = UiSnapshot("org.other", UiNode(1, "FrameLayout", children = listOf(UiNode(2, "Button", text = "Delete all", clickable = true))))
        // The model still holds id 2 (Ana) from the chat: it must not hit "Delete all".
        assertThat(tools.tap.invoke(args("id" to "2")).err()).contains("isn't on the screen")
        assertThat(fake.log).isEmpty()
    }

    // Item 4: results say what changed.

    @Test fun `same screen updates come as a diff, a new screen in full`() = runTest {
        fake.snap = chat("Ana", "Bob")
        tools.readScreen.invoke(JsonObject(emptyMap()))
        fake.afterTap = chat("Ana", "Bob", "Cy")
        val r = tools.tap.invoke(args("id" to "2")).ok()
        assertThat(r.s("change")).startsWith("screen updated")
        assertThat(r.s("changes")).contains("+ [4] Text \"Cy\"")
        assertThat(r).doesNotContainKey("screen")
        fake.afterTap = UiSnapshot("org.other", UiNode(1, "FrameLayout", children = listOf(UiNode(2, "Button", text = "OK", clickable = true))))
        val n = tools.tap.invoke(args("id" to "2")).ok()
        assertThat(n.s("change")).isEqualTo("new screen")
        assertThat(n.s("screen")).contains("app: org.other")
        fake.afterTap = null
        assertThat(tools.tap.invoke(args("id" to "5")).ok().s("change")).isEqualTo("nothing changed on screen")
    }

    // Item 8: wait until the screen settles.

    @Test fun `after an action the result waits for the screen to stop changing`() = runTest {
        val tools = AgentTools(fake, stop, settle = Settle(minMs = 100, pollMs = 100, maxMs = 2_000))
        fake.snap = chat("Ana")
        tools.readScreen.invoke(JsonObject(emptyMap()))
        fake.script = ArrayDeque(listOf(chat("Ana"), chat("Ana", "loading"), chat("Ana", "Bob"), chat("Ana", "Bob")))
        val r = tools.tap.invoke(args("id" to "2")).ok()
        assertThat(r.s("changes")).contains("+ [")
        assertThat(r.s("changes")).contains("\"Bob\"")
        assertThat(r.s("changes")).doesNotContain("loading")
    }

    // Item 1 and 6: one grid for tree and screenshot; x/y map onto the window now.

    @Test fun `screen text gives positions on the same 0-1000 grid as taps`() = runTest {
        fake.snap = UiSnapshot("app", UiNode(1, "FrameLayout", bounds = intArrayOf(0, 100, 1000, 2100), children = listOf(
            UiNode(2, "ImageButton", viewId = "send_button", clickable = true, bounds = intArrayOf(900, 2000, 1000, 2100)),
        )), window = intArrayOf(0, 100, 1000, 2100))
        val screen = tools.readScreen.invoke(JsonObject(emptyMap())).ok().s("screen")
        assertThat(screen).contains("[2] Button #send_button @950,975 (tap)")
        tools.tap.invoke(args("x" to "950", "y" to "975"))
        assertThat(fake.log).contains("tapAt:949,2049")
    }

    @Test fun `look_at_screen attaches the screenshot and x,y follow the current window, not an old screenshot`() = runTest {
        fake.shot = ScreenShot(byteArrayOf(1, 2, 3), intArrayOf(0, 100, 1081, 2101))
        fake.snap = snap.copy(window = intArrayOf(0, 100, 1081, 2101))
        val r = tools.lookAtScreen.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        assertThat(r.image).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(r.value.s("screenshot")).contains("image")
        tools.tap.invoke(args("x" to "500", "y" to "0"))
        tools.swipe.invoke(args("x1" to "0", "y1" to "1000", "x2" to "1000", "y2" to "1000"))
        assertThat(fake.log).containsAtLeast("tapAt:540,100", "swipe:0,2100>1080,2100").inOrder()
        // The keyboard opens and the window shrinks: the same y now lands higher.
        fake.snap = snap.copy(window = intArrayOf(0, 100, 1081, 1101))
        tools.tap.invoke(args("x" to "500", "y" to "1000"))
        assertThat(fake.log).contains("tapAt:540,1100")
    }

    @Test fun `a tap by point says what it landed on`() = runTest {
        fake.snap = chat("Ana", "Bob")
        val r = tools.tap.invoke(args("x" to "500", "y" to "75")).ok()
        assertThat(r.s("done")).contains("(on [3] Text \"Bob\")")
    }

    @Test fun `screenshot refused and missing coordinates are explained`() = runTest {
        assertThat(tools.lookAtScreen.invoke(JsonObject(emptyMap())).err()).contains("block screenshots")
        assertThat(tools.tap.invoke(args("x" to "10")).err()).contains("x and y")
    }

    @Test fun `tap_confirmed accepts a point`() = runTest {
        tools.tapConfirmed.invoke(args("x" to "0", "y" to "0", "what" to "pay"))
        assertThat(fake.log).contains("tapAt:0,0")
    }

    // Item 2 and 5: disabled controls and clear errors.

    @Test fun `disabled buttons are refused with a reason`() = runTest {
        fake.snap = UiSnapshot("app", UiNode(1, "FrameLayout", children = listOf(UiNode(2, "Button", text = "Next", clickable = true, enabled = false))))
        val screen = tools.readScreen.invoke(JsonObject(emptyMap())).ok().s("screen")
        assertThat(screen).contains("[2] Button \"Next\" (disabled)")
        assertThat(tools.tap.invoke(args("id" to "2")).err()).contains("disabled (greyed out)")
        assertThat(fake.log).isEmpty()
    }

    // Item 7: missing actions.

    @Test fun `type_text can submit, submit alone, and clear`() = runTest {
        tools.typeText.invoke(args("id" to "3", "text" to "pizza") + ("submit" to JsonPrimitive(true)))
        tools.typeText.invoke(JsonObject(mapOf("id" to JsonPrimitive("3"), "submit" to JsonPrimitive(true))))
        tools.typeText.invoke(args("id" to "3", "text" to ""))
        assertThat(fake.log.filter { !it.startsWith("acting") }).containsExactly("type:3:pizza", "submit:3", "submit:3", "type:3:").inOrder()
        fake.submitOk = false
        val e = tools.typeText.invoke(JsonObject(mapOf("id" to JsonPrimitive("3"), "submit" to JsonPrimitive(true)))).err()
        assertThat(e).contains("no Enter/Search action")
        assertThat(tools.typeText.invoke(args("id" to "3")).err()).contains("Give text")
    }

    private operator fun JsonObject.plus(p: Pair<String, JsonPrimitive>) = JsonObject(this + mapOf(p))

    @Test fun `long press by id and by point`() = runTest {
        tools.longPress.invoke(args("id" to "2"))
        tools.longPress.invoke(args("x" to "0", "y" to "0"))
        assertThat(fake.log).containsAtLeast("long:2", "longAt:0,0")
    }

    @Test fun `wait_for_screen reports what changed meanwhile`() = runTest {
        fake.snap = chat("Ana")
        tools.readScreen.invoke(JsonObject(emptyMap()))
        fake.snap = chat("Ana", "Bob")
        assertThat(tools.wait.invoke(args("seconds" to "2")).ok().s("changes")).contains("\"Bob\"")
    }

    @Test fun `read_screen find narrows to matching elements`() = runTest {
        val r = tools.readScreen.invoke(args("find" to "send")).ok().s("screen")
        assertThat(r).isEqualTo("app: org.signal\n[4] Button \"Send\" (tap)")
        assertThat(tools.readScreen.invoke(args("find" to "zzz")).ok().s("screen")).contains("nothing on screen matches")
    }

    // Scroll keeps working.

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
        val r = tools.scroll.invoke(args("direction" to "down")).ok()
        assertThat(fake.log).contains("scroll:3:true")
        assertThat(r.toString()).contains("three")
        assertThat(fake.prepared).isGreaterThan(0)
    }

    @Test fun `scroll falls back to a swipe over the list when the action moves nothing`() = runTest {
        fake.snap = feed("one", "two")
        fake.afterSwipe = feed("three", "four")
        tools.scroll.invoke(args("direction" to "down")).ok()
        // Finger moves up over the feed (300..2000): from 3/4 to 1/4 of its height.
        assertThat(fake.log).contains("swipe:500,1575>500,725")
        fake.log.clear()
        fake.afterSwipe = null
        val e = tools.scroll.invoke(args("direction" to "up")).err()
        assertThat(e).contains("didn't change")
        assertThat(fake.log).contains("swipe:500,725>500,1575")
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
        val err = tools.typeText.invoke(args("id" to "6", "text" to "x")).err()
        assertThat(err).contains("[3]")
        assertThat(tools.typeText.invoke(args("text" to "x")).err()).contains("give the id")
    }

    @Test fun `sparse screens hint at look_at_screen`() = runTest {
        fake.snap = UiSnapshot("game", UiNode(1, "SurfaceView"))
        val r = tools.readScreen.invoke(JsonObject(emptyMap())).ok()
        assertThat(r.s("hint")).contains("look_at_screen")
        fake.snap = snap
        assertThat(tools.readScreen.invoke(JsonObject(emptyMap())).ok()["hint"]).isNull()
    }

    @Test fun `while a delegated task holds the phone, only the helper's calls get through`() = runTest {
        val lock = PhoneLock()
        val tools = AgentTools(fake, stop, settle = Settle.Immediate, lock = lock)
        lock.hold("turn on dark theme")
        assertThat(tools.tap.invoke(args("id" to "2")).err()).contains("helper is using the phone")
        assertThat(fake.log).isEmpty()
        kotlinx.coroutines.withContext(HelperCall()) { tools.tap.invoke(args("id" to "2")).ok() }
        assertThat(fake.log).contains("tap:2")
        lock.release()
        tools.readScreen.invoke(JsonObject(emptyMap())).ok()
    }

    @Test fun `reset starts ids again for a new conversation`() = runTest {
        fake.snap = chat("Ana")
        tools.readScreen.invoke(JsonObject(emptyMap()))
        fake.snap = UiSnapshot("org.other", UiNode(1, "FrameLayout", children = listOf(UiNode(2, "Button", text = "OK", clickable = true))))
        assertThat(tools.readScreen.invoke(JsonObject(emptyMap())).ok().s("screen")).doesNotContain("[2]")
        tools.reset()
        assertThat(tools.readScreen.invoke(JsonObject(emptyMap())).ok().s("screen")).contains("[2] Button \"OK\"")
    }
}
