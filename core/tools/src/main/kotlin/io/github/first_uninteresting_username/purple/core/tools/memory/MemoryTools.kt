package io.github.first_uninteresting_username.purple.core.tools.memory

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class Memory(val id: Long, val text: String)

/** The memories table, as the tools see it. */
interface MemoryAccess {
    suspend fun all(): List<Memory>
    suspend fun add(text: String): Long
    suspend fun delete(id: Long): Boolean
}

/**
 * Local memory (PLAN.md "History, memory"): facts about the user kept on the phone and put into
 * the system instruction at session start. Memory is personal: every tool needs an unlocked
 * phone; saving and deleting ask first (they create/delete data).
 */
class MemoryTools(private val memories: MemoryAccess) {
    private fun spec(name: String, description: String, params: JsonObject, sideEffect: SideEffect, confirm: ((JsonObject) -> String)? = null) = ToolSpec(
        name = name, description = description, parameters = params,
        behavior = ToolBehavior.NonBlocking, sideEffect = sideEffect, lockScreenAllowed = false,
        scheduling = ResultScheduling.WhenIdle, confirmSummary = confirm,
    )

    val remember: Tool = tool(
        spec(
            "remember",
            "Save a lasting fact or preference about the user for future conversations (only when the user asks you to remember it, or clearly wants it kept).",
            ToolSchema.obj(mapOf("fact" to ToolSchema.string("The fact, as a short third-person sentence, e.g. \"Prefers metric units\".")), required = listOf("fact")),
            SideEffect.Creates,
            confirm = { a -> "Remember: “${a.str("fact").orEmpty()}”?" },
        ),
    ) { args ->
        val fact = args.str("fact") ?: return@tool missing("fact")
        if (fact.length > MAX_FACT_CHARS) return@tool ToolResult.Error("That's too long to remember; keep it to one short sentence.")
        val existing = memories.all().firstOrNull { normalize(it.text) == normalize(fact) }
        if (existing != null) return@tool ToolResult.Ok(buildJsonObject { put("already_remembered", existing.text) })
        val id = memories.add(fact)
        ToolResult.Ok(buildJsonObject { put("remembered", fact); put("id", id) })
    }

    val forget: Tool = tool(
        spec(
            "forget",
            "Delete a remembered fact. Pass words from it (or its id from list_memories).",
            ToolSchema.obj(mapOf(
                "about" to ToolSchema.string("Words from the fact to forget."),
                "id" to ToolSchema.integer("The memory id, if known."),
            )),
            SideEffect.Deletes,
            confirm = { a -> "Forget “${a.str("about") ?: "memory #" + a.str("id").orEmpty()}”?" },
        ),
    ) { args ->
        val all = memories.all()
        val target = args.str("id")?.toLongOrNull()?.let { id -> all.firstOrNull { it.id == id } }
            ?: args.str("about")?.let { about -> match(all, about) }
            ?: return@tool if (args.str("about") == null && args.str("id") == null) missing("about")
            else ToolResult.Error("No single memory matches. Memories: " + all.joinToString { "#${it.id} “${it.text}”" })
        memories.delete(target.id)
        ToolResult.Ok(buildJsonObject { put("forgotten", target.text) })
    }

    val list: Tool = tool(
        spec("list_memories", "List what Purple remembers about the user.", ToolSchema.obj(emptyMap()), SideEffect.None),
    ) { _ ->
        val all = memories.all()
        ToolResult.Ok(buildJsonObject {
            putJsonArray("memories") { all.forEach { m -> add(buildJsonObject { put("id", m.id); put("text", m.text) }) } }
            if (all.isEmpty()) put("note", "Nothing remembered yet.")
        })
    }

    val all: List<Tool> = listOf(remember, forget, list)

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject) = body(args)
    }

    private fun missing(name: String) = ToolResult.Error("Missing required argument '$name'.")

    companion object {
        const val MAX_FACT_CHARS = 300

        /** The one memory containing all the words, or null (none or several). */
        fun match(all: List<Memory>, about: String): Memory? {
            val words = normalize(about).split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) return null
            return all.filter { m -> val t = normalize(m.text); words.all { it in t } }.singleOrNull()
        }

        private fun normalize(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
