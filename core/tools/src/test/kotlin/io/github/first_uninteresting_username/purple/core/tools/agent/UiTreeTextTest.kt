package io.github.first_uninteresting_username.purple.core.tools.agent

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UiTreeTextTest {
    private val tree = UiSnapshot(
        "org.signal",
        UiNode(1, "android.widget.FrameLayout", children = listOf(
            UiNode(2, "android.widget.LinearLayout", children = listOf(
                UiNode(3, "android.widget.TextView", text = "Ana Nowak"),
                UiNode(4, "androidx.recyclerview.widget.RecyclerView", scrollable = true, children = listOf(
                    UiNode(5, "android.widget.TextView", text = "lunch at 1?"),
                )),
                UiNode(6, "android.widget.EditText", editable = true, hint = "Signal message", clickable = true),
                UiNode(7, "android.widget.ImageButton", description = "Send", clickable = true),
            )),
        )),
    )

    @Test fun `compact lines with ids, roles and actions, containers skipped`() {
        assertThat(UiTreeText.render(tree)).isEqualTo(
            """
            app: org.signal
            [3] Text "Ana Nowak"
            [4] List (scroll)
              [5] Text "lunch at 1?"
            [6] TextField hint="Signal message" (tap,type)
            [7] Button "Send" (tap)
            """.trimIndent(),
        )
    }

    @Test fun `header says title, keyboard and system windows`() {
        val shade = tree.copy(packageName = "com.android.systemui", title = "Notification shade", system = true, keyboard = true)
        assertThat(UiTreeText.render(shade).lines().first()).isEqualTo("system: com.android.systemui — \"Notification shade\" · keyboard open")
    }

    @Test fun `state flags and view ids for unlabelled icons`() {
        val s = UiSnapshot("x", UiNode(1, "FrameLayout", children = listOf(
            UiNode(2, "ImageView", viewId = "attach", clickable = true, longClickable = true),
            UiNode(3, "TextView", text = "Chats", clickable = true, selected = true, viewId = "tab_chats"),
            UiNode(4, "Button", text = "Next", clickable = true, enabled = false),
        )))
        assertThat(UiTreeText.render(s)).isEqualTo(
            """
            app: x
            [2] Image #attach (tap,long-press)
            [3] Text "Chats" (tap,selected)
            [4] Button "Next" (disabled)
            """.trimIndent(),
        )
    }

    @Test fun `find by id, and long screens keep every control and the bottom`() {
        assertThat(tree.find(7)!!.description).isEqualTo("Send")
        val rows = (1..400).map { UiNode(it, "TextView", text = "row $it") } + UiNode(401, "ImageButton", description = "Send", clickable = true)
        val long = UiSnapshot("x", UiNode(0, null, children = rows))
        val text = UiTreeText.render(long, maxLines = 10)
        assertThat(text).contains("[401] Button \"Send\" (tap)")
        assertThat(text).contains("[1] Text \"row 1\"")
        assertThat(text.lines().last()).contains("plain-text lines left out")
        assertThat(text.lines()).hasSize(12)
    }

    @Test fun `stable ids follow elements and never reuse numbers`() {
        val ids = StableIds()
        fun screen(vararg names: String) = UiSnapshot("a", UiNode(100, "Frame", children = names.mapIndexed { i, n -> UiNode(101 + i, "Text", text = n) }))
        val a = ids.assign(screen("x", "y"))
        assertThat(a.all().map { it.id }).containsExactly(1, 2, 3).inOrder()
        val b = ids.assign(screen("new", "x", "y"))
        assertThat(b.all().associate { it.text to it.id }).containsExactly(null, 1, "new", 4, "x", 2, "y", 3)
        assertThat(b.find(2)!!.handle).isEqualTo(102)
        val other = ids.assign(UiSnapshot("b", UiNode(1, "Frame")))
        assertThat(other.root.id).isEqualTo(5)
    }

    @Test fun `screen changes`() {
        fun s(on: Boolean) = UiSnapshot("a", UiNode(1, "F", children = listOf(
            UiNode(2, "Switch", text = "Wi-Fi", checked = on), UiNode(3, "Text", text = "Network"), UiNode(4, "Text", text = "Home"),
        )))
        val a = s(false)
        val b = s(true)
        assertThat(ScreenChange.describe(a, a)).containsExactly("change", "nothing changed on screen")
        val d = ScreenChange.describe(a, b)
        assertThat(d["changes"]).isEqualTo("app: a\n- [2] Switch \"Wi-Fi\" (unchecked)\n+ [2] Switch \"Wi-Fi\" (checked)")
        assertThat(ScreenChange.describe(null, b)["change"]).isEqualTo("new screen")
    }
}
