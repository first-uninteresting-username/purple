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
    val proactiveVideo: Boolean,
    val resumptionHandle: String? = null,
    /** Text mode: the user types and reads; the model's audio isn't played (PLAN.md "Modes"). */
    val textMode: Boolean = false,
)

object SetupBuilder {
    /** The display tool's name (core:tools `DisplayTools`). */
    private const val SHOW_FORMATTED = "show_formatted"

    /**
     * Live native-audio models only answer in audio, so text mode still gets audio: the app mutes
     * it and shows the output transcription. This tells the model to write for reading; the reply
     * length still follows the thinking level ([replyLength]).
     */
    const val TEXT_MODE = """Right now the user is typing to you and reads your replies on screen; your voice is not played.
Reply as in a chat, in plain sentences without markdown, keeping to the reply length above."""

    /**
     * Text mode at Medium/High (user, 2026-12-11): longer answers may be formatted. The reply itself
     * is a speech transcript and can't carry markdown, so formatted parts go through the
     * `show_formatted` tool, which shows a card in the conversation.
     */
    const val FORMATTED = """When part of an answer reads better formatted (a list, steps, a table, code), put that part in show_formatted as markdown instead of saying it, and say in a sentence what you've shown."""

    const val PERSONA = """You are Purple, a voice assistant on the user's Android phone.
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
            tools = tools(input.registry, input.locked, thinking, profile),
            voice = input.voice,
            languageCode = input.languageCode,
            thinkingLevel = thinking,
            resumptionHandle = input.resumptionHandle,
            proactiveVideo = input.proactiveVideo && profile.proactiveVideo,
        )
    }

    /** Tool set for the current lock state; also used for `contextUpdate` when the lock state changes. */
    fun tools(registry: ToolRegistry, locked: Boolean, thinking: ThinkingLevel?, profile: CapabilityProfile): LiveTools =
        LiveTools(registry.declarations(locked, profile.toolCaps(thinking)))

    /**
     * How long replies may be at a thinking level (user, 2026-12-10): the more the model thinks,
     * the more it may say. Levels the model doesn't support count as Fast.
     */
    fun replyLength(level: ThinkingLevel?): String = when (level) {
        null, ThinkingLevel.MINIMAL -> "Speak briefly: one to three sentences, then offer to go deeper if there is more."
        ThinkingLevel.LOW -> "Answer in a short paragraph, then offer to go deeper if there is more."
        ThinkingLevel.MEDIUM -> "Answer in a few paragraphs when the question needs it; walk through your reasoning when that helps."
        ThinkingLevel.HIGH -> "Answer as long as the answer needs; structured spoken explanations (first, second, finally) are fine."
    }

    fun systemInstruction(input: SetupInput): String = buildString {
        val profile = CapabilityProfile.forModel(input.model)
        append(PERSONA.trimIndent())
        append('\n').append(replyLength(input.thinking?.takeIf { profile.supportsThinking(it) }))
        append("\n\nNow: ")
        append(input.now.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH)))
        append(" (").append(input.now.zone.id).append("). Device locale: ").append(input.locale.toLanguageTag()).append('.')
        if (input.locked) {
            append("\nThe phone is locked: personal tools (contacts, messages, calendar, memory, history, phone control) ")
            append("need the user to unlock first.")
        }
        if (input.textMode) {
            append("\n\n").append(TEXT_MODE.trimIndent())
            val level = input.thinking?.takeIf { profile.supportsThinking(it) }
            if ((level == ThinkingLevel.MEDIUM || level == ThinkingLevel.HIGH) && input.registry.isEnabled(SHOW_FORMATTED)) {
                append('\n').append(FORMATTED)
            }
        }
        if (input.memories.isNotEmpty()) {
            append("\n\nThings the user asked you to remember:")
            input.memories.forEach { append("\n- ").append(it.replace('\n', ' ')) }
        }
        if (input.customInstructions.isNotBlank()) {
            append("\n\nThe user's own instructions:\n").append(input.customInstructions.trim())
        }
    }
}
