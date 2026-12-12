package io.github.first_uninteresting_username.purple.core.live.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ModelToolCaps
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolRegistry
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import org.junit.Test

class SetupAndProfilesTest {
    private fun tool(name: String, lock: Boolean, behavior: ToolBehavior = ToolBehavior.Blocking) = object : Tool {
        override val spec = ToolSpec(name, name, ToolSchema.obj(emptyMap()), behavior, SideEffect.None, lock)
        override suspend fun invoke(args: JsonObject) = ToolResult.Ok(JsonObject(emptyMap()))
    }

    private val registry = ToolRegistry(listOf(tool("quick_search", lock = true, ToolBehavior.NonBlocking), tool("find_contact", lock = false)))

    private fun input(
        model: String = "gemini-4-live", thinking: ThinkingLevel? = null, locked: Boolean = false,
        memories: List<String> = emptyList(), custom: String = "",
    ) = SetupInput(
        model = model, voice = "achird", languageCode = null, thinking = thinking, memories = memories,
        now = ZonedDateTime.of(2026, 12, 10, 9, 30, 0, 0, ZoneId.of("Europe/Warsaw")), locale = Locale.forLanguageTag("pl-PL"),
        customInstructions = custom, registry = registry, locked = locked, proactiveVideo = true,
    )

    @Test fun `the default prompt reads as before, with no gaps where parts don't apply`() {
        val plain = SetupBuilder.build(input()).systemInstruction
        assertThat(plain).isEqualTo(
            SetupBuilder.PERSONA + "\n" + SetupBuilder.languageRule(null) + "\n" + SetupBuilder.replyLength(null) +
                "\n\nNow: Thursday 10 December 2026, 09:30 (Europe/Warsaw). Device locale: pl-PL.",
        )
        val full = SetupBuilder.build(input(locked = true, memories = listOf("Sister is Ana"), custom = "Call me Kai.").copy(textMode = true)).systemInstruction
        assertThat(full).isEqualTo(
            SetupBuilder.PERSONA + "\n" + SetupBuilder.languageRule(null) + "\n" + SetupBuilder.replyLength(null) +
                "\n\nNow: Thursday 10 December 2026, 09:30 (Europe/Warsaw). Device locale: pl-PL." +
                "\nThe phone is locked: personal tools (contacts, messages, calendar, memory, history, phone control) ask the user to unlock first." +
                "\n\n" + SetupBuilder.TEXT_MODE +
                "\n\nThings the user asked you to remember:\n- Sister is Ana" +
                "\n\nThe user's own instructions:\nCall me Kai.",
        )
    }

    @Test fun `an edited prompt fills its placeholders, drops left-out parts and keeps custom instructions last`() {
        val template = "You are Bob.\n\n{memories}\n\n{now}\n{lock_state}\n\n{unknown}"
        val s = SetupBuilder.build(input(locked = false, memories = listOf("Sister is Ana"), custom = "Call me Kai.").copy(promptTemplate = template)).systemInstruction
        assertThat(s).isEqualTo(
            "You are Bob.\n\nThings the user asked you to remember:\n- Sister is Ana" +
                "\n\nNow: Thursday 10 December 2026, 09:30 (Europe/Warsaw). Device locale: pl-PL.\n\n{unknown}" +
                "\n\nThe user's own instructions:\nCall me Kai.",
        )
        assertThat(s).doesNotContain("Purple")
        assertThat(s).doesNotContain(SetupBuilder.replyLength(null))
    }

    @Test fun `English by default, any language from the setting, blank follows the user`() {
        val en = SetupBuilder.build(input().copy(languageCode = "en-US"))
        assertThat(en.systemInstruction).contains("Always speak and reply in English, even when the user speaks or writes another language")
        assertThat(en.languageCode).isNull() // native-audio models reject a language code; the prompt does it
        assertThat(SetupBuilder.languageRule("pl-PL")).contains("Always speak and reply in Polish")
        assertThat(SetupBuilder.languageRule("")).isEqualTo("Reply in the language the user speaks.")
        assertThat(SetupBuilder.PERSONA).doesNotContain("language")
    }

    @Test fun `phone control guide only while its tools are on, delegate line only with delegate_task`() {
        assertThat(SetupBuilder.build(input()).systemInstruction).doesNotContain("Phone control")
        val phone = ToolRegistry(listOf(tool("read_screen", lock = false), tool("tap", lock = false)))
        val withPhone = SetupBuilder.build(input().copy(registry = phone)).systemInstruction
        assertThat(withPhone).contains(io.github.first_uninteresting_username.purple.core.tools.agent.PhonePlaybook.TEXT)
        assertThat(withPhone).doesNotContain("delegate_task")
        val withHelper = ToolRegistry(listOf(tool("read_screen", lock = false), tool("delegate_task", lock = true)))
        assertThat(SetupBuilder.build(input().copy(registry = withHelper)).systemInstruction).contains("hand them to delegate_task")
        val off = phone.withEnabled(mapOf("read_screen" to false))
        assertThat(SetupBuilder.build(input().copy(registry = off)).systemInstruction).doesNotContain("Phone control")
    }

    @Test fun `a blank edited prompt means the default`() {
        assertThat(SetupBuilder.build(input().copy(promptTemplate = "  \n")).systemInstruction)
            .isEqualTo(SetupBuilder.build(input()).systemInstruction)
    }

    @Test fun `system instruction has persona, time, memories and custom instructions in order`() {
        val s = SetupBuilder.build(input(memories = listOf("Sister is Ana"), custom = "Call me Kai.")).systemInstruction
        assertThat(s).startsWith("You are Purple")
        assertThat(s).contains("Thursday 10 December 2026, 09:30 (Europe/Warsaw)")
        assertThat(s).contains("pl-PL")
        assertThat(s.indexOf("Sister is Ana")).isLessThan(s.indexOf("Call me Kai."))
        assertThat(s).doesNotContain("The phone is locked:")
    }

    @Test fun `reply length follows the thinking level, never markdown`() {
        fun instr(level: ThinkingLevel?, model: String = "gemini-4-live") = SetupBuilder.build(input(model = model, thinking = level)).systemInstruction
        assertThat(instr(null)).contains("one to three sentences")
        assertThat(instr(ThinkingLevel.MINIMAL)).contains("one to three sentences")
        assertThat(instr(ThinkingLevel.LOW)).contains("a short paragraph")
        assertThat(instr(ThinkingLevel.MEDIUM)).contains("a few paragraphs")
        assertThat(instr(ThinkingLevel.MEDIUM)).contains("reasoning")
        assertThat(instr(ThinkingLevel.HIGH)).contains("as long as the answer needs")
        // A model without thinking levels stays brief whatever the setting says.
        assertThat(instr(ThinkingLevel.HIGH, model = "gemini-9-live")).contains("one to three sentences")
        ThinkingLevel.entries.forEach { level ->
            assertThat(instr(level)).contains("Never use markdown")
            assertThat(instr(level).split("one to three sentences", "a short paragraph", "a few paragraphs", "as long as the answer needs").size).isEqualTo(2)
        }
    }

    @Test fun `locked phone keeps every tool declared and says so`() {
        val setup = SetupBuilder.build(input(locked = true))
        assertThat(setup.tools.functions.map { it.name }).containsExactly("quick_search", "find_contact")
        assertThat(setup.systemInstruction).contains("The phone is locked:")
    }

    @Test fun `after an unlock the model is told the phone is unlocked`() {
        val s = SetupBuilder.build(input().copy(unlockedSinceLocked = true)).systemInstruction
        assertThat(s).contains("The phone is unlocked now")
        assertThat(s).doesNotContain("The phone is locked:")
    }

    @Test fun `text mode tells the model its replies are read, not heard`() {
        assertThat(SetupBuilder.build(input()).systemInstruction).doesNotContain("typing to you")
        val s = SetupBuilder.build(input(memories = listOf("Sister is Ana")).copy(textMode = true)).systemInstruction
        assertThat(s).contains("typing to you")
        assertThat(s.indexOf("typing to you")).isLessThan(s.indexOf("Sister is Ana"))
    }

    @Test fun `text mode on the sub-agent's model allows markdown instead of show_formatted`() {
        val withTool = ToolRegistry(listOf(tool("show_formatted", lock = true)))
        val s = SetupBuilder.systemInstruction(input(thinking = ThinkingLevel.HIGH).copy(textMode = true, chatModel = true, registry = withTool))
        assertThat(s).contains(SetupBuilder.CHAT_MODE)
        assertThat(s).doesNotContain("without markdown")
        assertThat(s).doesNotContain(SetupBuilder.FORMATTED)
        // Voice mode ignores the flag.
        assertThat(SetupBuilder.systemInstruction(input().copy(chatModel = true))).doesNotContain(SetupBuilder.CHAT_MODE)
    }

    @Test fun `text mode keeps the thinking level's reply length`() {
        ThinkingLevel.entries.forEach { level ->
            val s = SetupBuilder.build(input(thinking = level).copy(textMode = true)).systemInstruction
            assertThat(s).contains(SetupBuilder.replyLength(level))
            assertThat(s).doesNotContain("a little longer")
            assertThat(s).contains("without markdown")
        }
    }

    @Test fun `text mode at medium and high steers lists, tables and code to show_formatted`() {
        val withTool = ToolRegistry(listOf(tool("quick_search", lock = true), tool("show_formatted", lock = true)))
        fun instr(level: ThinkingLevel?, text: Boolean = true, reg: ToolRegistry = withTool) =
            SetupBuilder.build(input(thinking = level).copy(textMode = text, registry = reg)).systemInstruction
        assertThat(instr(ThinkingLevel.MEDIUM)).contains(SetupBuilder.FORMATTED)
        assertThat(instr(ThinkingLevel.HIGH)).contains(SetupBuilder.FORMATTED)
        assertThat(instr(ThinkingLevel.HIGH).indexOf(SetupBuilder.FORMATTED)).isGreaterThan(instr(ThinkingLevel.HIGH).indexOf("typing to you"))
        assertThat(instr(null)).doesNotContain(SetupBuilder.FORMATTED)
        assertThat(instr(ThinkingLevel.LOW)).doesNotContain(SetupBuilder.FORMATTED)
        assertThat(instr(ThinkingLevel.HIGH, text = false)).doesNotContain(SetupBuilder.FORMATTED)
        assertThat(instr(ThinkingLevel.HIGH, reg = registry)).doesNotContain(SetupBuilder.FORMATTED)
        assertThat(instr(ThinkingLevel.HIGH, reg = withTool.withEnabled(mapOf("show_formatted" to false)))).doesNotContain(SetupBuilder.FORMATTED)
    }

    @Test fun `thinking mode forces non-blocking declarations`() {
        val setup = SetupBuilder.build(input(thinking = ThinkingLevel.MEDIUM))
        assertThat(setup.thinkingLevel).isEqualTo(ThinkingLevel.MEDIUM)
        assertThat(setup.tools.functions.map { it.behavior }.toSet()).containsExactly(ToolBehavior.NonBlocking)
    }

    @Test fun `unknown models get conservative setup`() {
        val setup = SetupBuilder.build(input(model = "models/gemini-9-live", thinking = ThinkingLevel.HIGH))
        assertThat(setup.model).isEqualTo("gemini-9-live")
        assertThat(setup.thinkingLevel).isNull()
        assertThat(setup.proactiveVideo).isFalse()
        assertThat(setup.tools.functions.map { it.behavior }.toSet()).containsExactly(null)
    }

    @Test fun `profile tool caps by thinking level`() {
        val p = CapabilityProfile.Gemini4Live
        assertThat(p.toolCaps(null)).isEqualTo(ModelToolCaps.FastMode)
        assertThat(p.toolCaps(ThinkingLevel.MINIMAL)).isEqualTo(ModelToolCaps.FastMode)
        assertThat(p.toolCaps(ThinkingLevel.LOW)).isEqualTo(ModelToolCaps.ThinkingMode)
        assertThat(CapabilityProfile.conservative.toolCaps(null)).isEqualTo(ModelToolCaps.Conservative)
        assertThat(CapabilityProfile.forModel("models/gemini-4-live")).isEqualTo(p)
    }

    @Test fun `thinking switch plans`() {
        assertThat(ThinkingSwitch.plan(null, ThinkingLevel.MINIMAL)).isEqualTo(ThinkingSwitch.None)
        assertThat(ThinkingSwitch.plan(null, ThinkingLevel.LOW)).isEqualTo(ThinkingSwitch.Reseed)
        assertThat(ThinkingSwitch.plan(ThinkingLevel.MINIMAL, ThinkingLevel.HIGH)).isEqualTo(ThinkingSwitch.Reseed)
        assertThat(ThinkingSwitch.plan(ThinkingLevel.LOW, ThinkingLevel.HIGH)).isEqualTo(ThinkingSwitch.Resume)
        assertThat(ThinkingSwitch.plan(ThinkingLevel.MEDIUM, null)).isEqualTo(ThinkingSwitch.Reseed)
        assertThat(ThinkingSwitch.plan(ThinkingLevel.LOW, ThinkingLevel.LOW)).isEqualTo(ThinkingSwitch.None)
    }

    @Test fun `close reasons classify like the real server (docs verify)`() {
        assertThat(LiveErrors.fromClose(1007, "API key not valid. Please pass a valid API key.")).isEqualTo(LiveFailure.InvalidKey)
        assertThat(LiveErrors.fromClose(1008, "models/x is not found for API version v1beta, or is not supported for bidiGenerateContent")).isEqualTo(LiveFailure.ModelUnavailable)
        assertThat(LiveErrors.fromClose(1011, "You exceeded your current quota, please check your plan")).isEqualTo(LiveFailure.QuotaExceeded)
        assertThat(LiveErrors.fromClose(1007, "Invalid JSON payload received. Unknown name \"bogus\"")).isEqualTo(LiveFailure.Protocol)
        assertThat(LiveErrors.fromClose(1007, "Cannot resume session with a different model or thinking_level mode")).isEqualTo(LiveFailure.ResumeRejected)
        assertThat(LiveErrors.fromClose(1011, "Internal error")).isEqualTo(LiveFailure.Server)
        assertThat(LiveErrors.fromClose(1006, null)).isEqualTo(LiveFailure.Network)
        assertThat(LiveErrors.fromThrowable(java.io.IOException("reset"))).isEqualTo(LiveFailure.Network)
        assertThat(LiveErrors.fromThrowable(java.io.IOException("x", SecurityException("Permission denied (missing INTERNET permission?)"))))
            .isEqualTo(LiveFailure.NoNetworkPermission)
        assertThat(LiveFailure.Network.retryable).isTrue()
        assertThat(LiveFailure.InvalidKey.retryable).isFalse()
    }
}
