package io.github.first_uninteresting_username.purple.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.audio.AudioFocusState
import io.github.first_uninteresting_username.purple.core.data.cost.CostTracker
import io.github.first_uninteresting_username.purple.core.live.session.LiveEvent
import io.github.first_uninteresting_username.purple.core.live.session.LiveException
import io.github.first_uninteresting_username.purple.core.live.session.LiveFailure
import io.github.first_uninteresting_username.purple.core.live.session.LiveUsage
import io.github.first_uninteresting_username.purple.core.live.session.SetupInput
import io.github.first_uninteresting_username.purple.core.live.session.ThinkingLevel
import io.github.first_uninteresting_username.purple.core.data.db.PriorConversation
import io.github.first_uninteresting_username.purple.core.data.db.PriorTurn
import io.github.first_uninteresting_username.purple.core.live.state.EarconKind
import io.github.first_uninteresting_username.purple.core.live.state.Presence
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolPresentation
import io.github.first_uninteresting_username.purple.core.tools.ToolRegistry
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import io.github.first_uninteresting_username.purple.core.tools.ConfirmationDecision
import io.github.first_uninteresting_username.purple.feature.sheet.Speaker
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionControllerTest {
    private val connector = FakeConnector()
    private val audio = FakeAudio()
    private val usage = FakeUsageDao()
    private val effects = mutableListOf<SessionEffect>()
    private var locked = false

    private val search = GatedTool(spec("quick_search", ToolPresentation.Search, SideEffect.None, lockScreen = true, behavior = ToolBehavior.NonBlocking))
    private val sms = GatedTool(spec("draft_sms", ToolPresentation.General, SideEffect.Sends, lockScreen = false, behavior = ToolBehavior.Blocking))
    private val registry = ToolRegistry(listOf(search, sms))

    private fun spec(name: String, p: ToolPresentation, se: SideEffect, lockScreen: Boolean, behavior: ToolBehavior) = ToolSpec(
        name = name, description = name, parameters = ToolSchema.obj(emptyMap(), emptyList()),
        behavior = behavior, sideEffect = se, lockScreenAllowed = lockScreen, presentation = p,
    )

    /** The sub-agent's model for text mode (null = text mode stays on Live). */
    private var textChat: TextChatFactory? = null

    private fun config(silence: Int? = 10) = SessionConfig(
        input = SetupInput(
            model = "gemini-4-live", voice = null, languageCode = null, thinking = null, memories = emptyList(),
            now = ZonedDateTime.of(2026, 12, 10, 8, 0, 0, 0, ZoneOffset.UTC), locale = Locale.UK, customInstructions = "",
            registry = registry, locked = locked, proactiveVideo = false,
        ),
        silenceTimeout = silence?.seconds,
        textChat = textChat,
    )

    private fun TestScope.controller(silence: Int? = 10, history: FakeHistoryStore? = null) = SessionController(
        scope = backgroundScope,
        connector = connector,
        audio = audio,
        config = { config(silence) },
        costTracker = CostTracker(usage, Clock.fixed(Instant.parse("2026-12-10T08:00:00Z"), ZoneOffset.UTC)),
        lockState = { locked },
        unlocker = { false },
        effects = { effects += it },
        history = history,
    )

    private fun TestScope.live(c: SessionController): FakeLiveSession {
        c.start()
        runCurrent()
        connector.last.emit(LiveEvent.SetupComplete)
        runCurrent()
        return connector.last
    }

    @Test fun `start connects, opens the mic and listens`() = runTest {
        val c = controller()
        c.start()
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Connecting)
        assertThat(audio.started).isTrue()
        audio.mic.emit(byteArrayOf(1, 2)) // spoken while connecting: kept as pre-roll
        runCurrent()
        connector.last.emit(LiveEvent.SetupComplete)
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        assertThat(effects).contains(SessionEffect.Earcon(EarconKind.ListenStart))
        audio.mic.emit(byteArrayOf(3, 4))
        runCurrent()
        assertThat(connector.last.audioSent.map { it.toList() }).containsExactly(listOf<Byte>(1, 2), listOf<Byte>(3, 4)).inOrder()
    }

    @Test fun `model audio plays and the turn ends back in listening`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.OutputTranscript("Hi"))
        s.emit(LiveEvent.Audio(byteArrayOf(9, 9)))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Speaking)
        assertThat(audio.played).hasSize(1)
        s.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        assertThat(audio.turnEnds).isAtLeast(1)
        assertThat(c.ui.value.captions.single().speaker).isEqualTo(Speaker.Model)
        assertThat(c.ui.value.captions.single().text).isEqualTo("Hi")
    }

    @Test fun `server interruption flushes playback`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.Audio(byteArrayOf(1, 1)))
        s.emit(LiveEvent.Interrupted)
        runCurrent()
        assertThat(audio.flushes).isEqualTo(1)
        assertThat(c.ui.value.presence).isEqualTo(Presence.UserSpeaking)
    }

    @Test fun `tapping the shape drops the rest of the model turn`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.Audio(byteArrayOf(1, 1)))
        runCurrent()
        c.tapShape()
        s.emit(LiveEvent.Audio(byteArrayOf(2, 2)))
        s.emit(LiveEvent.OutputTranscript("ignored"))
        runCurrent()
        assertThat(audio.played).hasSize(1)
        assertThat(c.ui.value.captions.joinToString { it.text }).doesNotContain("ignored")
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
    }

    @Test fun `user voice activity shows the user speaking`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.VoiceActivity(true))
        s.emit(LiveEvent.InputTranscript("Weather?"))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.UserSpeaking)
        s.emit(LiveEvent.VoiceActivity(false))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Thinking)
        assertThat(c.ui.value.captions.single().speaker).isEqualTo(Speaker.User)
    }

    @Test fun `tool calls run through the dispatcher and answer the model`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.ToolCalls(listOf(ToolCall("c1", "quick_search", JsonObject(mapOf("query" to JsonPrimitive("x")))))))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Searching)
        assertThat(effects).contains(SessionEffect.HapticTick)
        search.gate.complete(ToolResult.Ok(JsonObject(mapOf("ok" to JsonPrimitive(true)))))
        runCurrent()
        assertThat(s.toolResponses.single().id).isEqualTo("c1")
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
    }

    @Test fun `side-effect tools wait for the confirm chip`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.ToolCalls(listOf(ToolCall("c2", "draft_sms", JsonObject(emptyMap())))))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Confirm)
        assertThat(c.ui.value.confirmation).isNotNull()
        assertThat(sms.calls).isEmpty()
        c.resolveConfirmation(ConfirmationDecision.Approved)
        runCurrent()
        assertThat(sms.calls).hasSize(1)
        sms.gate.complete(ToolResult.Ok(JsonObject(emptyMap())))
        runCurrent()
        assertThat(s.toolResponses.single().response).doesNotContainKey("error")
    }

    @Test fun `declining tells the model`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.ToolCalls(listOf(ToolCall("c3", "draft_sms", JsonObject(emptyMap())))))
        runCurrent()
        c.resolveConfirmation(ConfirmationDecision.Denied)
        runCurrent()
        assertThat(sms.calls).isEmpty()
        assertThat(s.toolResponses.single().response).containsKey("error")
        assertThat(c.ui.value.confirmation).isNull()
    }

    @Test fun `cancelled tool calls stop running`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.ToolCalls(listOf(ToolCall("c4", "quick_search", JsonObject(emptyMap())))))
        runCurrent()
        s.emit(LiveEvent.ToolCallsCancelled(listOf("c4")))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        assertThat(s.toolResponses).isEmpty()
    }

    @Test fun `silence ends the session after the timeout`() = runTest {
        val c = controller(silence = 10)
        val s = live(c)
        advanceTimeBy(9_000)
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        advanceTimeBy(1_500)
        runCurrent()
        assertThat(s.closed).isTrue()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Hidden)
        assertThat(audio.stopped).isTrue()
    }

    @Test fun `silence timer restarts after a turn and pauses during tools`() = runTest {
        val c = controller(silence = 10)
        val s = live(c)
        advanceTimeBy(8_000)
        s.emit(LiveEvent.ToolCalls(listOf(ToolCall("c5", "quick_search", JsonObject(emptyMap())))))
        runCurrent()
        advanceTimeBy(20_000)
        runCurrent()
        assertThat(s.closed).isFalse()
        search.gate.complete(ToolResult.Ok(JsonObject(emptyMap())))
        runCurrent()
        advanceTimeBy(8_000)
        runCurrent()
        assertThat(s.closed).isFalse()
    }

    @Test fun `no silence timeout when set to never`() = runTest {
        val c = controller(silence = null)
        val s = live(c)
        advanceTimeBy(600_000)
        runCurrent()
        assertThat(s.closed).isFalse()
    }

    @Test fun `ending closes the socket and stops audio`() = runTest {
        val c = controller()
        val s = live(c)
        c.end()
        runCurrent()
        assertThat(s.closed).isTrue()
        assertThat(audio.stopped).isTrue()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Hidden)
        assertThat(effects).contains(SessionEffect.Earcon(EarconKind.SessionEnd))
    }

    @Test fun `a call ends the session`() = runTest {
        val c = controller()
        val s = live(c)
        audio.focus.value = AudioFocusState(outputPaused = true, endSession = true)
        runCurrent()
        assertThat(s.closed).isTrue()
    }

    @Test fun `muted mic sends nothing`() = runTest {
        val c = controller()
        val s = live(c)
        c.setMuted(true)
        audio.mic.emit(byteArrayOf(1, 2))
        runCurrent()
        assertThat(s.audioSent).isEmpty()
        assertThat(c.ui.value.muted).isTrue()
    }

    @Test fun `lock change updates the instruction, not the tool set`() = runTest {
        val c = controller()
        val s = live(c)
        assertThat(s.setup.tools.functions.map { it.name }).containsExactly("quick_search", "draft_sms")
        locked = true
        c.onLockChanged(true)
        runCurrent()
        val (instruction, tools) = s.contextUpdates.single()
        assertThat(tools).isNull()
        assertThat(instruction).contains("The phone is locked")
    }

    @Test fun `a missed unlock is picked up when the user speaks`() = runTest {
        locked = true
        val c = controller()
        val s = live(c)
        assertThat(s.setup.systemInstruction).contains("The phone is locked")
        // Unlocked without a USER_PRESENT broadcast reaching Purple.
        locked = false
        s.emit(LiveEvent.VoiceActivity(start = true))
        runCurrent()
        val (instruction, _) = s.contextUpdates.single()
        assertThat(instruction).contains("The phone is unlocked now")
        assertThat(instruction).doesNotContain("The phone is locked")
    }

    @Test fun `usage metadata is priced and recorded`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.Usage(LiveUsage(1000, mapOf("AUDIO" to 1000), 500, mapOf("AUDIO" to 500), 0, 0)))
        runCurrent()
        assertThat(usage.rows).hasSize(1)
        assertThat(usage.rows.single().costUsd).isGreaterThan(0.0)
        assertThat(c.ui.value.cost).endsWith("this conversation")
    }

    @Test fun `invalid key shows an error with retry`() = runTest {
        val c = controller()
        connector.failWith = LiveException(LiveFailure.InvalidKey, "API key not valid")
        c.start()
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Error)
        assertThat(c.ui.value.error).contains("key")
        c.retry()
        runCurrent()
        connector.last.emit(LiveEvent.SetupComplete)
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
    }

    @Test fun `a dropped socket reconnects with a notice`() = runTest {
        val c = controller()
        val s = live(c)
        s.drop(LiveException(LiveFailure.Network, "reset"))
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Reconnecting)
        assertThat(c.ui.value.notice).isEqualTo("Reconnecting…")
        advanceTimeBy(600)
        runCurrent()
        connector.last.emit(LiveEvent.SetupComplete)
        runCurrent()
        assertThat(connector.sessions).hasSize(2)
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        assertThat(c.ui.value.notice).isEqualTo("Reconnected")
    }

    @Test fun `think harder reseeds at LOW with the transcript`() = runTest {
        val c = controller()
        val s = live(c)
        s.emit(LiveEvent.InputTranscript("Explain tides"))
        s.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        c.thinkHarder()
        runCurrent()
        assertThat(c.ui.value.thinkingHarder).isTrue()
        assertThat(c.ui.value.thinkingLabel).isEqualTo("Think: low")
        val next = connector.last
        assertThat(next).isNotSameInstanceAs(s)
        assertThat(next.setup.thinkingLevel).isEqualTo(ThinkingLevel.LOW)
        next.emit(LiveEvent.SetupComplete)
        runCurrent()
        assertThat(next.seeded.single().single().text).isEqualTo("Explain tides")
        assertThat(next.setup.systemInstruction).contains("a short paragraph")
    }

    @Test fun `the menu picks a level directly, a tap goes back to the default`() = runTest {
        val c = controller()
        val s = live(c)
        assertThat(c.ui.value.thinkingChoices.map { it.label }).containsExactly("Low", "Medium", "High").inOrder()
        assertThat(s.setup.systemInstruction).contains("one to three sentences")
        c.setThinking(ThinkingLevel.HIGH)
        runCurrent()
        val high = connector.last
        assertThat(high.setup.thinkingLevel).isEqualTo(ThinkingLevel.HIGH)
        assertThat(high.setup.systemInstruction).contains("as long as the answer needs")
        assertThat(c.ui.value.thinkingLabel).isEqualTo("Think: high")
        assertThat(c.ui.value.thinkingHarder).isTrue()
        assertThat(c.ui.value.thinkingChoices.single { it.selected }.level).isEqualTo(ThinkingLevel.HIGH)
        high.emit(LiveEvent.SetupComplete)
        runCurrent()
        c.thinkHarder()
        runCurrent()
        assertThat(connector.last.setup.thinkingLevel).isNull()
        assertThat(connector.last.setup.systemInstruction).contains("one to three sentences")
        assertThat(c.ui.value.thinkingLabel).isEqualTo("Fast")
        assertThat(c.ui.value.thinkingHarder).isFalse()
        assertThat(c.ui.value.thinkingChoices.none { it.selected }).isTrue()
    }

    private val trip = PriorConversation(
        turns = listOf(PriorTurn(fromUser = true, text = "Plan a trip to Kraków"), PriorTurn(fromUser = false, text = "Sure, which weekend?")),
        sourceUrls = setOf("https://old.example"),
    )

    @Test fun `continue seeds the earlier transcript and appends to the same conversation`() = runTest {
        val store = FakeHistoryStore(mapOf(5L to trip))
        val c = controller(history = store)
        c.start(continueConversation = 5)
        runCurrent()
        val s = connector.last
        s.emit(LiveEvent.SetupComplete)
        runCurrent()
        assertThat(s.seeded.single().map { it.text }).containsExactly("Plan a trip to Kraków", "Sure, which weekend?").inOrder()
        assertThat(c.ui.value.captions.map { it.text }).containsExactly("Plan a trip to Kraków", "Sure, which weekend?").inOrder()
        s.emit(LiveEvent.InputTranscript("The next one"))
        s.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        c.end()
        runCurrent()
        assertThat(store.log).containsExactly("turn:5:USER:The next one", "end:5").inOrder()
    }

    @Test fun `continuing on the lock screen needs an unlock`() = runTest {
        locked = true
        val store = FakeHistoryStore(mapOf(5L to trip))
        val c = controller(history = store)
        c.start(continueConversation = 5)
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Error)
        assertThat(c.ui.value.error).contains("Unlock")
        assertThat(connector.sessions).isEmpty()
    }

    @Test fun `end_conversation closes once the goodbye is spoken`() = runTest {
        val c = controller(silence = null)
        val s = live(c)
        assertThat(c.ui.value.thinkingLabel).isEqualTo("Fast")
        c.endAfterReply()
        s.emit(LiveEvent.OutputTranscript("Bye!"))
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertThat(s.closed).isFalse() // still speaking
        s.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertThat(s.closed).isTrue()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Hidden)
    }

    @Test fun `end_conversation is cancelled when the user keeps talking`() = runTest {
        val c = controller(silence = null)
        val s = live(c)
        c.endAfterReply()
        runCurrent()
        s.emit(LiveEvent.VoiceActivity(true))
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertThat(s.closed).isFalse()
    }

    @Test fun `text mode stops mic and speaker, sends typed text and reads the transcription`() = runTest {
        val c = controller(silence = null)
        val s = live(c)
        assertThat(audio.mic.subscriptionCount.value).isEqualTo(1)
        c.setTextMode(true)
        runCurrent()
        assertThat(c.ui.value.textMode).isTrue()
        assertThat(audio.mic.subscriptionCount.value).isEqualTo(0)
        assertThat(audio.running).isFalse()
        assertThat(s.contextUpdates.last().first).contains("typing to you")

        c.sendTyped("  What's the weather?  ")
        runCurrent()
        assertThat(s.textSent).containsExactly("What's the weather?")
        assertThat(c.ui.value.presence).isEqualTo(Presence.Thinking)
        assertThat(c.ui.value.captions.single().speaker).isEqualTo(Speaker.User)

        s.emit(LiveEvent.OutputTranscript("Sunny."))
        s.emit(LiveEvent.Audio(byteArrayOf(9, 9)))
        s.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        assertThat(audio.played).isEmpty()
        assertThat(c.ui.value.captions.map { it.text }).containsExactly("What's the weather?", "Sunny.").inOrder()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)

        c.setTextMode(false)
        runCurrent()
        assertThat(audio.running).isTrue()
        assertThat(audio.mic.subscriptionCount.value).isEqualTo(1)
        assertThat(s.contextUpdates.last().first).doesNotContain("typing to you")
    }

    @Test fun `switching to text mode keeps the thinking level's reply length`() = runTest {
        val c = controller(silence = null)
        live(c)
        c.setThinking(ThinkingLevel.HIGH)
        runCurrent()
        val high = connector.last
        high.emit(LiveEvent.SetupComplete)
        runCurrent()
        c.setTextMode(true)
        runCurrent()
        val instruction = high.contextUpdates.last().first
        assertThat(instruction).contains("typing to you")
        assertThat(instruction).contains("as long as the answer needs")
    }

    @Test fun `a thinking switch in text mode keeps text mode`() = runTest {
        val c = controller(silence = null)
        live(c)
        c.setTextMode(true)
        runCurrent()
        c.setThinking(ThinkingLevel.MEDIUM)
        runCurrent()
        assertThat(connector.last.setup.systemInstruction).contains("typing to you")
        assertThat(connector.last.setup.systemInstruction).contains("a few paragraphs")
    }

    @Test fun `blank typed text is not sent`() = runTest {
        val c = controller(silence = null)
        val s = live(c)
        c.setTextMode(true)
        c.sendTyped("   ")
        runCurrent()
        assertThat(s.textSent).isEmpty()
        assertThat(c.ui.value.captions).isEmpty()
    }

    @Test fun `text mode never ends on silence`() = runTest {
        val c = controller(silence = 10)
        val s = live(c)
        c.setTextMode(true)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertThat(s.closed).isFalse()
        c.setTextMode(false)
        runCurrent()
        advanceTimeBy(11_000)
        runCurrent()
        assertThat(s.closed).isTrue()
    }

    @Test fun `ending in text mode leaves audio stopped`() = runTest {
        val c = controller()
        val s = live(c)
        c.setTextMode(true)
        runCurrent()
        c.end()
        runCurrent()
        assertThat(s.closed).isTrue()
        assertThat(audio.running).isFalse()
    }

    /** A fake text model: records what it was built with and what it was sent; answers from [replies]. */
    private class FakeChat : TextChatFactory {
        var system: String? = null
        var tools: List<String> = emptyList()
        var prior: List<io.github.first_uninteresting_username.purple.core.tools.delegate.ChatTurn> = emptyList()
        var run: (suspend (ToolCall) -> io.github.first_uninteresting_username.purple.core.tools.ToolResponse)? = null
        val sent = mutableListOf<String>()
        val replies = ArrayDeque<suspend () -> String>()
        var created = 0
        override fun create(
            system: String,
            tools: List<ToolSpec>,
            prior: List<io.github.first_uninteresting_username.purple.core.tools.delegate.ChatTurn>,
            run: suspend (ToolCall) -> io.github.first_uninteresting_username.purple.core.tools.ToolResponse,
            onUsage: (io.github.first_uninteresting_username.purple.core.tools.delegate.AgentUsage) -> Unit,
        ): io.github.first_uninteresting_username.purple.core.tools.delegate.TextConversation {
            created++
            this.system = system; this.tools = tools.map { it.name }; this.prior = prior; this.run = run
            return object : io.github.first_uninteresting_username.purple.core.tools.delegate.TextConversation {
                override suspend fun send(text: String): String { sent += text; return replies.removeFirst()() }
            }
        }
    }

    @Test fun `with a sub-agent model, text mode closes Live and the typed conversation goes to that model`() = runTest {
        val chat = FakeChat().also { textChat = it }
        val c = controller(silence = null)
        val s = live(c)
        s.emit(LiveEvent.InputTranscript("Hi there"))
        s.emit(LiveEvent.OutputTranscript("Hello!"))
        s.emit(LiveEvent.TurnComplete(null))
        runCurrent()
        c.setTextMode(true)
        runCurrent()
        assertThat(s.closed).isTrue()
        assertThat(c.state.value.phase.isLive).isTrue()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        assertThat(c.ui.value.showThinking).isFalse()
        assertThat(audio.running).isFalse()
        assertThat(chat.system).contains("answering in text, not speech")
        assertThat(chat.tools).containsExactly("quick_search", "draft_sms")
        assertThat(chat.prior.map { it.text }).containsExactly("Hi there", "Hello!").inOrder()

        chat.replies += { "Plain answer." }
        chat.replies += { "- one\n- two" }
        c.sendTyped("Question?")
        runCurrent()
        assertThat(chat.sent).containsExactly("Question?")
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        c.sendTyped("List?")
        runCurrent()
        val lines = c.ui.value.captions
        assertThat(lines.map { it.text }).containsExactly("Hi there", "Hello!", "Question?", "Plain answer.", "List?", "- one\n- two").inOrder()
        assertThat(lines.last().formatted).isTrue()
        assertThat(lines[3].formatted).isFalse()
        assertThat(connector.sessions).hasSize(1)
        assertThat(s.textSent).isEmpty()
    }

    @Test fun `back to voice opens Live again, seeded with the typed conversation`() = runTest {
        val chat = FakeChat().also { textChat = it }
        val c = controller(silence = null)
        live(c)
        c.setTextMode(true)
        runCurrent()
        chat.replies += { "Typed reply." }
        c.sendTyped("Typed question")
        runCurrent()
        c.setTextMode(false)
        runCurrent()
        assertThat(connector.sessions).hasSize(2)
        val again = connector.last
        assertThat(again.setup.systemInstruction).doesNotContain("typing to you")
        assertThat(c.ui.value.presence).isEqualTo(Presence.Reconnecting)
        again.emit(LiveEvent.SetupComplete)
        runCurrent()
        assertThat(again.seeded.single().map { it.text }).containsExactly("Typed question", "Typed reply.").inOrder()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        assertThat(c.ui.value.showThinking).isTrue()
        assertThat(audio.running).isTrue()
        assertThat(audio.mic.subscriptionCount.value).isEqualTo(1)
        // And over to text again: a new chat, seeded with everything so far.
        c.setTextMode(true)
        runCurrent()
        assertThat(again.closed).isTrue()
        assertThat(chat.created).isEqualTo(2)
        assertThat(chat.prior.map { it.text }).containsExactly("Typed question", "Typed reply.").inOrder()
    }

    @Test fun `the text model's tool calls run through the session's dispatcher`() = runTest {
        val chat = FakeChat().also { textChat = it }
        val c = controller(silence = null)
        live(c)
        c.setTextMode(true)
        runCurrent()
        chat.replies += {
            val r = chat.run!!(ToolCall("t1", "quick_search", JsonObject(emptyMap())))
            "Found ${r.response["hits"]}."
        }
        c.sendTyped("search")
        runCurrent()
        search.gate.complete(ToolResult.Ok(JsonObject(mapOf("hits" to JsonPrimitive(3)))))
        runCurrent()
        assertThat(c.ui.value.captions.last().text).isEqualTo("Found 3.")
    }

    @Test fun `a failing text model shows a notice and the session goes on`() = runTest {
        val chat = FakeChat().also { textChat = it }
        val c = controller(silence = null)
        live(c)
        c.setTextMode(true)
        runCurrent()
        chat.replies += { throw java.io.IOException("401 bad key") }
        c.sendTyped("hi")
        runCurrent()
        assertThat(c.ui.value.notice).contains("401 bad key")
        assertThat(c.ui.value.presence).isEqualTo(Presence.Listening)
        assertThat(c.state.value.phase.isLive).isTrue()
    }

    @Test fun `ending while the text model has the conversation ends the session`() = runTest {
        textChat = FakeChat()
        val c = controller(silence = null)
        live(c)
        c.setTextMode(true)
        runCurrent()
        c.end()
        runCurrent()
        assertThat(c.ui.value.presence).isEqualTo(Presence.Hidden)
        assertThat(connector.sessions).hasSize(1)
        assertThat(audio.running).isFalse()
    }
}
