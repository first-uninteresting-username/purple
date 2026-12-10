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
                    if (showHistory) {
                        val history = remember { HistoryHolder(lifecycleScope, container.database.conversations(), container.costTracker) }
                        val state by history.state.collectAsStateWithLifecycle()
                        val actions = remember { history.actions(onBack = { showHistory = false }, onOpenSource = { openUrl(this, it) }) }
                        BackHandler(enabled = state.selected == null) { showHistory = false }
                        HistoryScreen(state, actions, Modifier.safeDrawingPadding())
                    } else if (showSettings) {
                        val settings = remember { container.newSettingsHolder(lifecycleScope).also { it.refreshCatalog(); it.checkExaKey(); it.refreshT3() } }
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
                                onOpenAccessibilitySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                onOpenAppInfo = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) },
                            ),
                            Modifier.safeDrawingPadding(),
                        )
                    } else {
                        HomeScreen(
                            onTalk = { container.host.controller.start(); talking = true },
                            onSettings = { showSettings = true },
                            onHistory = { showHistory = true },
                        )
                    }
                    if (talking) {
                        SessionOverlay(container.host.controller, onDismiss = { talking = false }, onOpenUrl = { openUrl(this, it) })
                    }
                }
            }
        }
    }

    @Composable
    private fun HomeScreen(onTalk: () -> Unit, onSettings: () -> Unit, onHistory: () -> Unit) {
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
                FilledTonalButton(onClick = onSettings) { Text("Settings: keys, model, voice") }
            }
        }
    }
}
