package io.github.first_uninteresting_username.purple

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.github.first_uninteresting_username.purple.feature.history.HistoryScreen
import io.github.first_uninteresting_username.purple.feature.onboarding.Checklist
import io.github.first_uninteresting_username.purple.feature.onboarding.OnboardingActions
import io.github.first_uninteresting_username.purple.feature.onboarding.OnboardingScreen
import io.github.first_uninteresting_username.purple.feature.onboarding.OnboardingUiState
import kotlinx.coroutines.launch
import io.github.first_uninteresting_username.purple.feature.settings.SettingsScreen
import io.github.first_uninteresting_username.purple.history.HistoryHolder
import io.github.first_uninteresting_username.purple.assistant.SessionOverlay
import io.github.first_uninteresting_username.purple.assistant.openUrl
import io.github.first_uninteresting_username.purple.ui.PurpleTheme

/**
 * Launcher entry: a minimal status screen (mic permission, default assistant, Talk) until
 * history and onboarding land. "Talk" runs the same session as the assistant gesture, in-app.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as PurpleApp).container
        setContent {
            PurpleTheme {
                Surface(Modifier.fillMaxSize()) {
                    var talking by remember { mutableStateOf(false) }
                    var showSettings by rememberSaveable { mutableStateOf(false) }
                    var showHistory by rememberSaveable { mutableStateOf(false) }
                    val appSettings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
                    var showSetup by rememberSaveable { mutableStateOf(false) }
                    var showDebug by rememberSaveable { mutableStateOf(false) }
                    val needsSetup = appSettings?.onboardingDone == false
                    if (showDebug) {
                        val entries by container.debugLog.entries.collectAsStateWithLifecycle()
                        val fmt = remember { java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(java.time.ZoneId.systemDefault()) }
                        BackHandler { showDebug = false }
                        io.github.first_uninteresting_username.purple.feature.settings.DebugScreen(
                            entries.map { "${fmt.format(java.time.Instant.ofEpochMilli(it.atMs))} ${it.kind}: ${it.text}" },
                            onClear = container.debugLog::clear, onBack = { showDebug = false }, modifier = Modifier.safeDrawingPadding(),
                        )
                    } else if ((needsSetup || showSetup) && !showSettings && !showHistory) {
                        Onboarding(onDone = {
                            showSetup = false
                            lifecycleScope.launch { container.settings.update { it.copy(onboardingDone = true) } }
                        })
                    } else if (showHistory) {
                        val history = remember { HistoryHolder(lifecycleScope, container.database.conversations(), container.costTracker) }
                        val state by history.state.collectAsStateWithLifecycle()
                        val actions = remember {
                            history.actions(
                                onBack = { showHistory = false },
                                onOpenSource = { openUrl(this, it) },
                                onContinue = { id -> container.host.controller.start(continueConversation = id); talking = true },
                            )
                        }
                        BackHandler(enabled = state.selected == null) { showHistory = false }
                        HistoryScreen(state, actions, Modifier.safeDrawingPadding())
                    } else if (showSettings) {
                        val settings = remember { container.newSettingsHolder(lifecycleScope).also { it.refreshCatalog(); it.checkExaKey(); it.refreshT3(); it.refreshCost() } }
                        var backupPass by remember { mutableStateOf("") }
                        val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
                            uri?.let { settings.exportTo(it, backupPass) }
                        }
                        val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                            uri?.let { settings.importFrom(it, backupPass) }
                        }
                        settings.pickExportFile = { pass -> backupPass = pass; exportFile.launch("purple-backup-${java.time.LocalDate.now()}.purple") }
                        settings.pickImportFile = { pass -> backupPass = pass; importFile.launch(arrayOf("*/*")) }
                        val state by settings.state.collectAsStateWithLifecycle()
                        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { settings.refreshPhoneControl() }
                        BackHandler { showSettings = false }
                        SettingsScreen(
                            state,
                            settings.actions.copy(
                                onBack = { showSettings = false },
                                onOpenDebug = { showDebug = true },
                                onOpenAccessibilitySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                onOpenNotificationAccess = ::openNotificationAccess,
                                onOpenAppInfo = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) },
                            ),
                            Modifier.safeDrawingPadding(),
                        )
                    } else {
                        HomeScreen(
                            onTalk = { container.host.controller.start(); talking = true },
                            onSettings = { showSettings = true },
                            onHistory = { showHistory = true },
                            onSetup = { showSetup = true },
                        )
                    }
                    if (talking) {
                        SessionOverlay(container.host.controller, onDismiss = { talking = false }, onOpenUrl = { openUrl(this, it) })
                    }
                }
            }
        }
    }

    /** Purple's page in Notification access (falls back to the list). */
    private fun openNotificationAccess() {
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            io.github.first_uninteresting_username.purple.assistant.PurpleNotificationListener.component(this).flattenToString(),
        )
        runCatching { startActivity(detail) }.onFailure { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
    }

    @Composable
    private fun Onboarding(onDone: () -> Unit) {
        val container = (application as PurpleApp).container
        val settings = remember { container.newSettingsHolder(lifecycleScope).also { it.refreshCatalog(); it.checkExaKey() } }
        val st by settings.state.collectAsStateWithLifecycle()
        val app by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
        var refresh by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++; settings.refreshPhoneControl() }
        var gestureConfirmed by rememberSaveable { mutableStateOf(false) }
        val mic = remember(refresh) { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
        val assistant = remember(refresh) { getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
        fun status(c: io.github.first_uninteresting_username.purple.feature.settings.KeyCheck) = when (c) {
            io.github.first_uninteresting_username.purple.feature.settings.KeyCheck.NotChecked -> null
            io.github.first_uninteresting_username.purple.feature.settings.KeyCheck.Checking -> "Checking…"
            io.github.first_uninteresting_username.purple.feature.settings.KeyCheck.Valid -> "Key works"
            is io.github.first_uninteresting_username.purple.feature.settings.KeyCheck.Failed -> c.message
        }
        val facts = Checklist.Facts(
            geminiOk = st.geminiCheck == io.github.first_uninteresting_username.purple.feature.settings.KeyCheck.Valid, geminiStatus = status(st.geminiCheck),
            exaOk = st.exaCheck == io.github.first_uninteresting_username.purple.feature.settings.KeyCheck.Valid, exaStatus = status(st.exaCheck),
            mic = mic, assistant = assistant, gestureConfirmed = gestureConfirmed, phoneControl = st.phoneControlOn, cap = app?.monthlyCapUsd,
            notificationAccess = st.notificationAccessOn,
        )
        OnboardingScreen(
            OnboardingUiState(Checklist.steps(facts)),
            OnboardingActions(
                onSaveGeminiKey = settings.actions.onSaveGeminiKey,
                onSaveExaKey = settings.actions.onSaveExaKey,
                onOpenUrl = { openUrl(this, it) },
                onRequestMic = { permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) },
                onChooseAssistant = { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) },
                onGestureDone = { gestureConfirmed = true },
                onOpenSystemSettings = { startActivity(Intent(Settings.ACTION_SETTINGS)) },
                onOpenAppInfo = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) },
                onOpenAccessibility = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                onOpenNotificationAccess = ::openNotificationAccess,
                onSetCap = { cap -> lifecycleScope.launch { container.settings.update { it.copy(monthlyCapUsd = cap) } } },
                onFinish = onDone,
            ),
            Modifier.safeDrawingPadding(),
        )
    }

    @Composable
    private fun HomeScreen(onTalk: () -> Unit, onSettings: () -> Unit, onHistory: () -> Unit, onSetup: () -> Unit) {
        // Re-read permission / role state whenever the screen comes back.
        var refresh by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
        val micGranted = remember(refresh) { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
        val isAssistant = remember(refresh) { getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }

        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Purple", style = MaterialTheme.typography.displaySmall)
                Text(
                    "Microphone: " + if (micGranted) "allowed" else "not allowed",
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (!micGranted) {
                    FilledTonalButton(onClick = {
                        permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
                    }) { Text("Allow microphone and notifications") }
                }
                Text(
                    "Default assistant: " + if (isAssistant) "Purple" else "not Purple",
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (!isAssistant) {
                    // ROLE_ASSISTANT is not requestable by apps; the user picks it in Settings.
                    FilledTonalButton(onClick = { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }) {
                        Text("Choose default assistant")
                    }
                }
                Button(onClick = onTalk, enabled = micGranted) { Text("Talk") }
                FilledTonalButton(onClick = onHistory) { Text("History") }
                FilledTonalButton(onClick = onSetup) { Text("Setup checklist") }
                FilledTonalButton(onClick = onSettings) { Text("Settings: keys, model, voice") }
            }
        }
    }
}
