package io.github.first_uninteresting_username.purple.core.live.session

import io.github.first_uninteresting_username.purple.core.tools.ToolRegistry
import io.github.first_uninteresting_username.purple.core.tools.agent.PhonePlaybook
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
    /** The phone was locked earlier in this session and is unlocked now: the model is told so. */
    val unlockedSinceLocked: Boolean = false,
    val resumptionHandle: String? = null,
    /** Text mode: the user types and reads; the model's audio isn't played (PLAN.md "Modes"). */
    val textMode: Boolean = false,
    /** The user's edited main prompt (Settings → Advanced); null = [SetupBuilder.DEFAULT_PROMPT]. */
    val promptTemplate: String? = null,
    /** Text mode answered by the sub-agent's text model instead of Live: replies may use markdown. */
    val chatModel: Boolean = false,
)

object SetupBuilder {
    /** The sub-agent tool's name (core:tools `DelegateTools`). */
    private const val DELEGATE_TASK = "delegate_task"

    /**
     * The language rule (user, 2026-12-11): Purple speaks the set language (English by default) even
     * when the user speaks another; a blank setting follows the user's language.
     */
    fun languageRule(code: String?): String {
        val tag = code?.trim().orEmpty()
        if (tag.isEmpty()) return "Reply in the language the user speaks."
        val name = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.ENGLISH).ifBlank { tag }
        return "Always speak and reply in $name, even when the user speaks or writes another language, unless they ask you to translate something."
    }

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
     * Text mode on the sub-agent's text model (user, 2026-12-12): its reply is real text, so
     * markdown is shown formatted and the speech-only rules above don't apply.
     */
    const val CHAT_MODE = """Right now the user is typing to you and reads your replies on screen; you are answering in text, not speech.
This overrides the speech rules above: markdown (lists, tables, code, links) is fine and is shown formatted. Keep replies as short as the question allows."""

    /**
     * Text mode at Medium/High (user, 2026-12-11): longer answers may be formatted. The reply itself
     * is a speech transcript and can't carry markdown, so formatted parts go through the
     * `show_formatted` tool, which shows a card in the conversation.
     */
    const val FORMATTED = """When part of an answer reads better formatted (a list, steps, a table, code), put that part in show_formatted as markdown instead of saying it, and say in a sentence what you've shown."""

    const val PERSONA = """You are Purple, a voice assistant on the user's Android phone.
Never use markdown, lists or URLs in speech; name sources in words ("according to the BBC").
Use your tools for current facts, actions on the phone and the user's personal data instead of guessing.
If a tool says the phone is locked or a contact isn't visible to Purple, tell the user that plainly."""

    fun build(input: SetupInput): LiveSetup {
        val profile = CapabilityProfile.forModel(input.model)
        val thinking = input.thinking?.takeIf { profile.supportsThinking(it) }
        return LiveSetup(
            model = input.model.removePrefix("models/"),
            systemInstruction = systemInstruction(input),
            tools = tools(input.registry, thinking, profile),
            voice = input.voice,
            // Native-audio Live models choose the language themselves and don't support an explicit
            // language code (Live API docs, "Change voice and language"): the language is locked
            // through the system instruction ([languageRule]) instead.
            languageCode = null,
            thinkingLevel = thinking,
            resumptionHandle = input.resumptionHandle,
            proactiveVideo = input.proactiveVideo && profile.proactiveVideo,
        )
    }

    /**
     * The declared tool set. It doesn't depend on the lock state: personal tools stay declared on
     * the lock screen and the dispatcher asks the user to unlock when one is called (PLAN.md "Lock
     * screen"). A tool set that followed the lock state went stale whenever an unlock was missed,
     * and Purple then acted locked on an unlocked phone.
     */
    fun tools(registry: ToolRegistry, thinking: ThinkingLevel?, profile: CapabilityProfile): LiveTools =
        LiveTools(registry.declarations(locked = false, caps = profile.toolCaps(thinking)))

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

    /**
     * Placeholders the app fills in when it builds the main prompt. Each one is replaced by its text,
     * or by nothing when it doesn't apply (not locked, voice mode, no memories); a placeholder left
     * out of an edited prompt drops that part.
     */
    enum class Slot(val token: String, val label: String) {
        LANGUAGE("{language}", "the language rule (Settings → Advanced → Language; English by default)"),
        PHONE_CONTROL("{phone_control}", "how to use phone control well, while its tools are on"),
        REPLY_LENGTH("{reply_length}", "how long replies may be at the current thinking level"),
        NOW("{now}", "date, time, time zone and device locale"),
        LOCK_STATE("{lock_state}", "the note that the phone is locked, while it is (or that it was unlocked again)"),
        TEXT_MODE("{text_mode}", "text-mode rules, and the show_formatted tool rule at Medium/High thinking"),
        MEMORIES("{memories}", "the things the user asked Purple to remember"),
    }

    /** The built-in main prompt. The custom instructions are added after it, not part of it. */
    val DEFAULT_PROMPT: String = PERSONA.trimIndent() + """
{language}
{reply_length}

{phone_control}

{now}
{lock_state}

{text_mode}

{memories}"""

    fun systemInstruction(input: SetupInput): String {
        val profile = CapabilityProfile.forModel(input.model)
        val level = input.thinking?.takeIf { profile.supportsThinking(it) }
        val values = mapOf(
            Slot.LANGUAGE to languageRule(input.languageCode),
            Slot.PHONE_CONTROL to if (!input.registry.isEnabled(PhonePlaybook.READ_SCREEN)) "" else buildString {
                append(PhonePlaybook.TEXT)
                if (input.registry.isEnabled(DELEGATE_TASK)) append('\n').append(PhonePlaybook.DELEGATE)
            },
            Slot.REPLY_LENGTH to replyLength(level),
            Slot.NOW to "Now: " + input.now.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH)) +
                " (" + input.now.zone.id + "). Device locale: " + input.locale.toLanguageTag() + ".",
            Slot.LOCK_STATE to when {
                input.locked -> "The phone is locked: personal tools (contacts, messages, calendar, memory, history, phone control) ask the user to unlock first."
                input.unlockedSinceLocked -> "The phone is unlocked now: every tool works without unlocking, even if it was locked earlier in this conversation."
                else -> ""
            },
            Slot.TEXT_MODE to if (!input.textMode) "" else if (input.chatModel) CHAT_MODE else buildString {
                append(TEXT_MODE.trimIndent())
                if ((level == ThinkingLevel.MEDIUM || level == ThinkingLevel.HIGH) && input.registry.isEnabled(SHOW_FORMATTED)) {
                    append('\n').append(FORMATTED)
                }
            },
            Slot.MEMORIES to if (input.memories.isEmpty()) "" else buildString {
                append("Things the user asked you to remember:")
                input.memories.forEach { append("\n- ").append(it.replace('\n', ' ')) }
            },
        )
        val template = input.promptTemplate?.takeIf { it.isNotBlank() } ?: DEFAULT_PROMPT
        var text = template.replace("\r\n", "\n")
        values.forEach { (slot, value) -> text = text.replace(slot.token, value) }
        // Empty slots leave blank lines behind; more than one blank line in a row means nothing.
        text = text.lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
        if (input.customInstructions.isNotBlank()) {
            text += "\n\nThe user's own instructions:\n" + input.customInstructions.trim()
        }
        return text
    }
}
