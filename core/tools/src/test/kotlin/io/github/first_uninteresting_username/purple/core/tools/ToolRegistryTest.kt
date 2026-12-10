package io.github.first_uninteresting_username.purple.core.tools

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class ToolRegistryTest {
    private val search = FakeTool("quick_search", presentation = ToolPresentation.Search, behavior = ToolBehavior.NonBlocking)
    private val sms = FakeTool("draft_sms", sideEffect = SideEffect.Sends, lockScreenAllowed = false)
    private val timer = FakeTool("set_timer", sideEffect = SideEffect.Creates, lockScreenAllowed = true)
    private val contacts = FakeTool("find_contact", lockScreenAllowed = false)
    private val registry = ToolRegistry(listOf(search, sms, timer, contacts))

    @Test fun `duplicate names are rejected`() {
        val e = runCatching { ToolRegistry(listOf(search, FakeTool("quick_search"))) }.exceptionOrNull()
        assertThat(e).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun `unlocked exposes every enabled tool`() {
        assertThat(registry.available(locked = false).map { it.spec.name })
            .containsExactly("quick_search", "draft_sms", "set_timer", "find_contact")
    }

    @Test fun `locked exposes only lock-screen tools`() {
        assertThat(registry.available(locked = true).map { it.spec.name }).containsExactly("quick_search", "set_timer")
    }

    @Test fun `disabled tools are hidden`() {
        val r = registry.withEnabled(mapOf("quick_search" to false))
        assertThat(r.available(locked = false).map { it.spec.name }).doesNotContain("quick_search")
        assertThat(r.isEnabled("quick_search")).isFalse()
        assertThat(r.isEnabled("set_timer")).isTrue()
        assertThat(r.isEnabled("nope")).isFalse()
    }

    @Test fun `fast mode keeps declared behaviors`() {
        val d = registry.declarations(locked = false, caps = ModelToolCaps.FastMode).associateBy { it.name }
        assertThat(d.getValue("quick_search").behavior).isEqualTo(ToolBehavior.NonBlocking)
        assertThat(d.getValue("draft_sms").behavior).isEqualTo(ToolBehavior.Blocking)
    }

    @Test fun `thinking mode forces everything non-blocking`() {
        val d = registry.declarations(locked = false, caps = ModelToolCaps.ThinkingMode)
        assertThat(d.map { it.behavior }.toSet()).containsExactly(ToolBehavior.NonBlocking)
    }

    @Test fun `models without non-blocking support get blocking declarations without the field`() {
        val d = registry.declarations(locked = false, caps = ModelToolCaps.Conservative)
        assertThat(d.map { it.behavior }.toSet()).containsExactly(null)
    }

    @Test fun `side-effect tools get the optional model confirmation parameter, reads don't`() {
        val d = registry.declarations(locked = false, caps = ModelToolCaps.FastMode).associateBy { it.name }
        fun props(name: String): JsonObject = d.getValue(name).parameters.getValue("properties").jsonObject
        assertThat(props("draft_sms").keys).contains(CONFIRM_ARG)
        assertThat(props("set_timer").keys).contains(CONFIRM_ARG)
        assertThat(props("quick_search").keys).doesNotContain(CONFIRM_ARG)
        assertThat(props("draft_sms").getValue(CONFIRM_ARG).jsonObject.getValue("type").jsonPrimitive.content).isEqualTo("BOOLEAN")
        // original params kept
        assertThat(props("draft_sms").keys).contains("q")
    }
}
