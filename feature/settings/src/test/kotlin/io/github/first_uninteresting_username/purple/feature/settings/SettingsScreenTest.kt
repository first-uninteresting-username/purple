package io.github.first_uninteresting_username.purple.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.live.catalog.LiveModel
import io.github.first_uninteresting_username.purple.core.live.catalog.Voice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()
    private val events = mutableListOf<String>()
    private val actions = SettingsActions(
        onSaveGeminiKey = { events += "gemini:$it" },
        onSaveExaKey = { events += "exa:$it" },
        onModel = { events += "model:$it" },
        onVoice = { events += "voice:$it" },
        onPreviewVoice = { events += "preview:$it" },
        onPairT3 = { events += "pair:$it" },
        onUnpairT3 = { events += "unpair" },
        onRetention = { events += "retention:$it" },
        onDeleteAllHistory = { events += "deleteAll" },
        onDeleteMemory = { events += "forget:$it" },
        onExport = { events += "export:$it" },
        onImport = { events += "import:$it" },
        onAddMcpServer = { n, u, a -> events += "mcp:$n:$u:$a" },
        onMcpToolAllowed = { id, t, on -> events += "allow:$id:$t:$on" },
        onPrefs = { events += "prefs:${it.silenceTimeoutSec}:${it.confirmations}:${it.locationOnLockScreen}" },
        onToolEnabled = { n, on -> events += "tool:$n:$on" },
        onSystemPrompt = { events += "prompt:${it?.take(12)}" },
    )

    private fun show(state: SettingsUiState) = compose.setContent {
        MaterialTheme(colorScheme = lightColorScheme()) { SettingsScreen(state, actions) }
    }

    @Test fun `saving a key passes the trimmed text`() {
        show(SettingsUiState())
        compose.onNodeWithText("Save Gemini API key").assertExists()
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("  AIza123 ")
        compose.onNodeWithText("Save Gemini API key").performClick()
        assertThat(events).containsExactly("gemini:AIza123")
    }

    @Test fun `key status is shown`() {
        show(SettingsUiState(geminiKeySet = true, geminiCheck = KeyCheck.Failed("Gemini rejected this key")))
        compose.onNodeWithText("Gemini rejected this key").assertExists()
    }

    @Test fun `picking a listed model`() {
        show(SettingsUiState(models = listOf(LiveModel("gemini-4-live", "Gemini 4 Live"), LiveModel("gemini-4-live-lite", null))))
        compose.onNodeWithText("gemini-4-live-lite").performScrollTo().performClick()
        assertThat(events).containsExactly("model:gemini-4-live-lite")
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `picking a voice`() {
        show(SettingsUiState(voices = listOf(Voice("kore", "Kore", "en", "US", null, "female", "Firm"))))
        compose.onNodeWithText("Kore — en-US · female · Firm").performClick()
        assertThat(events).containsExactly("voice:kore")
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `previewing a voice does not select it`() {
        show(SettingsUiState(voices = listOf(Voice("kore", "Kore", "en", "US", null, "female", "Firm"))))
        compose.onNodeWithContentDescription("Preview Kore").performClick()
        assertThat(events).containsExactly("preview:kore")
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `preview loading and failure are shown`() {
        val kore = Voice("kore", "Kore", "en", "US", null, "female", "Firm")
        show(SettingsUiState(voices = listOf(kore), preview = VoicePreview("kore", VoicePreview.Status.Loading)))
        compose.onNodeWithText("Loading…").assertExists()
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `preview failure is shown`() {
        val kore = Voice("kore", "Kore", "en", "US", null, "female", "Firm")
        show(SettingsUiState(voices = listOf(kore), preview = VoicePreview("kore", VoicePreview.Status.Failed("timed out"))))
        compose.onNodeWithText("Preview failed: timed out").assertExists()
    }

    @Test fun `exa key status is shown`() {
        show(SettingsUiState(exaKeySet = true, exaCheck = KeyCheck.Failed("Exa rejected this key.")))
        compose.onNodeWithText("Exa rejected this key.").assertExists()
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `pasting a pairing link pairs`() {
        show(SettingsUiState())
        compose.onNodeWithText("Pairing link").performTextInput(" https://t3.example.net/pair#token=X ")
        compose.onNodeWithText("Pair with T3 Code").performClick()
        assertThat(events).containsExactly("pair:https://t3.example.net/pair#token=X")
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `paired server shows its status and can be forgotten`() {
        show(SettingsUiState(t3 = T3Pairing.Paired("nisha", "Connected · 4 projects")))
        compose.onNodeWithText("Paired with nisha").assertExists()
        compose.onNodeWithText("Connected · 4 projects").assertExists()
        compose.onNodeWithText("Forget this server").performClick()
        assertThat(events).containsExactly("unpair")
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `retention choice and delete all asks first`() {
        show(SettingsUiState())
        compose.onNodeWithText("30 days").performScrollTo().performClick()
        compose.onNodeWithText("Delete all history…").performScrollTo().performClick()
        assertThat(events).containsExactly("retention:Days30")
        compose.onNodeWithText("Delete all").performScrollTo().performClick()
        assertThat(events).containsExactly("retention:Days30", "deleteAll").inOrder()
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `memories can be forgotten`() {
        show(SettingsUiState(memories = listOf(4L to "Prefers metric units")))
        compose.onNodeWithContentDescription("Forget Prefers metric units").performScrollTo().performClick()
        assertThat(events).containsExactly("forget:4")
    }

    @Config(qualifiers = "w411dp-h2400dp")
    @Test fun `export needs an 8 character passphrase`() {
        show(SettingsUiState(backupStatus = "Exported 3 conversations"))
        compose.onNodeWithText("Backup passphrase").performScrollTo().performTextInput("short")
        compose.onNodeWithText("Export…").performScrollTo().performClick()
        assertThat(events).isEmpty()
        compose.onNodeWithText("Backup passphrase").performTextInput("-but-longer")
        compose.onNodeWithText("Export…").performClick()
        assertThat(events).containsExactly("export:short-but-longer")
        compose.onNodeWithText("Exported 3 conversations").assertExists()
    }

    @Config(qualifiers = "w411dp-h3000dp")
    @Test fun `add an MCP server and edit its allowlist`() {
        show(SettingsUiState(mcpServers = listOf(McpServerUi("s1", "GitHub", "https://gh/mcp", true, tools = listOf("get_issue" to true, "delete_repo" to false)))))
        compose.onNodeWithText("delete_repo").assertExists()
        compose.onNodeWithText("Server name").performScrollTo().performTextInput("Home")
        compose.onNodeWithText("Server URL (https://…/mcp)").performScrollTo().performTextInput("https://home/mcp")
        compose.onNodeWithText("Add MCP server").performScrollTo().performClick()
        assertThat(events).containsExactly("mcp:Home:https://home/mcp:")
    }

    @Config(qualifiers = "w411dp-h4000dp")
    @Test fun `general prefs and tool toggles`() {
        show(SettingsUiState(tools = listOf("set_timer" to true)))
        compose.onNodeWithText("Never").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Ask before sending, calling, deleting, paying").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Location on the lock screen").performScrollTo().performClick()
        compose.onNodeWithContentDescription("set_timer").performScrollTo().performClick()
        assertThat(events).containsExactly("prefs:null:true:false", "prefs:10:false:false", "prefs:10:true:true", "tool:set_timer:false").inOrder()
    }

    @Test fun `advanced system prompt can be edited and reset to the default`() {
        show(SettingsUiState(systemPrompt = "You are Bob."))
        compose.onNodeWithText("Show").performScrollTo().performClick()
        compose.onNodeWithText("System prompt (edited)").performScrollTo().assertExists()
        compose.onNodeWithText("{memories}", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("You are Bob.").performScrollTo().performTextReplacement("You are Al.")
        compose.onNodeWithText("Save prompt").performScrollTo().performClick()
        compose.onNodeWithText("Reset to default").performScrollTo().performClick()
        assertThat(events).containsExactly("prompt:You are Al.", "prompt:null").inOrder()
    }
}
