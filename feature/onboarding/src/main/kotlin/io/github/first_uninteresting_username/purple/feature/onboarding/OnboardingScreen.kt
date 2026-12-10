package io.github.first_uninteresting_username.purple.feature.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

enum class StepId { GeminiKey, ExaKey, Microphone, DefaultAssistant, Gesture, RestrictedSettings, PhoneControl, NotificationAccess, CostCap }

/** One checklist row (PLAN.md "Onboarding"). [status] e.g. "Key works", "Checking…", an error. */
data class Step(val id: StepId, val done: Boolean, val optional: Boolean, val status: String? = null)

data class OnboardingUiState(val steps: List<Step>) {
    val requiredDone get() = steps.filter { !it.optional }.all { it.done }
}

data class OnboardingActions(
    val onSaveGeminiKey: (String) -> Unit = {},
    val onSaveExaKey: (String) -> Unit = {},
    val onOpenUrl: (String) -> Unit = {},
    val onRequestMic: () -> Unit = {},
    val onChooseAssistant: () -> Unit = {},
    val onGestureDone: () -> Unit = {},
    val onOpenSystemSettings: () -> Unit = {},
    val onOpenAppInfo: () -> Unit = {},
    val onOpenAccessibility: () -> Unit = {},
    val onOpenNotificationAccess: () -> Unit = {},
    val onSetCap: (Double?) -> Unit = {},
    val onFinish: () -> Unit = {},
)

/** Guided first-run checklist; optional steps can be skipped and every step reopened from the home screen. */
@Composable
fun OnboardingScreen(state: OnboardingUiState, actions: OnboardingActions, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Set up Purple", style = MaterialTheme.typography.headlineMedium)
        Text("Bring your own keys; they stay encrypted on this phone.", style = MaterialTheme.typography.bodyMedium)
        state.steps.forEach { StepCard(it, actions) }
        Button(onClick = actions.onFinish, enabled = state.requiredDone, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.requiredDone) "Done" else "Add a working Gemini key and allow the microphone to finish")
        }
    }
}

@Composable
private fun StepCard(step: Step, actions: OnboardingActions) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (step.done) "✓" else "•", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 8.dp))
                Text(title(step.id), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (step.optional) Text("optional", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            step.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            if (!step.done || step.id in setOf(StepId.GeminiKey, StepId.ExaKey, StepId.CostCap)) Body(step, actions)
        }
    }
}

@Composable
private fun Body(step: Step, a: OnboardingActions) {
    when (step.id) {
        StepId.GeminiKey -> KeyField("Gemini API key", "From Google AI Studio, on a billing-enabled project.", a.onSaveGeminiKey) {
            TextButton(onClick = { a.onOpenUrl("https://aistudio.google.com/apikey") }) { Text("Get a key") }
        }
        StepId.ExaKey -> KeyField("Exa API key", "For web search. Without it Purple can't search.", a.onSaveExaKey) {
            TextButton(onClick = { a.onOpenUrl("https://dashboard.exa.ai/api-keys") }) { Text("Get a key") }
        }
        StepId.Microphone -> Button(onClick = a.onRequestMic) { Text("Allow microphone and notifications") }
        StepId.DefaultAssistant -> {
            Text("Digital assistant app → Purple.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = a.onChooseAssistant) { Text("Choose default assistant") }
        }
        StepId.Gesture -> {
            Text(
                "With gesture navigation: Settings → System → Gestures → swipe to invoke the assistant (swipe up diagonally from " +
                    "a bottom corner). With 3-button navigation: long-press Home. Long-press power can open it too.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = a.onOpenSystemSettings) { Text("Open Settings") }
                TextButton(onClick = a.onGestureDone) { Text("It's on") }
            }
        }
        StepId.RestrictedSettings -> {
            Text(
                "Sideloaded apps need this before phone control or notification access can be switched on: App info → ⋮ → Allow restricted settings.",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = a.onOpenAppInfo) { Text("Open App info") }
        }
        StepId.PhoneControl -> {
            Text("Lets Purple tap and type in other apps when you ask; side effects always ask first.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = a.onOpenAccessibility) { Text("Open Accessibility") }
        }
        StepId.NotificationAccess -> {
            Text(
                "Lets Purple read your notifications from all apps and see and control what's playing, only when you ask it to.",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = a.onOpenNotificationAccess) { Text("Open Notification access") }
        }
        StepId.CostCap -> {
            var cap by remember { mutableStateOf("") }
            Text("Purple warns at 80% and 100% of this monthly amount (Gemini + Exa) and keeps working.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    cap, { cap = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("USD per month") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { a.onSetCap(cap.toDoubleOrNull()?.takeIf { it > 0 }) }) { Text("Set") }
            }
        }
    }
}

@Composable
private fun KeyField(label: String, hint: String, onSave: (String) -> Unit, extra: @Composable () -> Unit) {
    var draft by remember { mutableStateOf("") }
    OutlinedTextField(
        draft, { draft = it.trim() }, label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onSave(draft); draft = "" }, enabled = draft.isNotBlank()) { Text("Save") }
        extra()
    }
}

fun title(id: StepId) = when (id) {
    StepId.GeminiKey -> "Gemini API key"
    StepId.ExaKey -> "Exa API key"
    StepId.Microphone -> "Microphone"
    StepId.DefaultAssistant -> "Default assistant"
    StepId.Gesture -> "Assistant gesture"
    StepId.RestrictedSettings -> "Allow restricted settings"
    StepId.PhoneControl -> "Phone control"
    StepId.NotificationAccess -> "Notification access"
    StepId.CostCap -> "Monthly cost cap"
}

/** The checklist in order from the current device state. */
object Checklist {
    data class Facts(
        val geminiOk: Boolean, val geminiStatus: String?, val exaOk: Boolean, val exaStatus: String?,
        val mic: Boolean, val assistant: Boolean, val gestureConfirmed: Boolean, val phoneControl: Boolean, val cap: Double?,
        val notificationAccess: Boolean = false,
    )

    fun steps(f: Facts) = listOf(
        Step(StepId.GeminiKey, f.geminiOk, optional = false, status = f.geminiStatus),
        Step(StepId.ExaKey, f.exaOk, optional = true, status = f.exaStatus),
        Step(StepId.Microphone, f.mic, optional = false),
        Step(StepId.DefaultAssistant, f.assistant, optional = true),
        Step(StepId.Gesture, f.gestureConfirmed, optional = true),
        Step(StepId.RestrictedSettings, f.phoneControl || f.notificationAccess, optional = true),
        Step(StepId.PhoneControl, f.phoneControl, optional = true),
        Step(StepId.NotificationAccess, f.notificationAccess, optional = true),
        Step(StepId.CostCap, f.cap != null, optional = true, status = f.cap?.let { "Cap: \$" + "%.2f".format(java.util.Locale.ROOT, it) }),
    )
}
