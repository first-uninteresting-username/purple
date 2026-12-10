package io.github.first_uninteresting_username.purple.core.live.session

import io.github.first_uninteresting_username.purple.core.tools.ToolRegistry
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Inputs for a session's setup, gathered by the app from settings, memory and device state. */
data class SetupInput(
    val model: String,
    val voice: String?,
    val languageCode: String?,
    val thinking: ThinkingLevel?,
    val memories: List<String>,
    val now: ZonedDateTime,
    val locale: Locale,
    val customInstructions: String,
    val registry: ToolRegistry,
    val locked: Boolean,
    val googleGrounding: Boolean,
    val proactiveVideo: Boolean,
    val resumptionHandle: String? = null,
    /** Text mode: the user types and reads; the model's audio isn't played (PLAN.md "Modes"). */
    val textMode: Boolean = false,
)

object SetupBuilder {
    /**
     * Live native-audio models only answer in audio, so text mode still gets audio: the app mutes
     * it and shows the output transcription. This tells the model to write for reading.
     */
    const val TEXT_MODE = """Right now the user is typing to you and reads your replies on screen; your voice is not played.
Reply as in a chat: you may go a little longer when it helps, still in plain sentences without markdown."""

    const val PERSONA = """You are Purple, a voice assistant on the user's Android phone.
Speak briefly: one to three sentences, then offer to go deeper if there is more.
Never use markdown, lists or URLs in speech; name sources in words ("according to the BBC").
Reply in the language the user speaks; default to English.
Use your tools for current facts, actions on the phone and the user's personal data instead of guessing.
If a tool says the phone is locked or a contact isn't visible to Purple, tell the user that plainly."""

    fun build(input: SetupInput): LiveSetup {
        val profile = CapabilityProfile.forModel(input.model)
        val thinking = input.thinking?.takeIf { profile.supportsThinking(it) }
        return LiveSetup(
            model = input.model.removePrefix("models/"),
            systemInstruction = systemInstruction(input),
            tools = tools(input.registry, input.locked, thinking, input.googleGrounding, profile),
            voice = input.voice,
            languageCode = input.languageCode,
            thinkingLevel = thinking,
            resumptionHandle = input.resumptionHandle,
            proactiveVideo = input.proactiveVideo && profile.proactiveVideo,
        )
    }

    /** Tool set for the current lock state; also used for `contextUpdate` when the lock state changes. */
    fun tools(registry: ToolRegistry, locked: Boolean, thinking: ThinkingLevel?, googleGrounding: Boolean, profile: CapabilityProfile): LiveTools {
        val grounding = googleGrounding && profile.googleSearch
        val functions = if (grounding && !profile.groundingWithFunctions) emptyList() else registry.declarations(locked, profile.toolCaps(thinking))
        return LiveTools(functions, grounding)
    }

    fun systemInstruction(input: SetupInput): String = buildString {
        append(PERSONA.trimIndent())
        append("\n\nNow: ")
        append(input.now.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH)))
        append(" (").append(input.now.zone.id).append("). Device locale: ").append(input.locale.toLanguageTag()).append('.')
        if (input.locked) {
            append("\nThe phone is locked: personal tools (contacts, messages, calendar, memory, history, phone control) ")
            append("need the user to unlock first.")
        }
        if (input.textMode) append("\n\n").append(TEXT_MODE.trimIndent())
        if (input.memories.isNotEmpty()) {
            append("\n\nThings the user asked you to remember:")
            input.memories.forEach { append("\n- ").append(it.replace('\n', ' ')) }
        }
        if (input.customInstructions.isNotBlank()) {
            append("\n\nThe user's own instructions:\n").append(input.customInstructions.trim())
        }
    }
}
