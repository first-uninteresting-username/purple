package io.github.first_uninteresting_username.purple.core.t3

import io.github.first_uninteresting_username.purple.core.t3.T3Json.arr
import io.github.first_uninteresting_username.purple.core.t3.T3Json.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** What a thread is waiting for: an approval or questions (transcript `approval_request` / `user_input_request`). */
sealed interface PendingRequest {
    val requestId: String

    /** [options] = (decision wire value, label), e.g. ("accept", "Yes"); empty = the standard four. */
    data class Approval(
        override val requestId: String,
        val kind: String,
        val prompt: String?,
        val reason: String?,
        val options: List<Pair<String, String>>,
    ) : PendingRequest

    data class Questions(override val requestId: String, val questions: List<Question>) : PendingRequest

    data class Question(
        val id: String,
        val header: String,
        val question: String,
        /** (label, value sent back). */
        val options: List<Pair<String, String>>,
        val multiSelect: Boolean,
        val allowCustom: Boolean,
    )

    companion object {
        val DECISIONS = listOf("accept", "acceptForSession", "acceptAlways", "decline", "cancel")
    }
}

/** A file the thread changed (latest checkpoint), with line counts. */
data class ChangedFile(val path: String, val additions: Int, val deletions: Int)

/** A model T3 Code can run, with its reasoning-effort control if it has one. */
data class T3Model(
    val instanceId: String,
    val provider: String,
    val slug: String,
    val name: String,
    val aliases: List<String>,
    val isDefault: Boolean,
    /** Option id of the effort control (e.g. "reasoningEffort") and its choices (id, label). */
    val effortOptionId: String?,
    val effortChoices: List<Pair<String, String>>,
)

object T3Details {
    private fun items(transcript: JsonObject): List<JsonObject> =
        (transcript.arr("items").ifEmpty { transcript.arr("visibleTurnItems") })
            .mapNotNull { ((it as? JsonObject)?.get("item") as? JsonObject) ?: (it as? JsonObject) }

    /** The pending request [requestId] (or the newest unanswered one when null). */
    fun pendingRequest(transcript: JsonObject, requestId: String?): PendingRequest? {
        val candidates = items(transcript).filter { it.str("type") == "approval_request" || it.str("type") == "user_input_request" }
        val item = (if (requestId != null) candidates.lastOrNull { it.str("requestId") == requestId } else null)
            ?: candidates.lastOrNull { it["questionAnswer"] == null && it.str("status") != "completed" }
            ?: return null
        val id = item.str("requestId") ?: return null
        return when (item.str("type")) {
            "approval_request" -> PendingRequest.Approval(
                requestId = id,
                kind = item.str("requestKind") ?: "permission",
                prompt = item.str("prompt"),
                reason = item.str("reason"),
                options = item.arr("options").mapNotNull { o ->
                    val obj = o as? JsonObject ?: return@mapNotNull null
                    val d = obj.str("decision") ?: return@mapNotNull null
                    d to (obj.str("label") ?: d)
                },
            )
            else -> PendingRequest.Questions(
                requestId = id,
                questions = item.arr("questions").mapNotNull { q ->
                    val obj = q as? JsonObject ?: return@mapNotNull null
                    PendingRequest.Question(
                        id = obj.str("id") ?: return@mapNotNull null,
                        header = obj.str("header") ?: "",
                        question = obj.str("question") ?: "",
                        options = obj.arr("options").mapNotNull { o ->
                            val oo = o as? JsonObject ?: return@mapNotNull null
                            val label = oo.str("label") ?: return@mapNotNull null
                            label to (oo.str("value") ?: label)
                        },
                        multiSelect = (obj["multiSelect"] as? JsonPrimitive)?.booleanOrNull == true,
                        allowCustom = (obj["allowCustomAnswer"] as? JsonPrimitive)?.booleanOrNull != false,
                    )
                },
            )
        }
    }

    /** Files changed in the thread's latest checkpoint (else from file-change items), biggest first. */
    fun changedFiles(transcript: JsonObject): List<ChangedFile> {
        val all = items(transcript)
        val checkpoint = all.lastOrNull { it.str("type") == "checkpoint" && it.arr("files").isNotEmpty() }
        val files = checkpoint?.arr("files")?.mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            ChangedFile(o.str("path") ?: return@mapNotNull null, o.int("additions"), o.int("deletions"))
        } ?: all.filter { it.str("type") == "file_change" }.mapNotNull { o ->
            ChangedFile(o.str("fileName") ?: return@mapNotNull null, o.int("additions"), o.int("deletions"))
        }.groupBy { it.path }.map { (p, l) -> ChangedFile(p, l.sumOf { it.additions }, l.sumOf { it.deletions }) }
        return files.sortedByDescending { it.additions + it.deletions }
    }

    /** Models of the enabled, installed providers in a `server.getConfig` result. */
    fun models(config: JsonObject): List<T3Model> = config.arr("providers").flatMap { p ->
        val provider = p as? JsonObject ?: return@flatMap emptyList()
        val enabled = (provider["enabled"] as? JsonPrimitive)?.booleanOrNull != false
        val installed = (provider["installed"] as? JsonPrimitive)?.booleanOrNull != false
        val instance = provider.str("instanceId") ?: return@flatMap emptyList()
        if (!enabled || !installed) return@flatMap emptyList()
        val providerName = provider.str("displayName") ?: provider.str("driver") ?: instance
        provider.arr("models").mapNotNull { m ->
            val model = m as? JsonObject ?: return@mapNotNull null
            if ((model["isLegacy"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            val effort = (model["capabilities"] as? JsonObject)?.arr("optionDescriptors")
                ?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { d -> d.str("type") == "select" && (d.str("role") == "reasoning" || d.str("id")?.lowercase()?.let { "effort" in it || "reasoning" in it || "thought" in it } == true) }
            T3Model(
                instanceId = instance,
                provider = providerName,
                slug = model.str("slug") ?: return@mapNotNull null,
                name = model.str("name") ?: model.str("slug")!!,
                aliases = model.arr("aliases").mapNotNull { (it as? JsonPrimitive)?.content } + listOfNotNull(model.str("shortName")),
                isDefault = (model["isDefault"] as? JsonPrimitive)?.booleanOrNull == true,
                effortOptionId = effort?.str("id"),
                effortChoices = effort?.arr("options")?.mapNotNull { c ->
                    val o = c as? JsonObject ?: return@mapNotNull null
                    (o.str("id") ?: return@mapNotNull null) to (o.str("label") ?: o.str("id")!!)
                }.orEmpty(),
            )
        }
    }

    /** Best model for a spoken name: exact slug/name/alias, else the only one containing every word. */
    fun findModel(models: List<T3Model>, query: String): T3Model? {
        val q = query.trim().lowercase()
        fun keys(m: T3Model) = (listOf(m.slug, m.name, "${m.provider} ${m.name}") + m.aliases).map { it.lowercase() }
        models.firstOrNull { m -> keys(m).any { it == q } }?.let { return it }
        val words = q.split(Regex("[\\s\\-_.]+")).filter { it.isNotEmpty() }
        val hits = models.filter { m -> val k = keys(m).joinToString(" ").replace(Regex("[\\-_.]"), " "); words.all { it in k } }
        return hits.singleOrNull() ?: hits.firstOrNull { it.isDefault }
    }

    /** The effort choice id matching a spoken level ("high", "extra high"), or null. */
    fun findEffort(model: T3Model, query: String): String? {
        val q = query.trim().lowercase().replace(Regex("[\\s\\-_]+"), "")
        return model.effortChoices.firstOrNull { (id, label) ->
            id.lowercase().replace(Regex("[\\s\\-_]+"), "") == q || label.lowercase().replace(Regex("[\\s\\-_]+"), "") == q
        }?.first
    }

    /** [selection] with option [id] set to [value]; options may come as an array or a legacy object. */
    fun withOption(selection: JsonObject, id: String, value: String): JsonObject {
        val existing: List<JsonObject> = when (val o = selection["options"]) {
            is JsonArray -> o.mapNotNull { it as? JsonObject }
            is JsonObject -> o.entries.map { (k, v) -> JsonObject(mapOf("id" to JsonPrimitive(k), "value" to v)) }
            else -> emptyList()
        }
        val options = existing.filter { it.str("id") != id } + JsonObject(mapOf("id" to JsonPrimitive(id), "value" to JsonPrimitive(value)))
        return JsonObject(selection + ("options" to JsonArray(options)))
    }

    fun modelSelection(model: T3Model, effortId: String?): JsonObject {
        val base = JsonObject(mapOf("instanceId" to JsonPrimitive(model.instanceId), "model" to JsonPrimitive(model.slug)))
        return if (effortId != null && model.effortOptionId != null) withOption(base, model.effortOptionId, effortId) else base
    }

    private fun JsonObject.int(key: String): Int = ((this[key] as? JsonPrimitive)?.intOrNull) ?: 0
}
