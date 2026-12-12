package io.github.first_uninteresting_username.purple

import android.app.KeyguardManager
import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import io.github.first_uninteresting_username.purple.assistant.AssistantHost
import io.github.first_uninteresting_username.purple.core.audio.device.AndroidAssistantAudio
import io.github.first_uninteresting_username.purple.core.data.cost.CostTracker
import io.github.first_uninteresting_username.purple.core.data.db.PurpleDatabase
import io.github.first_uninteresting_username.purple.core.data.keys.AndroidKeystoreCipher
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyKind
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyStore
import io.github.first_uninteresting_username.purple.core.data.settings.LockScreenScope
import io.github.first_uninteresting_username.purple.core.data.settings.SettingsRepository
import io.github.first_uninteresting_username.purple.core.data.settings.ThinkingDefault
import io.github.first_uninteresting_username.purple.core.live.catalog.GeminiCatalog
import io.github.first_uninteresting_username.purple.core.live.session.GenAiLiveConnector
import io.github.first_uninteresting_username.purple.core.live.session.SetupInput
import io.github.first_uninteresting_username.purple.core.live.session.ThinkingLevel
import io.github.first_uninteresting_username.purple.core.live.state.ErrorReason
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolRegistry
import io.github.first_uninteresting_username.purple.core.tools.Unlocker
import io.github.first_uninteresting_username.purple.core.tools.exa.ExaTools
import io.github.first_uninteresting_username.purple.session.ExaWiring
import io.github.first_uninteresting_username.purple.session.SessionConfig
import io.github.first_uninteresting_username.purple.session.SessionController
import io.github.first_uninteresting_username.purple.session.SessionMessages
import io.github.first_uninteresting_username.purple.session.SessionSetupException
import java.time.Clock
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import io.github.first_uninteresting_username.purple.core.audio.device.ClipPlayer
import io.github.first_uninteresting_username.purple.core.live.catalog.FileVoicePreviewCache
import io.github.first_uninteresting_username.purple.core.t3.T3Credentials
import io.github.first_uninteresting_username.purple.core.t3.T3HttpClient
import io.github.first_uninteresting_username.purple.session.T3Wiring
import io.github.first_uninteresting_username.purple.session.T3ExpiryJob
import io.github.first_uninteresting_username.purple.core.tools.exa.ExaClient
import java.io.File
import io.github.first_uninteresting_username.purple.core.data.backup.BackupService
import io.github.first_uninteresting_username.purple.core.data.db.MemoryEntity
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import io.github.first_uninteresting_username.purple.mcp.McpServers
import io.github.first_uninteresting_username.purple.core.data.db.RoomHistoryStore
import io.github.first_uninteresting_username.purple.a11yservice.PurpleAccessibilityService
import io.github.first_uninteresting_username.purple.core.tools.agent.AgentStop
import io.github.first_uninteresting_username.purple.core.tools.agent.AgentTools
import io.github.first_uninteresting_username.purple.core.tools.device.DeviceTools
import io.github.first_uninteresting_username.purple.core.tools.device.PhoneTools
import io.github.first_uninteresting_username.purple.session.AndroidPhoneActions
import io.github.first_uninteresting_username.purple.core.tools.memory.Memory
import io.github.first_uninteresting_username.purple.session.AndroidDeviceActions
import io.github.first_uninteresting_username.purple.session.DebugLog
import io.github.first_uninteresting_username.purple.core.tools.screen.ScreenAccess
import io.github.first_uninteresting_username.purple.core.tools.screen.ScreenContext
import io.github.first_uninteresting_username.purple.core.tools.screen.ScreenTools
import io.github.first_uninteresting_username.purple.core.tools.session.SessionControls
import io.github.first_uninteresting_username.purple.core.tools.session.SessionTools
import io.github.first_uninteresting_username.purple.core.tools.memory.MemoryAccess
import io.github.first_uninteresting_username.purple.core.tools.memory.MemoryTools
import io.github.first_uninteresting_username.purple.core.data.retention.RetentionCleaner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

private val Context.settingsStore by preferencesDataStore("settings")
private val Context.keyStore by preferencesDataStore("api_keys")

/**
 * Manual dependency injection: one container per process, owned by [PurpleApp]. Chosen over
 * Hilt/Koin to keep the dependency graph small and auditable (GrapheneOS, no reflection DI).
 */
class AppContainer(private val context: Context) {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settings = SettingsRepository(context.settingsStore)
    val keys = ApiKeyStore(context.keyStore, AndroidKeystoreCipher())
    val database: PurpleDatabase by lazy { PurpleDatabase.create(context) }
    val costTracker: CostTracker by lazy {
        CostTracker(database.usage(), Clock.systemDefaultZone(), monthlyCapUsd = { monthlyCap })
    }
    private val http = OkHttpClient()
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    val catalog = GeminiCatalog(http)

    /** The process-wide session owner (assistant window, launcher "Talk", notification). */
    val host: AssistantHost by lazy { AssistantHost(context, this) }

    @Volatile private var geminiKey: String? = null
    @Volatile private var exaKey: String? = null
    @Volatile private var monthlyCap: Double? = null

    @Volatile private var t3: T3Wiring? = null
    @Volatile private var sessionExa: ExaTools? = null

    private fun io.github.first_uninteresting_username.purple.core.tools.Tool.requiringUnlock() = object : io.github.first_uninteresting_username.purple.core.tools.Tool {
        override val spec = this@requiringUnlock.spec.copy(lockScreenAllowed = false)
        override suspend fun invoke(args: kotlinx.serialization.json.JsonObject) = this@requiringUnlock.invoke(args)
    }

    /** Built-in tool names for the per-tool toggles in settings. */
    val builtInToolNames: List<String> by lazy {
        (sessionTools.all + memoryTools.all + screenTools.all + deviceTools.all + phoneTools.all + notificationTools.all + agentTools.all + locationTools.all + weatherTools.all + codeTools.all + displayTools.all + delegateTools.all).map { it.spec.name } +
            listOf("quick_search", "search", "read_url", "research", "t3_list_threads", "t3_read_thread", "t3_send_message", "t3_answer", "t3_start_thread",
                "t3_configure_thread", "t3_stop_thread", "t3_archive_thread", "t3_delete_thread", "t3_list_models")
    }

    val debugLog = DebugLog()

    /** run_code: one JavaScript sandbox per session, connected on the first call, closed when the session ends. */
    private val codeRunner = io.github.first_uninteresting_username.purple.core.tools.code.CodeRunner(
        engine = { io.github.first_uninteresting_username.purple.session.AndroidJsEngine.connect(context) },
    )
    private val codeTools = io.github.first_uninteresting_username.purple.core.tools.code.CodeTools(codeRunner)

    /** Whether this phone's WebView offers every sandbox feature run_code needs; checked once per process. */
    @Volatile private var codeSupported: Boolean? = null

    private suspend fun checkCodeSupport() {
        if (codeSupported != null) return
        // Not cached on a timeout: the next session checks again.
        kotlinx.coroutines.withTimeoutOrNull(3_000) {
            runCatching { io.github.first_uninteresting_username.purple.session.AndroidJsEngine.probe(context) }.getOrDefault(false)
        }?.let { codeSupported = it }
    }

    /** show_formatted: markdown cards in the text-mode conversation. */
    private val displayTools by lazy {
        io.github.first_uninteresting_username.purple.core.tools.display.DisplayTools(show = { md -> host.controller.showFormatted(md) })
    }

    /** get_location: LocationManager (no Play services) + public Nominatim for the place name. */
    private val locationTools by lazy {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "dev"
        io.github.first_uninteresting_username.purple.core.tools.location.LocationTools(
            source = io.github.first_uninteresting_username.purple.session.AndroidLocationSource(
                context, locked = { keyguard.isKeyguardLocked }, ensurePermissions = { perms -> host.ensurePermissions(*perms) },
            ),
            places = io.github.first_uninteresting_username.purple.core.tools.location.NominatimClient(
                http, userAgent = "Purple/$version (Android voice assistant)",
            ),
        )
    }

    /** Open-Meteo weather; "here" uses the location tool, under the same lock-screen setting. */
    private val weatherTools by lazy {
        io.github.first_uninteresting_username.purple.core.tools.weather.WeatherTools(
            io.github.first_uninteresting_username.purple.core.tools.weather.OpenMeteoClient(http),
            locate = {
                if (keyguard.isKeyguardLocked && !settings.current().locationOnLockScreen) {
                    Result.failure(IllegalStateException("Location is off on the lock screen (a setting); the user can unlock or name a place."))
                } else {
                    locationTools.locate()
                }
            },
        )
    }

    val mcp = McpServers(context.settingsStore, keys, http)

    private suspend fun registry(exa: ExaTools, mcpTools: List<io.github.first_uninteresting_username.purple.core.tools.Tool>): ToolRegistry {
        val s = settings.current()
        val location = if (s.locationOnLockScreen) locationTools.all else locationTools.all.map { it.requiringUnlock() }
        val tools = (if (exaKey.isNullOrBlank()) emptyList() else exa.all) + t3?.tools?.all.orEmpty() + memoryTools.all +
            screenTools.all + deviceTools.all + phoneTools.all + notificationTools.all + agentTools.all + location + weatherTools.all + displayTools.all + mcpTools +
            (if (codeSupported == true) codeTools.all else emptyList()) +
            (if (s.agentApi != null && s.agentModel.isNotBlank()) delegateTools.all else emptyList())
        val scoped = if (s.lockScreenScope == LockScreenScope.EVERYTHING_REQUIRES_UNLOCK) tools.map { it.requiringUnlock() } else tools
        // Closing Purple always works, locked or not.
        return ToolRegistry(sessionTools.all + scoped).withEnabled(s.disabledTools.associateWith { false })
    }

    init {
        // MCP servers edited while a session runs: rebuild the tool set and send a context update.
        background.launch {
            mcp.servers.drop(1).collect {
                val exa = sessionExa ?: return@collect
                if (host.controller.state.value.phase.isLive) host.controller.replaceTools(registry(exa, mcp.tools()))
            }
        }
    }

    /** Held while a delegated task drives the phone (Purple's own phone tools wait). */
    private val phoneLock = io.github.first_uninteresting_username.purple.core.tools.agent.PhoneLock()

    /** Global stop for phone control; reset at each session start. */
    val agentStop = AgentStop()
    private val agentTools by lazy {
        PurpleAccessibilityService.Bridge.onActing = { node -> host.controller.setActingTarget(node?.let { it.centerX to it.centerY }) }
        PurpleAccessibilityService.Bridge.onBeforeActing = { host.collapseForActing() }
        AgentTools(PurpleAccessibilityService.Bridge, agentStop, lock = phoneLock)
    }

    /** delegate_task: a text model (Settings → Sub-agent) runs long tasks with the session's tools. */
    private val delegateTools by lazy {
        io.github.first_uninteresting_username.purple.core.tools.delegate.DelegateTools(
            object : io.github.first_uninteresting_username.purple.core.tools.delegate.DelegateHost {
                override suspend fun endpoint(): io.github.first_uninteresting_username.purple.core.tools.delegate.AgentEndpoint? {
                    val s = settings.current()
                    val api = io.github.first_uninteresting_username.purple.core.tools.delegate.AgentApi.of(s.agentApi) ?: return null
                    if (s.agentModel.isBlank()) return null
                    return io.github.first_uninteresting_username.purple.core.tools.delegate.AgentEndpoint(
                        api, s.agentBaseUrl, s.agentModel, keys.get(ApiKeyKind.AGENT).orEmpty(),
                    )
                }
                override fun tools() = host.controller.helperTools(io.github.first_uninteresting_username.purple.core.tools.delegate.DelegateTools.NOT_FOR_HELPER)
                override suspend fun run(call: io.github.first_uninteresting_username.purple.core.tools.ToolCall) = host.controller.runForHelper(call)
                override fun stopped() = agentStop.stopped
                override fun context() = "Now: " + ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH)) +
                    " (" + ZonedDateTime.now().zone.id + "). Device locale: " + Locale.getDefault().toLanguageTag() + "."
            },
            http,
            phoneLock,
        )
    }

    /** end_conversation / share_screen: the model closes Purple or shares the screen itself. */
    private val sessionTools by lazy {
        SessionTools(object : SessionControls {
            override fun endAfterReply() = host.controller.endAfterReply()
            override suspend fun setScreenSharing(on: Boolean) = host.shareScreen(on)
        })
    }

    /** "Stop phone control" (sheet or notification): the agent refuses every further step this session. */
    fun stopAgent() {
        agentStop.stop()
        host.controller.setActingTarget(null)
        host.controller.agentStopped()
    }

    private val deviceActions by lazy { AndroidDeviceActions(context) }
    private val deviceTools by lazy { DeviceTools(deviceActions) }
    private val phoneTools by lazy {
        PhoneTools(AndroidPhoneActions(context) { perms -> host.ensurePermissions(*perms) }, notifications = notificationTools, apps = deviceActions::launcherApps)
    }

    /** read_notifications / now_playing over Purple's notification listener (when allowed). */
    private val notificationTools by lazy {
        io.github.first_uninteresting_username.purple.core.tools.notify.NotificationTools(
            io.github.first_uninteresting_username.purple.assistant.PurpleNotificationListener.access(context),
        )
    }

    private val screenTools by lazy {
        ScreenTools(object : ScreenAccess {
            override fun latest() = host.screen?.let { ScreenContext(it.text, it.jpeg != null, it.app) }
            override suspend fun sendScreenshot(): Boolean = host.screen?.jpeg?.let { host.controller.sendImage(it) } ?: false
        })
    }

    private val memoryTools by lazy {
        MemoryTools(object : MemoryAccess {
            override suspend fun all() = database.memories().all().map { Memory(it.id, it.text) }
            override suspend fun add(text: String): Long {
                val now = System.currentTimeMillis()
                return database.memories().insert(MemoryEntity(text = text, createdAt = now, updatedAt = now))
            }
            override suspend fun delete(id: Long) = database.memories().delete(id) > 0
        })
    }

    /** Called by [SessionController] for each session; also refreshes cached keys. */
    private suspend fun sessionConfig(exa: ExaTools, controller: () -> SessionController, scope: CoroutineScope): SessionConfig {
        val s = settings.current()
        geminiKey = keys.get(ApiKeyKind.GEMINI)
        exaKey = keys.get(ApiKeyKind.EXA)
        monthlyCap = s.monthlyCapUsd
        if (geminiKey.isNullOrBlank()) throw SessionSetupException(ErrorReason.InvalidKey, SessionMessages.NO_GEMINI_KEY)
        agentStop.reset()
        agentTools.reset()
        delegateTools.reset()
        t3?.close()
        t3 = keys.get(ApiKeyKind.T3_CREDENTIAL)?.let(T3Credentials::decode)
            ?.takeUnless { it.expired(System.currentTimeMillis()) }
            ?.let { T3Wiring(scope, http, it, controller) }
        sessionExa = exa
        checkCodeSupport()
        val registry = registry(exa, mcp.tools())
        return SessionConfig(
            input = SetupInput(
                model = s.liveModel,
                voice = s.voice,
                languageCode = s.language.ifBlank { null },
                thinking = when (s.thinkingDefault) {
                    ThinkingDefault.MINIMAL -> null
                    ThinkingDefault.LOW -> ThinkingLevel.LOW
                    ThinkingDefault.MEDIUM -> ThinkingLevel.MEDIUM
                    ThinkingDefault.HIGH -> ThinkingLevel.HIGH
                },
                memories = database.memories().all().map { it.text },
                now = ZonedDateTime.now(),
                locale = Locale.getDefault(),
                customInstructions = s.customInstructions,
                promptTemplate = s.systemPrompt,
                registry = registry,
                locked = keyguard.isKeyguardLocked,
                proactiveVideo = s.proactiveVideoDefault,
            ),
            silenceTimeout = s.silenceTimeoutSec?.seconds,
            confirmations = s.confirmations,
            textChat = textChatFactory(),
        )
    }

    /**
     * Text mode on the sub-agent's model when Settings → Sub-agent is set (user, 2026-12-12). One
     * cache key per session, so OpenAI routes the session's requests to the same prompt cache.
     */
    private suspend fun textChatFactory(): io.github.first_uninteresting_username.purple.session.TextChatFactory? {
        val s = settings.current()
        val api = io.github.first_uninteresting_username.purple.core.tools.delegate.AgentApi.of(s.agentApi) ?: return null
        if (s.agentModel.isBlank()) return null
        val endpoint = io.github.first_uninteresting_username.purple.core.tools.delegate.AgentEndpoint(
            api, s.agentBaseUrl, s.agentModel, keys.get(ApiKeyKind.AGENT).orEmpty(),
        )
        val cacheKey = "purple-chat-" + java.util.UUID.randomUUID()
        return io.github.first_uninteresting_username.purple.session.TextChatFactory { system, tools, prior, run, onUsage ->
            io.github.first_uninteresting_username.purple.core.tools.delegate.TextChat(
                endpoint, http, system, tools, prior, run, cacheKey = cacheKey, onUsage = onUsage,
            )
        }
    }

    /**
     * A controller for one assistant window. [unlocker] asks the keyguard to dismiss (needs the
     * session's window); [effects] plays earcons/haptics.
     */
    fun newSessionController(
        scope: CoroutineScope,
        unlocker: Unlocker,
        effects: (SessionEffect) -> Unit,
    ): SessionController {
        lateinit var controller: SessionController
        val exa = ExaWiring.tools(http, apiKey = { exaKey }, controller = { controller })
        controller = SessionController(
            scope = scope,
            connector = GenAiLiveConnector(apiKey = { geminiKey }),
            audio = AndroidAssistantAudio(context),
            config = { sessionConfig(exa, { controller }, scope) },
            costTracker = costTracker,
            lockState = { keyguard.isKeyguardLocked },
            unlocker = unlocker,
            effects = effects,
            history = RoomHistoryStore(database.conversations()),
            debug = debugLog,
        )
        return controller
    }

    private val clipPlayer = ClipPlayer()

    /** The settings screen's state holder (one per screen visit). */
    fun newSettingsHolder(scope: CoroutineScope) = SettingsHolder(
        scope = scope,
        settings = settings,
        keys = keys,
        catalog = catalog,
        exaKeyCheck = { key -> ExaClient(http, apiKey = { null }).checkKey(key) },
        liveConnector = { key -> GenAiLiveConnector(apiKey = { key }) },
        previewCache = FileVoicePreviewCache(File(context.cacheDir, "voice-previews")),
        clips = object : ClipOutput {
            override fun play(pcm24k: ByteArray) = clipPlayer.play(pcm24k)
            override fun stop() = clipPlayer.stop()
        },
        t3 = t3Http,
        onT3Paired = { T3ExpiryJob.paired(context) },
        notificationAccess = { io.github.first_uninteresting_username.purple.assistant.PurpleNotificationListener.granted(context) },
        onRetentionChanged = ::cleanHistory,
        deleteAllHistory = ::deleteAllHistory,
        memories = database.memories().observeAll().map { list -> list.map { it.id to it.text } },
        deleteMemory = { id -> database.memories().delete(id) },
        backup = BackupService(database.conversations(), database.memories(), settings),
        files = context.contentResolver,
        mcp = mcp,
        toolNames = builtInToolNames,
        monthTotal = { costTracker.monthTotal() },
    )

    val t3Http = T3HttpClient(http)

    /** Session ended: close the T3 Code link (watching is per session) and apply history retention. */
    fun onSessionIdle() {
        t3?.close()
        t3 = null
        codeRunner.close()
        cleanHistory()
    }


    /** Deletes conversations older than the retention setting (also at app start). */
    fun cleanHistory() {
        background.launch {
            runCatching {
                RetentionCleaner(database.conversations(), Clock.systemDefaultZone(), deleteFile = { File(it).delete() })
                    .clean(settings.current().retention)
            }
        }
    }

    /** "Delete all history" (settings). */
    fun deleteAllHistory() {
        background.launch {
            runCatching { RetentionCleaner(database.conversations(), Clock.systemDefaultZone(), deleteFile = { File(it).delete() }).deleteAll() }
        }
    }

    suspend fun hasGeminiKey(): Boolean = keys.isSet(ApiKeyKind.GEMINI).first()
}
