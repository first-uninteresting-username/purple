package io.github.first_uninteresting_username.purple.core.tools.display

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class DisplayToolsTest {
    private val shown = mutableListOf<String>()
    private var typing = true
    private val tools = DisplayTools(show = { md -> if (typing) { shown += md; true } else false })

    private fun args(md: String?) = JsonObject(if (md == null) emptyMap() else mapOf("markdown" to JsonPrimitive(md)))

    @Test fun `silent and allowed on the lock screen`() {
        val s = tools.showFormatted.spec
        assertThat(s.name).isEqualTo("show_formatted")
        assertThat(s.lockScreenAllowed).isTrue()
        assertThat(s.sideEffect.needsConfirmation).isFalse()
        assertThat(s.behavior).isEqualTo(ToolBehavior.Blocking)
    }

    @Test fun `shows the markdown in the conversation`() = runTest {
        val r = tools.showFormatted.invoke(args("1. Preheat\n2. Bake\n"))
        assertThat(r).isInstanceOf(ToolResult.Ok::class.java)
        assertThat(shown).containsExactly("1. Preheat\n2. Bake")
    }

    @Test fun `empty text is an error`() = runTest {
        assertThat(tools.showFormatted.invoke(args("  "))).isInstanceOf(ToolResult.Error::class.java)
        assertThat(tools.showFormatted.invoke(args(null))).isInstanceOf(ToolResult.Error::class.java)
        assertThat(shown).isEmpty()
    }

    @Test fun `while the user is talking it says to speak instead`() = runTest {
        typing = false
        val r = tools.showFormatted.invoke(args("- a")) as ToolResult.Error
        assertThat(r.message).contains("say it")
    }

    @Test fun `very long text is cut`() = runTest {
        tools.showFormatted.invoke(args("x".repeat(30_000)))
        assertThat(shown.single().length).isAtMost(DisplayTools.MAX_CHARS + 1)
        assertThat(shown.single()).endsWith("…")
    }
}
