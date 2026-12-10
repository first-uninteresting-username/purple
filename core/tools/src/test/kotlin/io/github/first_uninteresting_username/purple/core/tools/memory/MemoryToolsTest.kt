package io.github.first_uninteresting_username.purple.core.tools.memory

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class MemoryToolsTest {
    private class Fake : MemoryAccess {
        val items = mutableListOf(Memory(1, "Prefers metric units"), Memory(2, "Partner is called Ana"), Memory(3, "Allergic to peanuts"))
        override suspend fun all() = items.toList()
        override suspend fun add(text: String) = (items.maxOf { it.id } + 1).also { items += Memory(it, text) }
        override suspend fun delete(id: Long) = items.removeIf { it.id == id }
    }

    private val fake = Fake()
    private val tools = MemoryTools(fake)
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })

    @Test fun `memory is personal - unlock always, confirm for save and delete`() {
        assertThat(tools.all.map { it.spec.lockScreenAllowed }).containsExactly(false, false, false)
        assertThat(tools.remember.spec.sideEffect).isEqualTo(SideEffect.Creates)
        assertThat(tools.forget.spec.sideEffect).isEqualTo(SideEffect.Deletes)
        assertThat(tools.list.spec.sideEffect).isEqualTo(SideEffect.None)
        assertThat(tools.remember.spec.confirmSummary!!(args("fact" to "Likes tea"))).isEqualTo("Remember: “Likes tea”?")
    }

    @Test fun `remember saves once`() = runTest {
        val r = tools.remember.invoke(args("fact" to "Likes green tea")) as ToolResult.Ok
        assertThat(r.value["remembered"]!!.jsonPrimitive.content).isEqualTo("Likes green tea")
        val again = tools.remember.invoke(args("fact" to "likes green tea!")) as ToolResult.Ok
        assertThat(again.value["already_remembered"]).isNotNull()
        assertThat(fake.items.count { it.text.contains("tea") }).isEqualTo(1)
    }

    @Test fun `forget by words or id, ambiguous lists candidates`() = runTest {
        assertThat((tools.forget.invoke(args("about" to "ana")) as ToolResult.Ok).value["forgotten"]!!.jsonPrimitive.content).isEqualTo("Partner is called Ana")
        assertThat(tools.forget.invoke(args("id" to "3"))).isInstanceOf(ToolResult.Ok::class.java)
        assertThat(fake.items.map { it.id }).containsExactly(1L)
        fake.items += Memory(9, "Prefers dark mode")
        val e = tools.forget.invoke(args("about" to "prefers")) as ToolResult.Error
        assertThat(e.message).contains("#9")
    }

    @Test fun `list memories`() = runTest {
        val r = tools.list.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        assertThat(r.value["memories"]!!.jsonArray).hasSize(3)
    }
}
