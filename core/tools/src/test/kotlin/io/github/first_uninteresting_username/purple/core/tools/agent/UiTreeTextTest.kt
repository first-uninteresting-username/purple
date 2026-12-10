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

    @Test fun `find by id and cap long screens`() {
        assertThat(tree.find(7)!!.description).isEqualTo("Send")
        val long = UiSnapshot("x", UiNode(0, null, children = (1..400).map { UiNode(it, "TextView", text = "row $it") }))
        assertThat(UiTreeText.render(long, maxLines = 10).lines().last()).contains("scroll to see more")
    }
}
