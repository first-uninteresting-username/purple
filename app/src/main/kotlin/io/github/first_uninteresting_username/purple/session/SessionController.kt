package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.audio.AssistantAudio
import kotlinx.serialization.json.put
import io.github.first_uninteresting_username.purple.core.data.cost.CapCrossing
import io.github.first_uninteresting_username.purple.core.data.cost.CostTracker
import io.github.first_uninteresting_username.purple.core.data.cost.GeminiUsageSample
import io.github.first_uninteresting_username.purple.core.data.cost.Modality
import io.github.first_uninteresting_username.purple.core.live.session.CapabilityProfile
import io.github.first_uninteresting_username.purple.core.live.session.HistoryTurn
import io.github.first_uninteresting_username.purple.core.live.session.LiveConnector
import io.github.first_uninteresting_username.purple.core.live.session.LiveEvent
import io.github.first_uninteresting_username.purple.core.live.session.LiveUsage
import io.github.first_uninteresting_username.purple.core.live.session.ReconnectCause
import io.github.first_uninteresting_username.purple.core.live.session.ResilientLiveSession
import io.github.first_uninteresting_username.purple.core.live.session.SessionSignal
import io.github.first_uninteresting_username.purple.core.live.session.SetupBuilder
import io.github.first_uninteresting_username.purple.core.live.session.SetupInput
import io.github.first_uninteresting_username.purple.core.live.session.ThinkingLevel
import io.github.first_uninteresting_username.purple.core.live.session.ThinkingToggle
import io.github.first_uninteresting_username.purple.core.live.state.ConfirmationRequest
import io.github.first_uninteresting_username.purple.core.live.state.EndCause
import io.github.first_uninteresting_username.purple.core.live.state.ErrorReason
import io.github.first_uninteresting_username.purple.core.live.state.InterruptCause
import io.github.first_uninteresting_username.purple.core.live.state.Phase
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect
import io.github.first_uninteresting_username.purple.core.live.state.SessionEvent
import io.github.first_uninteresting_username.purple.core.live.state.SessionState
import io.github.first_uninteresting_username.purple.core.live.state.SessionStateMachine
import io.github.first_uninteresting_username.purple.core.live.state.ToolActivity
import io.github.first_uninteresting_username.purple.core.tools.ConfirmationDecision
import io.github.first_uninteresting_username.purple.core.tools.Confirmer
import io.github.first_uninteresting_username.purple.core.tools.LockStateSource
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolDispatcher
import io.github.first_uninteresting_username.purple.core.tools.ToolRegistry
import io.github.first_uninteresting_username.purple.core.tools.SessionToolPolicy
import io.github.first_uninteresting_username.purple.core.tools.ToolObserver
import io.github.first_uninteresting_username.purple.core.tools.ToolPresentation
import io.github.first_uninteresting_username.purple.core.tools.Unlocker
import io.github.first_uninteresting_username.purple.feature.sheet.CaptionLine
import io.github.first_uninteresting_username.purple.feature.sheet.SheetUiState
import io.github.first_uninteresting_username.purple.feature.sheet.SourceCard
import io.github.first_uninteresting_username.purple.feature.sheet.Speaker
import io.github.first_uninteresting_username.purple.feature.sheet.TextCard
import io.github.first_uninteresting_username.purple.feature.sheet.ThinkingChoice
import io.github.first_uninteresting_username.purple.core.data.db.HistoryStore
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallStatus
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import io.github.first_uninteresting_username.purple.core.live.text.Markdown
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import io.github.first_uninteresting_username.purple.core.tools.delegate.AgentUsage
import io.github.first_uninteresting_username.purple.core.tools.delegate.ChatTurn
import io.github.first_uninteresting_username.purple.core.tools.delegate.DelegateTools
import io.github.first_uninteresting_username.purple.core.tools.delegate.TextConversation

/** What a session is opened with; [silenceTimeout] null = never end on silence. */
data class SessionConfig(
    val input: SetupInput,
    val silenceTimeout: Duration?,
    /** Settings → Confirmations off: side-effect tools don't ask (the model can still force a prompt). */
    val confirmations: Boolean = true,
    /** Settings → Sub-agent set: text mode runs on that model instead of Live (null = Live). */
    val textChat: TextChatFactory? = null,
)

/** Builds a text-mode chat on the sub-agent's model (endpoint, HTTP client and cache key come from the app). */
fun interface TextChatFactory {
    fun create(
        system: String,
        tools: List<ToolSpec>,
        prior: List<ChatTurn>,
        run: suspend (ToolCall) -> ToolResponse,
        onUsage: (AgentUsage) -> Unit,
    ): TextConversation
}

/** Thrown by the config provider when the session can't start (no key…); shown as the error. */
class SessionSetupException(val reason: ErrorReason, message: String) : Exception(message)

/**
 * Runs one assistant session at a time (PLAN.md "Session state machine", "Overlay & session"):
 * Live signals → [SessionEvent]s for the [SessionStateMachine]; tool calls → [ToolDispatcher] →
 * tool responses; usage → [CostTracker]; mic → Live; model audio → speaker; silence timeout;
 * lock-state note in the instruction via `contextUpdate`. [ui] is everything the sheet renders.
 * [effects] performs earcons and haptics (the shell owns sound/vibration).
 */
class SessionController(
    private val scope: CoroutineScope,
    private val connector: LiveConnector,
    private val audio: AssistantAudio,
    private val config: suspend () -> SessionConfig,
    private val costTracker: CostTracker?,
    private val lockState: LockStateSource,
    private val unlocker: Unlocker,
    private val effects: (SessionEffect) -> Unit = {},
    private val retryDelays: List<Duration> = listOf(500.milliseconds, 1.seconds, 2.seconds, 4.seconds),
    /** Conversation history (null = not recorded, e.g. in tests). */
    private val history: HistoryStore? = null,
    /** Debug panel log (settings). */
    private val debug: DebugLog? = null,
) {
    private data class Extras(
        val captions: List<CaptionLine> = emptyList(),
        val notice: String? = null,
        val errorDetail: String? = null,
        val muted: Boolean = false,
        /** Text mode: no mic, model audio not played, replies read from the transcription. */
        val textMode: Boolean = false,
        val thinkingHarder: Boolean = false,
        /** Level in effect, for the toggle's label; [thinkingAvailable] = it can go higher. */
        val thinkingLabel: String = ThinkingToggle.label(null),
        val thinkingAvailable: Boolean = false,
        val thinkingChoices: List<ThinkingChoice> = emptyList(),
        val sources: List<SourceCard> = emptyList(),
        /** Gemini + Exa spend of this session, USD. */
        val costUsd: Double = 0.0,
        val card: TextCard? = null,
        val cameraOn: Boolean = false,
        val screenSharing: Boolean = false,
        val proactiveVideo: Boolean = false,
        /** Screen point the agent is acting on (presence drifts toward it). */
        val actingTarget: Pair<Int, Int>? = null,
        /** Phone control was used this session: the sheet keeps a Stop button visible. */
        val agentUsed: Boolean = false,
        /** Text mode is running on the sub-agent's model (Live is closed meanwhile). */
        val chatModel: Boolean = false,
    )

    private val machine = SessionStateMachine()
    val state: StateFlow<SessionState> = machine.state
    private val extras = MutableStateFlow(Extras())

    val ui: StateFlow<SheetUiState> = combine(machine.state, extras, ::toUi)
        .stateIn(scope, SharingStarted.Eagerly, toUi(machine.state.value, extras.value))

    val inputLevel get() = audio.inputLevel
    val outputLevel get() = audio.outputLevel

    @Volatile private var live: ResilientLiveSession? = null
    @Volatile private var current: SessionConfig? = null
    @Volatile private var locked = false
    /** The phone was locked during this session and has been unlocked since (instruction note). */
    @Volatile private var unlockedSinceLocked = false
    @Volatile private var thinking: ThinkingLevel? = null
    @Volatile private var connectedOnce = false
    @Volatile private var recorder: ConversationRecorder? = null
    private var captions = CaptionLog()

    private fun newCaptionLog(prior: List<HistoryTurn> = emptyList()) =
        CaptionLog(prior = prior, onLineDone = { speaker, text -> recorder?.turn(speaker == Speaker.User, text) })
    private var sessionJob: Job? = null
    private val toolJobs = ConcurrentHashMap<String, Job>()
    private val confirmations = ConcurrentHashMap<String, CompletableDeferred<ConfirmationDecision>>()

    /** Typed messages for the text-mode chat while it runs (null = text mode is on Live, or voice). */
    @Volatile private var chatInbox: Channel<String>? = null
    /** Live is being closed to hand over to the text-mode chat: its Ended signal doesn't end the session. */
    @Volatile private var handingOver = false

    /** Text shared into Purple (share target), sent once the first connection is up. */
    @Volatile private var pendingShare: String? = null

    /** History conversation this session continues (history detail → Continue); null = a new one. */
    @Volatile private var continuing: Long? = null

    /**
     * Invoke: connect and listen. Ignored while a session is running. [shared] = text the user
     * shared to ask about. [continueConversation] = a history conversation to pick up: the new
     * session is seeded with its transcript (an ended Live session can't be resumed) and new turns,
     * sources and cost go to the same conversation. History is personal: needs an unlocked phone.
     */
    fun start(shared: String? = null, continueConversation: Long? = null) {
        val p = state.value.phase
        if (p != Phase.Idle && p !is Phase.Error) {
            shared?.let { text -> live?.let { s -> scope.launch { runCatching { s.sendText(SessionMessages.shared(text)) } } } }
            return
        }
        pendingShare = shared
        continuing = continueConversation
        val previous = sessionJob
        dispatch(SessionEvent.Start)
        extras.value = Extras()
        captions = newCaptionLog()
        connectedOnce = false
        sessionJob = scope.launch {
            previous?.join()
            runSession()
        }
    }

    fun end() = dispatch(SessionEvent.EndRequested(EndCause.User))

    fun retry() {
        if (state.value.phase !is Phase.Error) return
        start(continueConversation = continuing)
    }

    fun tapShape() = dispatch(SessionEvent.TapInterrupt)

    /** Camera on/off (PLAN.md "Modes"): frames come from the sheet's viewfinder via [onVideoFrame]. */
    fun setCamera(on: Boolean) {
        if (on && !state.value.phase.isLive && state.value.phase != Phase.Connecting) return
        extras.update { it.copy(cameraOn = on) }
        dispatch(SessionEvent.MediaSharingChanged(on || extras.value.screenSharing))
    }

    /** Continuous screen sharing started/stopped (frames come through [onVideoFrame]). */
    fun setScreenSharing(on: Boolean) {
        extras.update { it.copy(screenSharing = on, notice = if (on) "Sharing your screen" else it.notice) }
        dispatch(SessionEvent.MediaSharingChanged(on || extras.value.cameraOn))
    }

    /** A short line in the sheet (no speech). */
    fun showNotice(notice: String) = extras.update { it.copy(notice = notice) }

    /** One image for the model (view_screen's screenshot); marks the screen as shared. */
    suspend fun sendImage(jpeg: ByteArray): Boolean {
        val session = live ?: return false
        if (!state.value.phase.isLive) return false
        extras.update { it.copy(notice = "Screen shared") }
        return runCatching { session.sendVideoFrame(jpeg) }.isSuccess
    }

    /** Proactive Video (PLAN.md "Modes"): the model may speak up about what it sees. Reconnects with the handle. */
    fun setProactiveVideo(on: Boolean) {
        val session = live ?: return
        val cfg = current ?: return
        if (!CapabilityProfile.forModel(cfg.input.model).proactiveVideo) return
        session.changeProactiveVideo(on)
        extras.update { it.copy(proactiveVideo = on) }
    }

    /** A JPEG frame (≤768 px, already rate-limited and deduplicated) for the model. */
    fun onVideoFrame(jpeg: ByteArray) {
        val session = live ?: return
        if (!(extras.value.cameraOn || extras.value.screenSharing) || !state.value.phase.isLive) return
        scope.launch { runCatching { session.sendVideoFrame(jpeg) } }
    }

    /** Phone control stopped by the user: say so, and tell the model not to try again. */
    fun agentStopped() {
        extras.update { it.copy(notice = "Phone control stopped") }
        live?.let { s -> scope.launch { runCatching { s.sendText("[Purple system note, not from the user] The user pressed Stop on phone control. Don't use phone control tools again in this conversation; acknowledge briefly.") } } }
    }

    fun setActingTarget(point: Pair<Int, Int>?) =
        extras.update { it.copy(actingTarget = point, agentUsed = it.agentUsed || point != null) }

    /** Headset / car media button (see [HeadsetButton]). */
    fun headsetButton() {
        when (HeadsetButton.action(state.value)) {
            HeadsetButton.Action.Interrupt -> tapShape()
            HeadsetButton.Action.End -> end()
            HeadsetButton.Action.None -> Unit
        }
    }

    fun setMuted(muted: Boolean) = extras.update { it.copy(muted = muted) }

    /**
     * Text mode on/off (PLAN.md "Modes"): the same Live session, but the mic stops, the speaker
     * (and audio focus) is released and the model is told its replies are read. Live native-audio
     * models only answer in audio, so the reply is its output transcription.
     * With a sub-agent model set, text mode runs on that model instead ([runSession] closes Live
     * and opens it again, seeded with the transcript, when the user goes back to voice).
     */
    fun setTextMode(on: Boolean) {
        if (extras.value.textMode == on) return
        extras.update { it.copy(textMode = on) }
        if (on) audio.flush()
        syncAudio()
        val cfg = current ?: return
        if (cfg.textChat != null) return
        val session = live ?: return
        val input = cfg.input.copy(textMode = on, locked = locked, unlockedSinceLocked = unlockedSinceLocked)
        current = cfg.copy(input = input)
        val profile = CapabilityProfile.forModel(input.model)
        // The instruction is rebuilt for the level in effect (reply length), not the configured default.
        val instruction = SetupBuilder.systemInstruction(input.copy(thinking = thinking))
        scope.launch { session.updateContext(instruction, null, supported = profile.contextUpdate) }
    }

    /**
     * `show_formatted`: a markdown card in the text-mode conversation. False when the user isn't
     * reading (voice mode or no session), so the model says it instead.
     */
    fun showFormatted(markdown: String): Boolean {
        if (!extras.value.textMode || !state.value.phase.isLive || extras.value.chatModel) return false
        captions.addFormatted(markdown)
        extras.update { it.copy(captions = captions.lines) }
        return true
    }

    /** A message typed in text mode: shown as the user's line and sent to the model. */
    fun sendTyped(text: String) {
        val message = text.trim()
        if (message.isEmpty()) return
        if (!state.value.phase.isLive) return
        chatInbox?.let { inbox ->
            refreshLockState()
            dispatch(SessionEvent.UserActivityStart)
            caption(Speaker.User, message)
            captions.endTurn()
            dispatch(SessionEvent.UserActivityEnd)
            inbox.trySend(message)
            return
        }
        val session = live ?: return
        refreshLockState()
        dispatch(SessionEvent.UserActivityStart)
        caption(Speaker.User, message)
        captions.endTurn()
        dispatch(SessionEvent.UserActivityEnd)
        scope.launch { runCatching { session.sendText(message) } }
    }

    private val audioLock = Any()
    /** A session is running (its audio may be on); guarded by [audioLock]. */
    private var audioWanted = false
    private var audioOn = false

    /** Speaker + audio focus run while a session runs, except in text mode. */
    private fun syncAudio() = synchronized(audioLock) {
        val want = audioWanted && !extras.value.textMode
        if (want && !audioOn) {
            audio.start()
            audioOn = true
        } else if (!want && audioOn) {
            audio.stop()
            audioOn = false
        }
    }

    fun resolveConfirmation(decision: ConfirmationDecision) {
        val id = state.value.confirmation?.callId ?: return
        confirmations.remove(id)?.complete(decision)
    }

    /** Thinking split button, main part: one level above the configured default, or back to it. */
    fun thinkHarder() {
        val cfg = current ?: return
        setThinking(ThinkingToggle.tap(thinking, cfg.input.thinking, CapabilityProfile.forModel(cfg.input.model)))
    }

    /**
     * Switches the session's thinking level (split button menu). Reply length follows the level
     * (system instruction), so the new session gets the matching instruction.
     */
    fun setThinking(level: ThinkingLevel?) {
        val session = live ?: return
        val cfg = current ?: return
        val profile = CapabilityProfile.forModel(cfg.input.model)
        if (!profile.supportsThinking(level)) return
        if ((level ?: ThinkingLevel.MINIMAL) == (thinking ?: ThinkingLevel.MINIMAL)) return
        thinking = level
        val input = cfg.input.copy(locked = locked, unlockedSinceLocked = unlockedSinceLocked, thinking = level)
        val tools = SetupBuilder.tools(input.registry, level, profile)
        session.changeThinking(level, tools, SetupBuilder.systemInstruction(input)) { captions.history() }
        updateThinkingUi(cfg, profile)
    }

    private fun updateThinkingUi(cfg: SessionConfig, profile: CapabilityProfile) = extras.update {
        val raised = ThinkingToggle.raised(thinking, cfg.input.thinking)
        it.copy(
            thinkingHarder = raised,
            thinkingLabel = ThinkingToggle.label(thinking),
            thinkingAvailable = raised || ThinkingToggle.harder(cfg.input.thinking, profile) != null,
            thinkingChoices = ThinkingToggle.menuLevels(profile).map { l ->
                ThinkingChoice(l, l.name.lowercase().replaceFirstChar(Char::uppercase), selected = raised && l == thinking)
            },
        )
    }

    @Volatile private var endJob: Job? = null

    /**
     * end_conversation: close once the model's goodbye has been spoken (its turn is over and the
     * speaker is quiet). If the user starts talking again, the conversation stays open.
     */
    fun endAfterReply() {
        endJob?.cancel()
        endJob = scope.launch {
            delay(300) // the tool response goes out; the goodbye starts
            val close = withTimeoutOrNull(10.seconds) { goodbyeSpoken() } ?: true
            if (close) end()
        }
    }

    /** true once the model's turn is over and the speaker has been quiet for a moment; false if the user speaks. */
    private suspend fun goodbyeSpoken(): Boolean {
        var result: Boolean? = null
        while (result == null) {
            val p = state.value.phase
            if (p == Phase.UserSpeaking) {
                result = false
            } else if (p == Phase.Listening && state.value.tools.isEmpty() && audio.outputLevel.value < QUIET) {
                delay(600)
                if (state.value.phase == Phase.Listening && audio.outputLevel.value < QUIET) result = true
            } else {
                delay(100)
            }
        }
        return result == true
    }

    @Volatile private var dispatcher: ToolDispatcher? = null

    /** The tool set changed mid-session (e.g. MCP servers edited): swap it and tell the model (`contextUpdate`). */
    fun replaceTools(registry: ToolRegistry) {
        val session = live ?: return
        val cfg = current ?: return
        val input = cfg.input.copy(registry = registry, locked = locked, unlockedSinceLocked = unlockedSinceLocked)
        current = cfg.copy(input = input)
        val forInstruction = input.copy(thinking = thinking)
        dispatcher?.registry = registry
        val profile = CapabilityProfile.forModel(input.model)
        val tools = SetupBuilder.tools(registry, thinking, profile)
        scope.launch { session.updateContext(SetupBuilder.systemInstruction(forInstruction), tools, supported = profile.contextUpdate) }
    }

    /**
     * Keyguard shown/dismissed mid-session: the system instruction says whether the phone is
     * locked. The tool set doesn't change (the dispatcher checks the real keyguard on every call).
     */
    fun onLockChanged(nowLocked: Boolean) {
        if (nowLocked == locked) return
        locked = nowLocked
        unlockedSinceLocked = !nowLocked
        val session = live ?: return
        val cfg = current ?: return
        val input = cfg.input.copy(locked = nowLocked, unlockedSinceLocked = unlockedSinceLocked, thinking = thinking)
        current = cfg.copy(input = cfg.input.copy(locked = nowLocked, unlockedSinceLocked = unlockedSinceLocked))
        val profile = CapabilityProfile.forModel(input.model)
        scope.launch { session.updateContext(SetupBuilder.systemInstruction(input), null, supported = profile.contextUpdate) }
    }

    /**
     * Re-reads the keyguard. Screen-off/unlock broadcasts can be missed (screen back on before the
     * lock delay, no USER_PRESENT), so this runs whenever the user speaks or types too.
     */
    fun refreshLockState() = onLockChanged(lockState.isLocked())

    private suspend fun runSession() {
        val loaded = try {
            config()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionSetupException) {
            fail(e.reason, e.message); return
        } catch (e: Exception) {
            fail(ErrorReason.Unknown, e.message); return
        }
        val cfg = loaded.copy(input = loaded.input.copy(textMode = extras.value.textMode))
        current = cfg
        val profile = CapabilityProfile.forModel(cfg.input.model)
        val continueId = continuing
        val prior = if (continueId != null && history != null) {
            if (lockState.isLocked() && !unlocker.requestUnlock()) {
                fail(ErrorReason.Unknown, SessionMessages.UNLOCK_TO_CONTINUE); return
            }
            history.prior(continueId) ?: run { fail(ErrorReason.Unknown, SessionMessages.CONVERSATION_GONE); return }
        } else null
        if (prior != null) {
            captions = newCaptionLog(prior.turns.map { HistoryTurn(it.fromUser, it.text) })
            extras.update { it.copy(captions = captions.lines) }
        }
        recorder = history?.let {
            ConversationRecorder(scope, it, cfg.input.model, continuing = continueId.takeIf { prior != null }, knownSources = prior?.sourceUrls.orEmpty())
        }
        locked = cfg.input.locked
        unlockedSinceLocked = false
        thinking = cfg.input.thinking?.takeIf { profile.supportsThinking(it) }
        updateThinkingUi(cfg, profile)
        try {
            coroutineScope {
                var seed = if (prior != null) captions.history() else null
                val dispatcher = ToolDispatcher(
                    registry = cfg.input.registry,
                    confirmer = confirmer,
                    unlocker = unlocker,
                    lockState = lockState,
                    observer = toolObserver,
                    caps = { CapabilityProfile.forModel(cfg.input.model).toolCaps(thinking) },
                    policy = SessionToolPolicy(skipConfirmations = !cfg.confirmations),
                )
                this@SessionController.dispatcher = dispatcher
                audioWanted = true
                syncAudio()
                launch { silenceWatch(cfg.silenceTimeout) }
                launch { audio.focus.collect { if (it.endSession) end() } }
                launch { audio.routeNotices.collect { n -> extras.update { it.copy(notice = n) } } }
                // Voice (Live) and, with a sub-agent model, text mode on that model take turns.
                while (true) {
                    if (!runLive(cfg, dispatcher, seed)) break
                    val factory = cfg.textChat ?: break
                    if (!runChat(factory)) {
                        dispatch(SessionEvent.Closed)
                        break
                    }
                    seed = captions.history()
                    // "Reconnecting" until the new Live session is up.
                    dispatch(SessionEvent.ConnectionInterrupted(InterruptCause.GoAway))
                }
                coroutineContext.cancelChildren()
            }
        } finally {
            chatInbox?.close()
            chatInbox = null
            handingOver = false
            endJob?.cancel()
            endJob = null
            captions.finish()
            recorder?.end()
            recorder = null
            toolJobs.values.forEach { it.cancel() }
            toolJobs.clear()
            confirmations.values.forEach { it.complete(ConfirmationDecision.Denied) }
            confirmations.clear()
            live = null
            audioWanted = false
            syncAudio()
        }
    }

    /**
     * One Live session, until it ends (false) or hands over to the text-mode chat (true). The
     * setup follows the session as it is now: lock state, thinking level in effect, text mode.
     */
    private suspend fun runLive(cfg: SessionConfig, dispatcher: ToolDispatcher, seed: List<HistoryTurn>?): Boolean = coroutineScope {
        val now = current ?: cfg
        val input = now.input.copy(locked = locked, unlockedSinceLocked = unlockedSinceLocked, thinking = thinking, textMode = extras.value.textMode, chatModel = false)
        val session = ResilientLiveSession(connector, SetupBuilder.build(input), this, retryDelays, initialSeed = seed)
        live = session
        handingOver = false
        session.start()
        val helpers = listOf(
            launch { micLoop(session) },
            launch { closeWhenEnding(session) },
            launch {
                if (cfg.textChat == null) return@launch
                extras.map { it.textMode }.first { it }
                handingOver = true
                session.close()
            },
        )
        session.signals.collect { onSignal(it, session, dispatcher, cfg) }
        helpers.forEach { it.cancel() }
        live = null
        handingOver && state.value.phase.let { it.isLive || it == Phase.Connecting }
    }

    /**
     * Text mode on the sub-agent's model (PLAN.md "Modes"): typed messages go to [TextChat], which
     * runs tool calls through the session's dispatcher. Returns true when the user goes back to
     * voice, false when the session ends.
     */
    private suspend fun runChat(factory: TextChatFactory): Boolean = coroutineScope {
        // Whatever Live was doing is over: settle the sheet on "listening".
        captions.endTurn()
        if (state.value.phase == Phase.Connecting || state.value.reconnecting) dispatch(SessionEvent.SetupComplete)
        dispatch(SessionEvent.UserActivityEnd)
        dispatch(SessionEvent.TapInterrupt)
        dispatch(SessionEvent.TurnComplete)
        val cfg = current!!
        val input = cfg.input.copy(locked = locked, unlockedSinceLocked = unlockedSinceLocked, thinking = thinking, textMode = true, chatModel = true)
        val chat = factory.create(
            system = SetupBuilder.systemInstruction(input),
            tools = helperTools(DelegateTools.NOT_FOR_HELPER),
            prior = captions.history().map { ChatTurn(it.fromUser, it.text) },
            run = { runForHelper(it, prefix = "chat-") },
            onUsage = { u -> debug?.add("chat", "input ${u.input} (cached ${u.cachedInput}, written ${u.cacheWrite}), output ${u.output}") },
        )
        val inbox = Channel<String>(Channel.UNLIMITED)
        chatInbox = inbox
        extras.update { it.copy(chatModel = true) }
        debug?.add("chat", "text mode on the sub-agent's model")
        val worker = launch { for (m in inbox) answer(chat, m) }
        val toVoice = combine(extras.map { it.textMode }, machine.state.map { it.phase }) { textMode, phase ->
            when {
                !phase.isLive -> false
                !textMode -> true
                else -> null
            }
        }.filterNotNull().first()
        chatInbox = null
        inbox.close()
        worker.cancel()
        extras.update { it.copy(chatModel = false) }
        toVoice
    }

    private suspend fun answer(chat: TextConversation, message: String) {
        try {
            val reply = chat.send(message)
            dispatch(SessionEvent.ModelOutput)
            if (Markdown.isPlain(reply)) {
                caption(Speaker.Model, reply)
                captions.endTurn()
            } else {
                captions.addFormatted(reply)
                extras.update { it.copy(captions = captions.lines) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debug?.add("error", "chat: ${e.message}")
            extras.update { it.copy(notice = "The text model didn't answer: " + (e.message ?: e::class.simpleName).orEmpty().take(160)) }
        } finally {
            dispatch(SessionEvent.TurnComplete)
        }
    }

    private suspend fun micLoop(session: ResilientLiveSession) {
        val preRoll = ArrayDeque<ByteArray>()
        var preRollBytes = 0
        try {
            // Recording runs only while collected: text mode turns the mic off, not just silent.
            extras.map { it.textMode }.distinctUntilChanged().collectLatest { textMode ->
                if (textMode) return@collectLatest
                audio.microphone().collect { chunk ->
                    if (extras.value.muted) return@collect
                    if (!connectedOnce) {
                        preRoll.addLast(chunk)
                        preRollBytes += chunk.size
                        while (preRollBytes > PRE_ROLL_BYTES) preRollBytes -= preRoll.removeFirst().size
                        return@collect
                    }
                    while (preRoll.isNotEmpty()) session.sendAudio(preRoll.removeFirst())
                    preRollBytes = 0
                    session.sendAudio(chunk)
                }
            }
        } catch (e: SecurityException) {
            fail(ErrorReason.Unknown, SessionMessages.NO_MIC)
        }
    }

    private suspend fun silenceWatch(timeout: Duration?) {
        if (timeout == null) return
        // Typing takes longer than talking: text mode never ends on silence.
        combine(machine.state.map { it.silenceTimerRunning }, extras.map { it.textMode }) { running, textMode -> running && !textMode }
            .distinctUntilChanged().collectLatest { running ->
                if (running) {
                    delay(timeout)
                    dispatch(SessionEvent.EndRequested(EndCause.SilenceTimeout))
                }
            }
    }

    private suspend fun closeWhenEnding(session: ResilientLiveSession) {
        machine.state.map { it.phase == Phase.Ending }.distinctUntilChanged().collect { ending ->
            if (ending) session.close()
        }
    }

    private fun onSignal(signal: SessionSignal, session: ResilientLiveSession, dispatcher: ToolDispatcher, cfg: SessionConfig) {
        when (signal) {
            is SessionSignal.Event -> onEvent(signal.event, session, dispatcher, cfg)
            is SessionSignal.Reconnecting -> dispatch(
                SessionEvent.ConnectionInterrupted(if (signal.cause == ReconnectCause.Dropped) InterruptCause.NetworkLost else InterruptCause.GoAway),
            )
            SessionSignal.Reconnected -> { debug?.add("live", "reconnected"); dispatch(SessionEvent.SetupComplete) }
            is SessionSignal.Failed -> { debug?.add("error", "failed: ${signal.failure}"); fail(SessionMessages.reason(signal.failure), null) }
            SessionSignal.Ended -> if (!handingOver) dispatch(SessionEvent.Closed)
        }
    }

    private fun onEvent(e: LiveEvent, session: ResilientLiveSession, dispatcher: ToolDispatcher, cfg: SessionConfig) {
        debug?.let { d ->
            when (e) {
                LiveEvent.SetupComplete -> d.add("live", "setup complete (${cfg.input.model})")
                LiveEvent.Interrupted -> d.add("live", "interrupted")
                is LiveEvent.TurnComplete -> d.add("live", "turn complete" + (e.idle?.let { " idle=$it" } ?: ""))
                is LiveEvent.GoAway -> d.add("live", "goAway, time left ${e.timeLeft}")
                is LiveEvent.ToolCalls -> e.calls.forEach { d.add("tool", "call ${it.name} ${it.args.toString().take(120)}") }
                is LiveEvent.ToolCallsCancelled -> d.add("tool", "cancelled ${e.ids}")
                is LiveEvent.Usage -> d.add("usage", "prompt ${e.usage.promptTokens} (${e.usage.promptByModality}), response ${e.usage.responseTokens}, thoughts ${e.usage.thoughtsTokens}")
                else -> Unit
            }
        }
        when (e) {
            LiveEvent.SetupComplete -> {
                connectedOnce = true
                dispatch(SessionEvent.SetupComplete)
                pendingShare?.let { text -> pendingShare = null; scope.launch { runCatching { session.sendText(SessionMessages.shared(text)) } } }
            }
            is LiveEvent.VoiceActivity -> {
                if (e.start) refreshLockState()
                dispatch(if (e.start) SessionEvent.UserActivityStart else SessionEvent.UserActivityEnd)
            }
            is LiveEvent.InputTranscript -> {
                if (state.value.phase == Phase.Listening) dispatch(SessionEvent.UserActivityStart)
                caption(Speaker.User, e.text)
            }
            is LiveEvent.OutputTranscript -> {
                dispatch(SessionEvent.ModelOutput)
                if (!state.value.dropModelOutput) caption(Speaker.Model, e.text)
            }
            is LiveEvent.Audio -> {
                dispatch(SessionEvent.ModelOutput)
                val s = state.value
                if (!s.dropModelOutput && s.phase.isLive && !extras.value.textMode) audio.play(e.pcm)
            }
            LiveEvent.Interrupted -> dispatch(SessionEvent.ServerInterrupted)
            LiveEvent.GenerationComplete -> audio.endOfTurn()
            is LiveEvent.TurnComplete -> {
                audio.endOfTurn()
                dispatch(SessionEvent.TurnComplete)
                captions.endTurn()
            }
            is LiveEvent.ToolCalls -> e.calls.forEach { runTool(it, session, dispatcher) }
            is LiveEvent.ToolCallsCancelled -> {
                e.ids.forEach { id ->
                    toolJobs.remove(id)?.cancel()
                    confirmations.remove(id)?.cancel()
                }
                dispatch(SessionEvent.ToolsCancelled(e.ids))
            }
            is LiveEvent.Usage -> recordUsage(cfg.input.model, e.usage)
            is LiveEvent.GoAway, is LiveEvent.ResumptionHandle -> Unit // ResilientLiveSession handles these.
        }
    }

    private fun runTool(call: ToolCall, session: ResilientLiveSession, dispatcher: ToolDispatcher) {
        val rec = recorder
        rec?.toolStarted(call.id, call.name, call.args.toString())
        val started = System.currentTimeMillis()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var status = ToolCallStatus.CANCELLED
            var result: String? = null
            try {
                val response = dispatcher.dispatch(call)
                val error = (response.response["error"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                status = when {
                    error == null -> ToolCallStatus.OK
                    error.contains("declined") -> ToolCallStatus.DECLINED
                    else -> ToolCallStatus.ERROR
                }
                result = response.response.toString().take(20_000)
                // look_at_screen's screenshot: Live takes images as video frames, sent just before
                // the response so the model has it when it reads the result.
                response.image?.let { sendImage(it) }
                session.sendToolResponses(listOf(response))
            } finally {
                rec?.toolFinished(call.id, status, result)
                debug?.add("tool", "${call.name} → $status in ${System.currentTimeMillis() - started} ms")
                toolJobs.remove(call.id)
                dispatch(SessionEvent.ToolFinished(call.id))
            }
        }
        toolJobs[call.id] = job
        job.start()
    }

    /** The session's enabled tools for the sub-agent (delegate_task), minus [exclude]. */
    fun helperTools(exclude: Set<String>): List<io.github.first_uninteresting_username.purple.core.tools.ToolSpec> =
        dispatcher?.registry?.available(locked = false)?.map { it.spec }?.filter { it.name !in exclude }.orEmpty()

    /**
     * One sub-agent tool call, run like a Live call (lock state, confirmations, presence, history),
     * but its result goes back to the sub-agent, not to Live.
     */
    suspend fun runForHelper(call: ToolCall, prefix: String = "helper-"): io.github.first_uninteresting_username.purple.core.tools.ToolResponse {
        val d = dispatcher ?: return io.github.first_uninteresting_username.purple.core.tools.ToolResponse(
            call.id, call.name, kotlinx.serialization.json.buildJsonObject { put("error", "The conversation has ended.") }, null,
        )
        val rec = recorder
        val id = prefix + call.id
        rec?.toolStarted(id, call.name, call.args.toString())
        var status = ToolCallStatus.CANCELLED
        var result: String? = null
        try {
            val response = d.dispatch(call)
            val error = (response.response["error"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            status = when {
                error == null -> ToolCallStatus.OK
                error.contains("declined") -> ToolCallStatus.DECLINED
                else -> ToolCallStatus.ERROR
            }
            result = response.response.toString().take(20_000)
            return response
        } finally {
            rec?.toolFinished(id, status, result)
            debug?.add(prefix.removeSuffix("-"), "${call.name} → $status")
        }
    }

    private fun recordUsage(model: String, u: LiveUsage) {
        val tracker = costTracker ?: return
        val sample = GeminiUsageSample(
            promptTokenCount = u.promptTokens,
            promptByModality = u.promptByModality.toModalities(),
            responseTokenCount = u.responseTokens,
            responseByModality = u.responseByModality.toModalities(),
            thoughtsTokenCount = u.thoughtsTokens,
            toolUsePromptTokenCount = u.toolUsePromptTokens,
        )
        val cost = runCatching { tracker.geminiCost(model, sample) }.getOrDefault(0.0)
        extras.update { it.copy(costUsd = it.costUsd + cost) }
        debug?.add("cost", "gemini +$" + String.format(java.util.Locale.ROOT, "%.5f", cost))
        scope.launch {
            runCatching { tracker.recordGemini(recorder?.id, model, sample) }.getOrNull()?.let(::onCap)
        }
    }

    /** Exa calls priced by the client (N14 wires this from the Exa client's usage callback). */
    fun recordExa(kind: String, usd: Double) {
        extras.update { it.copy(costUsd = it.costUsd + usd) }
        val tracker = costTracker ?: return
        val conversation = recorder?.id
        scope.launch { runCatching { tracker.recordExa(conversation, kind, usd) }.getOrNull()?.let(::onCap) }
    }

    /** Shows a longer text in the sheet (the model speaks a summary). */
    fun showCard(title: String, text: String) = extras.update { it.copy(card = TextCard(title, text)) }

    fun dismissCard() = extras.update { it.copy(card = null) }

    /**
     * Tells the model something happened outside the conversation (a T3 Code thread finished…) so
     * it says it out loud; shown as the sheet notice too. Ignored when no session is live.
     */
    fun announce(notice: String, forModel: String) {
        if (!state.value.phase.isLive) return
        // The text-mode chat only answers typed messages: the notice alone tells the user.
        if (chatInbox != null) { extras.update { it.copy(notice = notice) }; return }
        val session = live ?: return
        extras.update { it.copy(notice = notice) }
        scope.launch { runCatching { session.sendText(forModel) } }
    }

    /** Exa search results → source cards (newest first, deduplicated by URL). */
    fun showSources(sources: List<SourceCard>) {
        sources.forEach { recorder?.source(it.url, it.title) }
        extras.update { x -> x.copy(sources = (sources + x.sources).distinctBy { it.url }.take(MAX_SOURCES)) }
    }

    private fun onCap(c: CapCrossing) = extras.update { it.copy(notice = SessionMessages.cap(c)) }

    private fun caption(speaker: Speaker, text: String) {
        captions.append(speaker, text)
        extras.update { it.copy(captions = captions.lines) }
    }

    private fun fail(reason: ErrorReason, detail: String?) {
        extras.update { it.copy(errorDetail = detail) }
        dispatch(SessionEvent.Failed(reason))
    }

    @Synchronized
    private fun dispatch(e: SessionEvent) {
        val fx = machine.dispatch(e)
        for (effect in fx) {
            when (effect) {
                SessionEffect.FlushPlayback -> audio.flush()
                is SessionEffect.Notice -> extras.update { it.copy(notice = SessionMessages.notice(effect.kind)) }
                else -> Unit
            }
            effects(effect)
        }
    }

    private val confirmer = Confirmer { prompt ->
        val d = CompletableDeferred<ConfirmationDecision>()
        confirmations[prompt.callId] = d
        try { d.await() } finally { confirmations.remove(prompt.callId) }
    }

    private val toolObserver = object : ToolObserver {
        override fun onToolStarted(callId: String, presentation: ToolPresentation) = dispatch(
            SessionEvent.ToolStarted(
                callId,
                when (presentation) {
                    ToolPresentation.General -> ToolActivity.General
                    ToolPresentation.Search -> ToolActivity.Search
                    ToolPresentation.Acting -> ToolActivity.Acting
                },
            ),
        )
        override fun onToolFinished(callId: String) = dispatch(SessionEvent.ToolFinished(callId))
        override fun onConfirmationRequested(callId: String, summary: String) {
            dispatch(SessionEvent.ConfirmationRequested(ConfirmationRequest(callId, summary)))
        }
        override fun onConfirmationResolved(callId: String) = dispatch(SessionEvent.ConfirmationResolved(callId))
    }

    private fun toUi(s: SessionState, x: Extras) = SheetUiState(
        presence = s.presence,
        captions = x.captions,
        notice = x.notice,
        error = (s.phase as? Phase.Error)?.let { x.errorDetail ?: SessionMessages.error(it.reason) },
        sources = x.sources,
        confirmation = s.confirmation?.summary,
        muted = x.muted,
        textMode = x.textMode,
        thinkingHarder = x.thinkingHarder,
        thinkingLabel = x.thinkingLabel,
        thinkingAvailable = x.thinkingAvailable,
        thinkingChoices = x.thinkingChoices,
        showThinking = !x.chatModel,
        cost = ExaWiring.costLabel(x.costUsd),
        card = x.card,
        cameraOn = x.cameraOn,
        sharingScreen = x.screenSharing,
        proactiveVideo = x.proactiveVideo,
        actingTarget = x.actingTarget,
        showAgentStop = x.agentUsed,
    )

    private fun Map<String, Int>.toModalities(): Map<Modality, Int> =
        mapNotNull { (k, v) -> Modality.entries.firstOrNull { it.name == k.uppercase() }?.let { it to v } }.toMap()

    private companion object {
        /** Up to 5 s of speech said while connecting is sent once the session is up. */
        const val PRE_ROLL_BYTES = 16_000 * 2 * 5
        const val MAX_SOURCES = 8
        /** Output level under which the model counts as silent (end_conversation waits for it). */
        const val QUIET = 0.02f
    }
}
