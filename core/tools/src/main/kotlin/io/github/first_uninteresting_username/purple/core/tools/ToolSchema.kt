package io.github.first_uninteresting_username.purple.core.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Builders for the Gemini OpenAPI-subset schema used by function declarations. */
object ToolSchema {
    fun string(description: String, enum: List<String>? = null) = buildJsonObject {
        put("type", "STRING")
        put("description", description)
        if (enum != null) put("enum", JsonArray(enum.map(::JsonPrimitive)))
    }

    fun integer(description: String) = buildJsonObject { put("type", "INTEGER"); put("description", description) }

    fun number(description: String) = buildJsonObject { put("type", "NUMBER"); put("description", description) }

    fun boolean(description: String) = buildJsonObject { put("type", "BOOLEAN"); put("description", description) }

    fun array(description: String, items: JsonObject) = buildJsonObject {
        put("type", "ARRAY"); put("description", description); put("items", items)
    }

    fun obj(properties: Map<String, JsonObject>, required: List<String> = emptyList()) = buildJsonObject {
        put("type", "OBJECT")
        put("properties", JsonObject(properties))
        if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
    }
}
