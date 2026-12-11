package io.github.first_uninteresting_username.purple

import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyKind
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyStore
import io.github.first_uninteresting_username.purple.core.data.retention.Retention
import io.github.first_uninteresting_username.purple.core.data.settings.SettingsRepository
import io.github.first_uninteresting_username.purple.core.live.catalog.CatalogException
import io.github.first_uninteresting_username.purple.core.live.catalog.GeminiCatalog
import io.github.first_uninteresting_username.purple.feature.settings.KeyCheck
import io.github.first_uninteresting_username.purple.feature.settings.SettingsActions
import io.github.first_uninteresting_username.purple.feature.settings.SettingsUiState
import io.github.first_uninteresting_username.purple.core.live.catalog.VoicePreviewCache
import io.github.first_uninteresting_username.purple.core.live.catalog.VoicePreviewException
import io.github.first_uninteresting_username.purple.core.live.catalog.VoicePreviewer
import io.github.first_uninteresting_username.purple.core.live.session.LiveConnector
import io.github.first_uninteresting_username.purple.core.live.session.LiveFailure
import io.github.first_uninteresting_username.purple.core.t3.PairingLink
import io.github.first_uninteresting_username.purple.core.t3.T3Credentials
import io.github.first_uninteresting_username.purple.core.t3.T3Exception
import io.github.first_uninteresting_username.purple.core.t3.T3Failure
import io.github.first_uninteresting_username.purple.core.t3.T3HttpClient
import io.github.first_uninteresting_username.purple.core.tools.exa.ExaKeyStatus
import io.github.first_uninteresting_username.purple.feature.settings.T3Pairing
import io.github.first_uninteresting_username.purple.feature.settings.VoicePreview
import android.content.ContentResolver
import android.net.Uri
import io.github.first_uninteresting_username.purple.core.data.backup.BackupCodec
import io.github.first_uninteresting_username.purple.core.data.backup.BackupException
import io.github.first_uninteresting_username.purple.core.data.backup.BackupService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Plays a 24 kHz PCM clip (voice previews); [stop] cuts it. */
interface ClipOutput {
    fun play(pcm24k: ByteArray)
    fun stop()
}

/**
 * Backs the settings screen: keys (Gemini validated with a models call, Exa with a free probe),
 * Live model, voice with previews.
 */
class SettingsHolder(
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val keys: ApiKeyStore,
    private val catalog: GeminiCatalog,
    private val exaKeyCheck: suspend (String) -> ExaKeyStatus,
    /** A Live connector using the given Gemini key (voice previews). */
    private val liveConnector: (String) -> LiveConnector,
    private val previewCache: VoicePreviewCache,
    private val clips: ClipOutput,
    private val t3: T3HttpClient,
    private val onRetentionChanged: () -> Unit = {},
    private val deleteAllHistory: () -> Unit = {},
    private val memories: Flow<List<Pair<Long, String>>> = emptyFlow(),
    private val deleteMemory: suspend (Long) -> Unit = {},
    private val backup: BackupService? = null,
    private val files: ContentResolver? = null,
    private val mcp: io.github.first_uninteresting_username.purple.mcp.McpServers? = null,
    private val toolNames: List<String> = emptyList(),
    private val monthTotal: suspend () -> Double = { 0.0 },
    /** A new T3 Code pairing was saved (restarts the expiry reminders). */
    private val onT3Paired: () -> Unit = {},
    /** Notification access is allowed. */
    private val notificationAccess: () -> Boolean = { false },
) {
    private val monthLabel = MutableStateFlow<String?>(null)

    fun refreshCost() {
        scope.launch { monthLabel.value = "$" + String.format(java.util.Locale.ROOT, "%.2f", monthTotal()) + " this month (Gemini + Exa)" }
    }

    /** Loaded tool lists per MCP server id (name → allowed is derived from the config). */
    private val mcpTools = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    private val mcpStatus = MutableStateFlow<Map<String, String>>(emptyMap())

    private fun loadMcpTools(id: String) {
        val m = mcp ?: return
        scope.launch {
            val server = m.servers.first().firstOrNull { it.id == id } ?: return@launch
            mcpStatus.update { it + (id to "Loading tools…") }
            val result = runCatching { m.listTools(server) }
            result.onSuccess { list -> mcpTools.update { it + (id to list.map { t -> t.name }) }; mcpStatus.update { it + (id to "${list.size} tools") } }
            result.onFailure { e -> mcpStatus.update { it + (id to "Couldn't load tools: ${e.message}") } }
        }
    }

    /** Re-reads whether the accessibility service is on (call on resume). */
    fun refreshPhoneControl() = local.update {
        it.copy(
            phoneControlOn = io.github.first_uninteresting_username.purple.a11yservice.PurpleAccessibilityService.Bridge.available,
            notificationAccessOn = notificationAccess(),
        )
    }

    /** Set by the screen: opens the system file picker for export / import. */
    var pickExportFile: (passphrase: String) -> Unit = {}
    var pickImportFile: (passphrase: String) -> Unit = {}

    /** Writes an encrypted backup to [uri] (from the create-document picker). */
    fun exportTo(uri: Uri, passphrase: String) {
        val service = backup ?: return
        val resolver = files ?: return
        scope.launch {
            local.update { it.copy(backupStatus = "Exporting…") }
            val status = runCatching {
                val data = service.collect()
                val bytes = withContext(Dispatchers.Default) { BackupCodec.encrypt(data, passphrase.toCharArray()) }
                withContext(Dispatchers.IO) { resolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) } }
                "Exported ${data.conversations.size} conversations and ${data.memories.size} memories."
            }.getOrElse { "Export failed: ${it.message}" }
            local.update { it.copy(backupStatus = status) }
        }
    }

    /** Restores an encrypted backup from [uri] (from the open-document picker). */
    fun importFrom(uri: Uri, passphrase: String) {
        val service = backup ?: return
        val resolver = files ?: return
        scope.launch {
            local.update { it.copy(backupStatus = "Importing…") }
            val status = try {
                val bytes = withContext(Dispatchers.IO) { resolver.openInputStream(uri)!!.use { it.readBytes() } }
                val data = withContext(Dispatchers.Default) { BackupCodec.decrypt(bytes, passphrase.toCharArray()) }
                val added = service.restore(data)
                "Imported: settings, memories, $added new conversations."
            } catch (e: BackupException) {
                e.message
            } catch (e: Exception) {
                "Import failed: ${e.message}"
            }
            local.update { it.copy(backupStatus = status) }
        }
    }

    private var previewJob: Job? = null

    private val local = MutableStateFlow(SettingsUiState())

    init {
        scope.launch { keys.isSet(ApiKeyKind.AGENT).collect { set -> local.update { it.copy(agent = it.agent.copy(keySet = set)) } } }
    }

    private val mcpUi = combine(
        mcp?.servers ?: kotlinx.coroutines.flow.flowOf(emptyList()), mcpTools, mcpStatus,
    ) { servers, tools, status ->
        servers.map { s ->
            io.github.first_uninteresting_username.purple.feature.settings.McpServerUi(
                s.id, s.name, s.url, s.enabled,
                tools = tools[s.id]?.map { t -> t to (s.allowedTools == null || t in s.allowedTools!!) },
                status = status[s.id],
            )
        }
    }

    val state: StateFlow<SettingsUiState> = combine(
        combine(local, mcpUi) { l, m -> l.copy(mcpServers = m) },
        settings.settings, keys.isSet(ApiKeyKind.GEMINI), keys.isSet(ApiKeyKind.EXA), memories.onStart { emit(emptyList()) },
    ) { l, s, gemini, exa, mem ->
        l.copy(
            geminiKeySet = gemini, exaKeySet = exa, model = s.liveModel, voice = s.voice, retention = s.retention.name, memories = mem,
            prefs = io.github.first_uninteresting_username.purple.feature.settings.GeneralPrefs(
                language = s.language, thinkingDefault = s.thinkingDefault.name, silenceTimeoutSec = s.silenceTimeoutSec,
                confirmations = s.confirmations, everythingNeedsUnlock = s.lockScreenScope == io.github.first_uninteresting_username.purple.core.data.settings.LockScreenScope.EVERYTHING_REQUIRES_UNLOCK,
                locationOnLockScreen = s.locationOnLockScreen, screenShareWithPrompt = s.screenShareWithPrompt,
                earcons = s.earcons, customInstructions = s.customInstructions, monthlyCapUsd = s.monthlyCapUsd, monthTotal = l.prefs.monthTotal,
            ),
            tools = toolNames.map { it to (it !in s.disabledTools) },
            systemPrompt = s.systemPrompt,
            agent = io.github.first_uninteresting_username.purple.feature.settings.AgentUi(
                api = s.agentApi, baseUrl = s.agentBaseUrl, model = s.agentModel, keySet = l.agent.keySet,
            ),
        )
    }.combine(monthLabel) { st, m -> st.copy(prefs = st.prefs.copy(monthTotal = m)) }
        .stateIn(scope, SharingStarted.Eagerly, SettingsUiState())

    val actions = SettingsActions(
        onSaveGeminiKey = { key -> scope.launch { keys.set(ApiKeyKind.GEMINI, key); refreshCatalog() } },
        onClearGeminiKey = { scope.launch { keys.clear(ApiKeyKind.GEMINI); local.update { it.copy(geminiCheck = KeyCheck.NotChecked, models = emptyList(), voices = emptyList()) } } },
        onSaveExaKey = { key -> scope.launch { keys.set(ApiKeyKind.EXA, key); checkExaKey() } },
        onClearExaKey = { scope.launch { keys.clear(ApiKeyKind.EXA); local.update { it.copy(exaCheck = KeyCheck.NotChecked) } } },
        onModel = { id -> scope.launch { settings.update { it.copy(liveModel = id.removePrefix("models/")) } } },
        onVoice = { id -> scope.launch { settings.update { it.copy(voice = id) } } },
        onPreviewVoice = ::preview,
        onPairT3 = ::pairT3,
        onRetention = { id ->
            scope.launch {
                val r = Retention.entries.firstOrNull { it.name == id } ?: return@launch
                settings.update { it.copy(retention = r) }
                onRetentionChanged()
            }
        },
        onDeleteAllHistory = deleteAllHistory,
        onDeleteMemory = { id -> scope.launch { deleteMemory(id) } },
        onAddMcpServer = { name, url, auth -> scope.launch { mcp?.add(name, url, auth)?.let { loadMcpTools(it.id) } } },
        onRemoveMcpServer = { id -> scope.launch { mcp?.remove(id) } },
        onMcpServerEnabled = { id, on -> scope.launch { mcp?.setEnabled(id, on) } },
        onLoadMcpTools = ::loadMcpTools,
        onPrefs = { p ->
            scope.launch {
                settings.update {
                    it.copy(
                        language = p.language.trim(),
                        thinkingDefault = io.github.first_uninteresting_username.purple.core.data.settings.ThinkingDefault.valueOf(p.thinkingDefault),
                        silenceTimeoutSec = p.silenceTimeoutSec,
                        confirmations = p.confirmations,
                        lockScreenScope = if (p.everythingNeedsUnlock) io.github.first_uninteresting_username.purple.core.data.settings.LockScreenScope.EVERYTHING_REQUIRES_UNLOCK
                        else io.github.first_uninteresting_username.purple.core.data.settings.LockScreenScope.LIMITED,
                        locationOnLockScreen = p.locationOnLockScreen,
                        screenShareWithPrompt = p.screenShareWithPrompt,
                        earcons = p.earcons,
                        customInstructions = p.customInstructions,
                        monthlyCapUsd = p.monthlyCapUsd,
                    )
                }
            }
        },
        onSystemPrompt = { text -> scope.launch { settings.update { it.copy(systemPrompt = text?.takeIf { t -> t.isNotBlank() && t != io.github.first_uninteresting_username.purple.core.live.session.SetupBuilder.DEFAULT_PROMPT }) } } },
        onToolEnabled = { name, on -> scope.launch { settings.update { it.copy(disabledTools = if (on) it.disabledTools - name else it.disabledTools + name) } } },
        onMcpToolAllowed = { id, tool, on -> scope.launch { mcp?.setToolAllowed(id, tool, on, mcpTools.value[id].orEmpty()) } },
        onExport = { pass -> pickExportFile(pass) },
        onImport = { pass -> pickImportFile(pass) },
        onAgent = { api, url, model -> scope.launch { settings.update { it.copy(agentApi = api, agentBaseUrl = url, agentModel = model) } } },
        onSaveAgentKey = { key -> scope.launch { keys.set(ApiKeyKind.AGENT, key) } },
        onClearAgentKey = { scope.launch { keys.clear(ApiKeyKind.AGENT) } },
        onUnpairT3 = { scope.launch { keys.clear(ApiKeyKind.T3_CREDENTIAL); local.update { it.copy(t3 = T3Pairing.NotPaired) } } },
    )

    /** Pairs with a T3 Code server from a pasted pairing link (docs/t3code.md "Pairing and auth"). */
    fun pairT3(text: String) {
        val link = PairingLink.parse(text)
        if (link == null) {
            local.update { it.copy(t3 = T3Pairing.Failed("That doesn't look like a T3 Code pairing link (…/pair#token=…).")) }
            return
        }
        scope.launch {
            local.update { it.copy(t3 = T3Pairing.Pairing) }
            try {
                val label = runCatching { t3.environment(link.origin).label }.getOrNull()
                val creds = t3.pair(link).copy(serverLabel = label)
                keys.set(ApiKeyKind.T3_CREDENTIAL, creds.encode())
                onT3Paired()
                checkT3(creds)
            } catch (e: T3Exception) {
                local.update { it.copy(t3 = T3Pairing.Failed(t3Message(e, pairing = true))) }
            }
        }
    }

    /** Shows the stored pairing and whether the server answers. */
    fun refreshT3() {
        scope.launch {
            val creds = keys.get(ApiKeyKind.T3_CREDENTIAL)?.let(T3Credentials::decode)
            if (creds == null) local.update { it.copy(t3 = T3Pairing.NotPaired) } else checkT3(creds)
        }
    }

    private suspend fun checkT3(creds: T3Credentials) {
        val name = creds.serverLabel ?: creds.origin
        local.update { it.copy(t3 = T3Pairing.Paired(name, "Checking…")) }
        val status = try {
            val shell = t3.shell(creds)
            val expiry = io.github.first_uninteresting_username.purple.core.t3.T3Expiry.label(
                io.github.first_uninteresting_username.purple.core.t3.T3Expiry.of(creds, System.currentTimeMillis()),
            )
            listOfNotNull("Connected · ${shell.projects.size} projects, ${shell.activeThreads().size} threads", expiry).joinToString(" · ")
        } catch (e: T3Exception) {
            t3Message(e, pairing = false)
        }
        local.update { it.copy(t3 = T3Pairing.Paired(name, status)) }
    }

    private fun t3Message(e: T3Exception, pairing: Boolean) = when (e.failure) {
        T3Failure.Unauthorized ->
            if (pairing) "The pairing link was already used or has expired (they last 5 minutes). Make a new one with `t3 pair`."
            else "T3 Code no longer accepts this phone (revoked or expired). Forget it and pair again."
        T3Failure.ScopeMissing -> "The pairing link doesn't allow reading and running threads. Make one with the default scopes."
        T3Failure.Incompatible -> "This T3 Code version speaks a different protocol; update T3 Code or Purple."
        T3Failure.Network -> "Can't reach T3 Code right now (tunnel down, or Purple has no network permission)."
        T3Failure.NotFound, T3Failure.Server -> "T3 Code answered with an error: ${e.message}"
    }

    /** Validates the saved Exa key (free call). */
    fun checkExaKey() {
        scope.launch {
            val key = keys.get(ApiKeyKind.EXA) ?: return@launch
            local.update { it.copy(exaCheck = KeyCheck.Checking) }
            val check = when (exaKeyCheck(key)) {
                ExaKeyStatus.Valid -> KeyCheck.Valid
                ExaKeyStatus.Invalid -> KeyCheck.Failed("Exa rejected this key.")
                ExaKeyStatus.OutOfCredits -> KeyCheck.Failed("The key works but the Exa account is out of credits.")
                ExaKeyStatus.RateLimited -> KeyCheck.Failed("Rate limited; try again in a minute.")
                ExaKeyStatus.ServerError -> KeyCheck.Failed("Exa had an error; try again later.")
                ExaKeyStatus.Network -> KeyCheck.Failed("No connection (or Purple has no network permission).")
            }
            local.update { it.copy(exaCheck = check) }
        }
    }

    /** Plays [voiceId] reading a short sentence: cached, else generated with a short Live session. */
    fun preview(voiceId: String) {
        previewJob?.cancel()
        clips.stop()
        previewJob = scope.launch {
            local.update { it.copy(preview = VoicePreview(voiceId, VoicePreview.Status.Loading)) }
            val status = try {
                val key = keys.get(ApiKeyKind.GEMINI) ?: throw VoicePreviewException(LiveFailure.InvalidKey, "no key")
                val pcm = VoicePreviewer(liveConnector(key), model = { state.value.model }, cache = previewCache).preview(voiceId)
                local.update { it.copy(preview = VoicePreview(voiceId, VoicePreview.Status.Playing)) }
                clips.play(pcm)
                delay(pcm.size / 48L + 200) // 24 kHz × 2 bytes = 48 bytes per ms
                null
            } catch (e: VoicePreviewException) {
                VoicePreview(voiceId, VoicePreview.Status.Failed(previewMessage(e)))
            }
            local.update { it.copy(preview = status) }
        }
    }

    private fun previewMessage(e: VoicePreviewException) = when (e.failure) {
        LiveFailure.InvalidKey -> "Gemini key missing or rejected."
        LiveFailure.QuotaExceeded -> "Rate limited; try again later."
        LiveFailure.ModelUnavailable -> "The selected Live model is unavailable."
        LiveFailure.NoNetworkPermission, LiveFailure.Network -> "No connection (or it timed out)."
        else -> e.message ?: "unknown error"
    }

    /** Validates the saved Gemini key and loads models + voices. */
    fun refreshCatalog() {
        scope.launch {
            val key = keys.get(ApiKeyKind.GEMINI) ?: return@launch
            local.update { it.copy(geminiCheck = KeyCheck.Checking, voicesLoading = true) }
            try {
                val models = catalog.liveModels(key)
                local.update { it.copy(geminiCheck = KeyCheck.Valid, models = models) }
                val voices = catalog.voices(key)
                local.update { it.copy(voices = voices.sortedBy { v -> v.displayName.lowercase() }) }
            } catch (e: CatalogException) {
                local.update { it.copy(geminiCheck = KeyCheck.Failed(message(e))) }
            } finally {
                local.update { it.copy(voicesLoading = false) }
            }
        }
    }

    private fun message(e: CatalogException) = when (e.kind) {
        CatalogException.Kind.InvalidKey -> "Gemini rejected this key."
        CatalogException.Kind.RateLimited -> "Rate limited; the key looks valid. Try again later."
        CatalogException.Kind.Network -> "No connection (or Purple has no network permission)."
        CatalogException.Kind.Server -> "Gemini error: ${e.message}"
    }
}
