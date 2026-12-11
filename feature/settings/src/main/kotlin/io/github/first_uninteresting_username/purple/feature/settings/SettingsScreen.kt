package io.github.first_uninteresting_username.purple.feature.settings

import io.github.first_uninteresting_username.purple.core.live.session.SetupBuilder
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.first_uninteresting_username.purple.core.live.catalog.LiveModel
import io.github.first_uninteresting_username.purple.core.live.catalog.Voice
import io.github.first_uninteresting_username.purple.core.live.catalog.VoiceSearch

/** Result of checking the Gemini key with a models list call. */
sealed interface KeyCheck {
    data object NotChecked : KeyCheck
    data object Checking : KeyCheck
    data object Valid : KeyCheck
    data class Failed(val message: String) : KeyCheck
}

/** Minimal settings for phone testing (PLAN.md "Settings"): keys, Live model, voice. */
data class SettingsUiState(
    val geminiKeySet: Boolean = false,
    val geminiCheck: KeyCheck = KeyCheck.NotChecked,
    val exaKeySet: Boolean = false,
    val exaCheck: KeyCheck = KeyCheck.NotChecked,
    val model: String = "gemini-4-live",
    val models: List<LiveModel> = emptyList(),
    /** null = the model's default voice. */
    val voice: String? = null,
    val voices: List<Voice> = emptyList(),
    val voicesLoading: Boolean = false,
    /** The voice preview being generated/played, if any. */
    val preview: VoicePreview? = null,
    val t3: T3Pairing = T3Pairing.NotPaired,
    /** History retention choice id (see [RETENTION_CHOICES]). */
    val retention: String = "Days90",
    /** Remembered facts (id, text). */
    val memories: List<Pair<Long, String>> = emptyList(),
    /** Last export/import result ("Exported 12 conversations"). */
    val backupStatus: String? = null,
    /** Purple's accessibility service is on. */
    val phoneControlOn: Boolean = false,
    /** Notification access is allowed. */
    val notificationAccessOn: Boolean = false,
    val mcpServers: List<McpServerUi> = emptyList(),
    val prefs: GeneralPrefs = GeneralPrefs(),
    /** Built-in tools and whether each is on. */
    val tools: List<Pair<String, Boolean>> = emptyList(),
    /** Edited main system prompt; null = the built-in one. */
    val systemPrompt: String? = null,
    val agent: AgentUi = AgentUi(),
)

/** The sub-agent endpoint (PLAN.md "Sub-agent"); [api] null = off. */
data class AgentUi(val api: String? = null, val baseUrl: String = "", val model: String = "", val keySet: Boolean = false)

/** API styles for the sub-agent: wire id, label, default base URL (mirrors core:tools `AgentApi`). */
val AGENT_APIS = listOf(
    Triple("openai_chat", "OpenAI Chat Completions", "https://api.openai.com/v1"),
    Triple("openai_responses", "OpenAI Responses", "https://api.openai.com/v1"),
    Triple("anthropic", "Anthropic Messages", "https://api.anthropic.com/v1"),
)

/** The plain preferences of PLAN.md "Settings". */
data class GeneralPrefs(
    /** Edited under Advanced only; "" = the user's language. */
    val language: String = "en-US",
    /** MINIMAL, LOW or MEDIUM. */
    val thinkingDefault: String = "MINIMAL",
    /** null = never end on silence. */
    val silenceTimeoutSec: Int? = 10,
    val confirmations: Boolean = true,
    val everythingNeedsUnlock: Boolean = false,
    val locationOnLockScreen: Boolean = false,
    /** Screen sharing always asks through Android's screen-share prompt. */
    val screenShareWithPrompt: Boolean = false,
    val earcons: Boolean = true,
    val customInstructions: String = "",
    val monthlyCapUsd: Double? = null,
    /** "$1.23 this month". */
    val monthTotal: String? = null,
)

val SILENCE_CHOICES: List<Int?> = listOf(5, 10, 20, 30, 60, null)

/** An MCP server in settings; [tools] = (name, allowed) once loaded. */
data class McpServerUi(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val tools: List<Pair<String, Boolean>>? = null,
    val status: String? = null,
)

/** History retention choices (PLAN.md: 90 days by default; 7 days – forever). */
val RETENTION_CHOICES = listOf("Days7" to "7 days", "Days30" to "30 days", "Days90" to "90 days", "Year" to "1 year", "Forever" to "Forever")

/** The T3 Code connection in settings (PLAN.md "T3 Code"). */
sealed interface T3Pairing {
    data object NotPaired : T3Pairing
    data object Pairing : T3Pairing
    /** [status]: "Connected · 4 projects", "Can't reach it right now", … */
    data class Paired(val server: String, val status: String?) : T3Pairing
    data class Failed(val message: String) : T3Pairing
}

/** A voice preview in the picker (short Live session per voice, cached; docs/verify.md (c)). */
data class VoicePreview(val voiceId: String, val status: Status) {
    sealed interface Status {
        data object Loading : Status
        data object Playing : Status
        data class Failed(val message: String) : Status
    }
}

data class SettingsActions(
    val onSaveGeminiKey: (String) -> Unit = {},
    val onClearGeminiKey: () -> Unit = {},
    val onSaveExaKey: (String) -> Unit = {},
    val onClearExaKey: () -> Unit = {},
    val onModel: (String) -> Unit = {},
    val onVoice: (String?) -> Unit = {},
    val onPreviewVoice: (String) -> Unit = {},
    val onPairT3: (String) -> Unit = {},
    val onUnpairT3: () -> Unit = {},
    val onRetention: (String) -> Unit = {},
    val onDeleteAllHistory: () -> Unit = {},
    val onDeleteMemory: (Long) -> Unit = {},
    /** Pick a file and write an encrypted backup with this passphrase. */
    val onExport: (String) -> Unit = {},
    val onImport: (String) -> Unit = {},
    val onOpenAccessibilitySettings: () -> Unit = {},
    val onOpenNotificationAccess: () -> Unit = {},
    val onOpenAppInfo: () -> Unit = {},
    val onAddMcpServer: (name: String, url: String, auth: String) -> Unit = { _, _, _ -> },
    val onRemoveMcpServer: (String) -> Unit = {},
    val onMcpServerEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onLoadMcpTools: (String) -> Unit = {},
    val onMcpToolAllowed: (serverId: String, tool: String, allowed: Boolean) -> Unit = { _, _, _ -> },
    val onPrefs: (GeneralPrefs) -> Unit = {},
    val onToolEnabled: (String, Boolean) -> Unit = { _, _ -> },
    /** Save an edited main prompt; null = back to the built-in one. */
    val onSystemPrompt: (String?) -> Unit = {},
    /** Sub-agent endpoint: api null = off. */
    val onAgent: (api: String?, baseUrl: String, model: String) -> Unit = { _, _, _ -> },
    val onSaveAgentKey: (String) -> Unit = {},
    val onClearAgentKey: () -> Unit = {},
    val onOpenDebug: () -> Unit = {},
    val onBack: () -> Unit = {},
)

@Composable
fun SettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = actions.onBack) { Text("Done") }
        }
        KeySection(
            title = "Gemini API key",
            isSet = state.geminiKeySet,
            status = keyStatus(state.geminiCheck),
            hint = "From Google AI Studio (aistudio.google.com/apikey), on a billing-enabled project.",
            onSave = actions.onSaveGeminiKey,
            onClear = actions.onClearGeminiKey,
        )
        KeySection(
            title = "Exa API key",
            isSet = state.exaKeySet,
            status = keyStatus(state.exaCheck),
            hint = "From dashboard.exa.ai. Optional: without it Purple has no web search.",
            onSave = actions.onSaveExaKey,
            onClear = actions.onClearExaKey,
        )
        HorizontalDivider()
        T3Section(state.t3, actions.onPairT3, actions.onUnpairT3)
        HorizontalDivider()
        ModelSection(state.model, state.models, actions.onModel)
        HorizontalDivider()
        VoiceSection(state.voice, state.voices, state.voicesLoading, state.preview, actions.onVoice, actions.onPreviewVoice)
        HorizontalDivider()
        GeneralSection(state.prefs, actions.onPrefs)
        HorizontalDivider()
        ToolsSection(state.tools, actions.onToolEnabled)
        HorizontalDivider()
        HistorySection(state.retention, actions.onRetention, actions.onDeleteAllHistory)
        HorizontalDivider()
        MemorySection(state.memories, actions.onDeleteMemory)
        HorizontalDivider()
        McpSection(state.mcpServers, actions)
        HorizontalDivider()
        SubAgentSection(state.agent, actions)
        HorizontalDivider()
        PhoneControlSection(state.phoneControlOn, actions.onOpenAccessibilitySettings, actions.onOpenAppInfo)
        NotificationAccessSection(state.notificationAccessOn, actions.onOpenNotificationAccess, actions.onOpenAppInfo)
        HorizontalDivider()
        BackupSection(state.backupStatus, actions.onExport, actions.onImport)
        HorizontalDivider()
        AdvancedSection(state.systemPrompt, actions.onSystemPrompt, state.prefs.language) { lang -> actions.onPrefs(state.prefs.copy(language = lang)) }
        TextButton(onClick = actions.onOpenDebug) { Text("Debug panel") }
    }
}

/**
 * Advanced: the main system prompt, editable, with the app's placeholders. Collapsed by default.
 * Custom instructions (Conversation) stay separate and are added after it.
 */
@Composable
private fun AdvancedSection(saved: String?, onSave: (String?) -> Unit, language: String, onLanguage: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val current = saved ?: SetupBuilder.DEFAULT_PROMPT
    var text by rememberSaveable(current) { mutableStateOf(current) }
    var lang by rememberSaveable(language) { mutableStateOf(language) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Advanced", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show") }
        }
        if (!open) return@Column
        Text("Language", style = MaterialTheme.typography.bodyMedium)
        Text(
            "Purple always speaks this language (a code like en-US or pl-PL), even when you speak another. " +
                "Empty: it answers in the language you speak.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(lang, { lang = it.trim() }, label = { Text("Language") }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(onClick = { onLanguage(lang) }, enabled = lang != language) { Text("Save") }
        }
        TextButton(onClick = { lang = "en-US"; onLanguage("en-US") }, enabled = language != "en-US") { Text("Back to English") }
        Text("System prompt" + if (saved != null) " (edited)" else "", style = MaterialTheme.typography.bodyMedium)
        Text(
            "Purple fills in these placeholders when a session starts; leave one out to drop that part. " +
                "Custom instructions are still added after this prompt. Tool definitions are sent to Gemini " +
                "separately from the prompt, so they have no placeholder.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SetupBuilder.Slot.entries.forEach { slot ->
            Text("${slot.token}: ${slot.label}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(text, { text = it }, label = { Text("System prompt") }, minLines = 6, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onSave(text) }, enabled = text != current && text.isNotBlank()) { Text("Save prompt") }
            TextButton(onClick = { text = SetupBuilder.DEFAULT_PROMPT; onSave(null) }, enabled = saved != null || text != current) { Text("Reset to default") }
        }
    }
}

/**
 * Sub-agent (PLAN.md "Sub-agent"): an optional text model Purple hands long tasks to
 * (`delegate_task`). Any OpenAI Chat Completions, OpenAI Responses or Anthropic Messages endpoint.
 */
@Composable
private fun SubAgentSection(a: AgentUi, actions: SettingsActions) {
    var api by remember(a.api) { mutableStateOf(a.api) }
    var url by remember(a.baseUrl) { mutableStateOf(a.baseUrl) }
    var model by remember(a.model) { mutableStateOf(a.model) }
    var key by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Sub-agent", style = MaterialTheme.typography.titleMedium)
        Text(
            "Optional. A text model Purple hands tasks with many steps to (long phone control, work across apps). It uses " +
                "Purple's tools, with the same confirmations; Purple keeps talking while it works.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChoiceRow("Off", selected = api == null) { api = null }
        AGENT_APIS.forEach { (id, label, _) -> ChoiceRow(label, selected = api == id) { api = id } }
        if (api != null) {
            val default = AGENT_APIS.first { it.first == api }.third
            OutlinedTextField(url, { url = it.trim() }, label = { Text("Base URL (empty = $default)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(model, { model = it.trim() }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        TextButton(
            onClick = { actions.onAgent(api, url, model) },
            enabled = (api != a.api || url != a.baseUrl || model != a.model) && (api == null || model.isNotBlank()),
        ) { Text("Save") }
        if (api != null || a.api != null) {
            Text(if (a.keySet) "API key saved" else "No API key (fine for local servers)", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    key, { key = it }, label = { Text("API key") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { actions.onSaveAgentKey(key); key = "" }, enabled = key.isNotBlank()) { Text("Save") }
            }
            if (a.keySet) TextButton(onClick = actions.onClearAgentKey) { Text("Remove key") }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun GeneralSection(p: GeneralPrefs, onPrefs: (GeneralPrefs) -> Unit) {
    var instructions by remember(p.customInstructions) { mutableStateOf(p.customInstructions) }
    var cap by remember(p.monthlyCapUsd) { mutableStateOf(p.monthlyCapUsd?.toString().orEmpty()) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Conversation", style = MaterialTheme.typography.titleMedium)
        Text("Thinking by default", style = MaterialTheme.typography.bodyMedium)
        listOf("MINIMAL" to "Fast (minimal)", "LOW" to "Low", "MEDIUM" to "Medium", "HIGH" to "High").forEach { (id, label) ->
            ChoiceRow(label, selected = p.thinkingDefault == id) { onPrefs(p.copy(thinkingDefault = id)) }
        }
        Text("End after silence", style = MaterialTheme.typography.bodyMedium)
        SILENCE_CHOICES.forEach { sec -> ChoiceRow(sec?.let { "$it s" } ?: "Never", selected = p.silenceTimeoutSec == sec) { onPrefs(p.copy(silenceTimeoutSec = sec)) } }
        SwitchRow("Ask before sending, calling, deleting, paying", p.confirmations) { onPrefs(p.copy(confirmations = it)) }
        SwitchRow("On the lock screen, everything needs unlock", p.everythingNeedsUnlock) { onPrefs(p.copy(everythingNeedsUnlock = it)) }
        SwitchRow("Location on the lock screen", p.locationOnLockScreen) { onPrefs(p.copy(locationOnLockScreen = it)) }
        SwitchRow("Share screen through Android's prompt", p.screenShareWithPrompt) { onPrefs(p.copy(screenShareWithPrompt = it)) }
        if (p.screenShareWithPrompt) {
            Text(
                "Asks each time and lets you pick the whole screen or one app. Off: with phone control on, sharing starts without asking and leaves Purple's sheet out.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        SwitchRow("Earcons", p.earcons) { onPrefs(p.copy(earcons = it)) }
        OutlinedTextField(instructions, { instructions = it }, label = { Text("Custom instructions") }, modifier = Modifier.fillMaxWidth())
        TextButton(onClick = { onPrefs(p.copy(customInstructions = instructions)) }, enabled = instructions != p.customInstructions) { Text("Save instructions") }
        Text("Cost", style = MaterialTheme.typography.titleMedium)
        p.monthTotal?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                cap, { cap = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Monthly cap, USD (empty = off)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onPrefs(p.copy(monthlyCapUsd = cap.toDoubleOrNull()?.takeIf { it > 0 })) }) { Text("Set") }
        }
    }
}

@Composable
private fun ToolsSection(tools: List<Pair<String, Boolean>>, onToggle: (String, Boolean) -> Unit) {
    if (tools.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Tools", style = MaterialTheme.typography.titleMedium)
        tools.forEach { (name, on) -> SwitchRow(name, on) { onToggle(name, it) } }
    }
}

/** The debug panel: live event log (tool calls, tokens, latency, reconnects, costs). */
@Composable
fun DebugScreen(lines: List<String>, onClear: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Debug", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onClear) { Text("Clear") }
            TextButton(onClick = onBack) { Text("Done") }
        }
        if (lines.isEmpty()) Text("Nothing yet. Events appear here during a conversation.")
        LazyColumn(Modifier.fillMaxSize()) {
            items(lines.reversed()) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
        }
    }
}

@Composable
private fun MemorySection(memories: List<Pair<Long, String>>, onDelete: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Memory", style = MaterialTheme.typography.titleMedium)
        if (memories.isEmpty()) {
            Text("Nothing yet. Say “remember that …” in a conversation.", style = MaterialTheme.typography.bodyMedium)
        }
        memories.forEach { (id, text) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { onDelete(id) }, modifier = Modifier.semantics { contentDescription = "Forget $text" }) { Text("Forget") }
            }
        }
    }
}

@Composable
private fun McpSection(servers: List<McpServerUi>, actions: SettingsActions) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var auth by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("MCP servers", style = MaterialTheme.typography.titleMedium)
        Text(
            "Tools from your own MCP servers (Streamable HTTP). Read-only tools run silently; others ask first.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        servers.forEach { s ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, style = MaterialTheme.typography.bodyLarge)
                        Text(s.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.Switch(
                        checked = s.enabled, onCheckedChange = { actions.onMcpServerEnabled(s.id, it) },
                        modifier = Modifier.semantics { contentDescription = "Use ${s.name}" },
                    )
                }
                s.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                s.tools?.forEach { (tool, allowed) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = allowed, onCheckedChange = { actions.onMcpToolAllowed(s.id, tool, it) })
                        Text(tool, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.tools == null) TextButton(onClick = { actions.onLoadMcpTools(s.id) }) { Text("Tools…") }
                    TextButton(onClick = { actions.onRemoveMcpServer(s.id) }) { Text("Remove ${s.name}") }
                }
            }
        }
        OutlinedTextField(name, { name = it }, label = { Text("Server name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(url, { url = it.trim() }, label = { Text("Server URL (https://…/mcp)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            auth, { auth = it }, label = { Text("Auth token or header (optional)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { actions.onAddMcpServer(name, url, auth); name = ""; url = ""; auth = "" },
            enabled = name.isNotBlank() && url.startsWith("https://"),
        ) { Text("Add MCP server") }
    }
}

@Composable
private fun PhoneControlSection(on: Boolean, onOpenAccessibility: () -> Unit, onOpenAppInfo: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Phone control", style = MaterialTheme.typography.titleMedium)
        Text(if (on) "On" else "Off", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Text(
            "Lets Purple read the app in front and tap, type and scroll when you ask it to, only during a conversation. " +
                "Taps that send, pay, delete, call or share ask you first, and “Stop phone control” in the sheet or the " +
                "notification ends it at once.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (!on) {
            Text(
                "Sideloaded apps: if the switch is greyed out, open App info → ⋮ → “Allow restricted settings” first.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenAccessibility) { Text("Turn on in Accessibility") }
                TextButton(onClick = onOpenAppInfo) { Text("App info") }
            }
        } else {
            TextButton(onClick = onOpenAccessibility) { Text("Accessibility settings") }
        }
    }
}

@Composable
private fun NotificationAccessSection(on: Boolean, onOpen: () -> Unit, onOpenAppInfo: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Notification access", style = MaterialTheme.typography.titleMedium)
        Text(if (on) "On" else "Off", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Text(
            "Lets Purple read your notifications from all apps (also ones removed in the last day, kept in memory only) and " +
                "see and control what's playing in any media app. Read only when you ask; notifications need an unlocked phone.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (!on) {
            Text(
                "Sideloaded apps: if the switch is greyed out, open App info → ⋮ → “Allow restricted settings” first.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpen) { Text("Allow notification access") }
                TextButton(onClick = onOpenAppInfo) { Text("App info") }
            }
        } else {
            TextButton(onClick = onOpen) { Text("Notification access settings") }
        }
    }
}

@Composable
private fun BackupSection(status: String?, onExport: (String) -> Unit, onImport: (String) -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Backup", style = MaterialTheme.typography.titleMedium)
        Text(
            "An encrypted file with settings, memory and history. API keys and pairings are never included.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text("Backup passphrase") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onExport(passphrase) }, enabled = passphrase.length >= 8) { Text("Export…") }
            TextButton(onClick = { onImport(passphrase) }, enabled = passphrase.isNotEmpty()) { Text("Import…") }
        }
        if (passphrase.isNotEmpty() && passphrase.length < 8) {
            Text("Use at least 8 characters to export.", style = MaterialTheme.typography.bodySmall)
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun HistorySection(retention: String, onRetention: (String) -> Unit, onDeleteAll: () -> Unit) {
    var confirmDelete by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("History", style = MaterialTheme.typography.titleMedium)
        Text("Conversations are kept as text on this phone, then deleted automatically after:", style = MaterialTheme.typography.bodyMedium)
        RETENTION_CHOICES.forEach { (id, label) -> ChoiceRow(label, selected = id == retention) { onRetention(id) } }
        if (confirmDelete) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Delete every conversation?", modifier = Modifier.weight(1f))
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                Button(onClick = { onDeleteAll(); confirmDelete = false }) { Text("Delete all") }
            }
        } else {
            TextButton(onClick = { confirmDelete = true }) { Text("Delete all history…") }
        }
    }
}

@Composable
private fun T3Section(t3: T3Pairing, onPair: (String) -> Unit, onUnpair: () -> Unit) {
    var link by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("T3 Code", style = MaterialTheme.typography.titleMedium)
        when (t3) {
            T3Pairing.NotPaired -> Text("Not paired. Ask about your coding threads by voice once paired.", style = MaterialTheme.typography.bodyMedium)
            T3Pairing.Pairing -> Text("Pairing…", style = MaterialTheme.typography.bodyMedium)
            is T3Pairing.Paired -> {
                Text("Paired with ${t3.server}", style = MaterialTheme.typography.bodyMedium)
                t3.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            }
            is T3Pairing.Failed -> Text(t3.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        if (t3 !is T3Pairing.Paired) {
            OutlinedTextField(
                value = link,
                onValueChange = { link = it.trim() },
                label = { Text("Pairing link") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "On your computer run `t3 pair` (or T3 Code → Settings → Connections → Pair a device) and paste the link here.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = { onPair(link); link = "" }, enabled = link.isNotBlank() && t3 != T3Pairing.Pairing) { Text("Pair with T3 Code") }
        } else {
            TextButton(onClick = onUnpair) { Text("Forget this server") }
            Text(
                "Forgetting only deletes the credential on this phone; revoke the \"Purple\" connection in T3 Code too.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun keyStatus(c: KeyCheck): String? = when (c) {
    KeyCheck.NotChecked -> null
    KeyCheck.Checking -> "Checking…"
    KeyCheck.Valid -> "Key works"
    is KeyCheck.Failed -> c.message
}

@Composable
private fun KeySection(title: String, isSet: Boolean, status: String?, hint: String, onSave: (String) -> Unit, onClear: () -> Unit) {
    var draft by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(if (isSet) "Saved (encrypted on this device)" else "Not set", style = MaterialTheme.typography.bodyMedium)
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it.trim() },
            label = { Text(if (isSet) "Replace key" else "Paste key") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSave(draft); draft = "" }, enabled = draft.isNotBlank()) { Text("Save $title") }
            if (isSet) TextButton(onClick = onClear) { Text("Remove") }
        }
    }
}

@Composable
private fun ModelSection(model: String, models: List<LiveModel>, onModel: (String) -> Unit) {
    var custom by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Live model", style = MaterialTheme.typography.titleMedium)
        val ids = (listOf(model) + models.map { it.id }).distinct()
        ids.forEach { id ->
            val label = models.firstOrNull { it.id == id }?.displayName?.let { "$it ($id)" } ?: id
            ChoiceRow(label, selected = id == model) { onModel(id) }
        }
        if (models.isEmpty()) {
            Text("Save a working Gemini key to list the Live models it can use.", style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(custom, { custom = it.trim() }, label = { Text("Other model id") }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(onClick = { onModel(custom); custom = "" }, enabled = custom.isNotBlank()) { Text("Use") }
        }
    }
}

@Composable
private fun VoiceSection(
    voice: String?,
    voices: List<Voice>,
    loading: Boolean,
    preview: VoicePreview?,
    onVoice: (String?) -> Unit,
    onPreview: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(voices, query) { VoiceSearch.filter(voices, query) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Voice", style = MaterialTheme.typography.titleMedium)
        Text("Current: " + (voice?.let { id -> voices.firstOrNull { it.id == id }?.displayName ?: id } ?: "model default"))
        (preview?.status as? VoicePreview.Status.Failed)?.let {
            Text("Preview failed: ${it.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        when {
            loading -> Text("Loading voices…")
            voices.isEmpty() -> Text("Save a working Gemini key to load voices.", style = MaterialTheme.typography.bodySmall)
            else -> {
                OutlinedTextField(
                    query, { query = it }, label = { Text("Search ${voices.size} voices (name, language, accent…)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
                    item { ChoiceRow("Model default", selected = voice == null) { onVoice(null) } }
                    items(shown, key = { it.id }) { v ->
                        val details = listOfNotNull(v.languageCode?.let { l -> v.regionCode?.let { "$l-$it" } ?: l }, v.gender, v.description).joinToString(" · ")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                ChoiceRow("${v.displayName} — $details", selected = v.id == voice) { onVoice(v.id) }
                            }
                            val status = preview?.takeIf { it.voiceId == v.id }?.status
                            TextButton(onClick = { onPreview(v.id) }, enabled = status != VoicePreview.Status.Loading) {
                                Text(
                                    when (status) {
                                        VoicePreview.Status.Loading -> "Loading…"
                                        VoicePreview.Status.Playing -> "Playing"
                                        else -> "Play"
                                    },
                                    modifier = Modifier.semantics { contentDescription = "Preview ${v.displayName}" },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
    }
}

