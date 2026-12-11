package io.github.first_uninteresting_username.purple.feature.sheet

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.live.session.ThinkingLevel
import io.github.first_uninteresting_username.purple.core.live.state.Presence
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SheetUiTest {
    @get:Rule val compose = createComposeRule()

    private val events = mutableListOf<String>()
    private val actions = SheetActions(
        onMute = { events += "mute:$it" },
        onCamera = { events += "camera:$it" },
        onShareScreen = { events += "share:$it" },
        onThinkHarder = { events += "think" },
        onThinkingLevel = { events += "level:$it" },
        onEnd = { events += "end" },
        onConfirm = { events += "confirm" },
        onConfirmForSession = { events += "confirmSession" },
        onDecline = { events += "decline" },
        onRetry = { events += "retry" },
        onOpenSource = { events += "open:$it" },
        onTapShape = { events += "tap" },
        onDismissCard = { events += "dismissCard" },
        onTextMode = { events += "text:$it" },
        onSendText = { events += "send:$it" },
    )

    private fun show(state: SheetUiState) = compose.setContent {
        MaterialTheme(colorScheme = lightColorScheme()) { AssistantSheet(state, actions, amplitude = { 0f }, reducedMotion = false) }
    }

    @Test fun `toolbar buttons report toggles and end`() {
        show(SheetUiState(Presence.Listening, muted = true))
        compose.onNodeWithContentDescription("Unmute").performClick()
        compose.onNodeWithContentDescription("Camera").performClick()
        compose.onNodeWithContentDescription("Share screen").performClick()
        compose.onNodeWithContentDescription("Think harder").performClick()
        compose.onNodeWithContentDescription("End").performClick()
        assertThat(events).containsExactly("mute:false", "camera:true", "share:true", "think", "end").inOrder()
    }

    @Test fun `thinking menu picks a level directly`() {
        show(SheetUiState(
            Presence.Listening,
            thinkingChoices = listOf(
                ThinkingChoice(ThinkingLevel.LOW, "Low", selected = false),
                ThinkingChoice(ThinkingLevel.MEDIUM, "Medium", selected = true),
                ThinkingChoice(ThinkingLevel.HIGH, "High", selected = false),
            ),
        ))
        compose.onNodeWithContentDescription("Choose thinking level").performClick()
        compose.onNodeWithText("High").performClick()
        assertThat(events).containsExactly("level:HIGH")
    }

    @Test fun `text mode hides the mic, shows the input and sends typed text`() {
        show(SheetUiState(Presence.Listening, textMode = true, captions = listOf(CaptionLine(1, Speaker.Model, "A long reply that is shown in full."))))
        compose.onNodeWithText("A long reply that is shown in full.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Mute").assertDoesNotExist()
        compose.onNodeWithText("Message Purple").performTextInput("Hello")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithContentDescription("Talk").performClick()
        assertThat(events).containsExactly("send:Hello", "text:false").inOrder()
    }

    @Test fun `a formatted card renders its markdown, not the symbols`() {
        show(SheetUiState(Presence.Listening, textMode = true, captions = listOf(
            CaptionLine(1, Speaker.Model, "## Steps\n1. **Preheat** the oven\n- `code`", formatted = true),
        )))
        compose.onNodeWithText("Steps").assertIsDisplayed()
        compose.onNodeWithText("Preheat the oven").assertIsDisplayed()
        compose.onNodeWithText("1.").assertIsDisplayed()
        compose.onNodeWithText("code").assertIsDisplayed()
        compose.onNodeWithText("## Steps", substring = true).assertDoesNotExist()
    }

    @Test fun `type toggle turns text mode on`() {
        show(SheetUiState(Presence.Listening))
        compose.onNodeWithContentDescription("Type").performClick()
        assertThat(events).containsExactly("text:true")
    }

    @Test fun `confirm chip offers confirm, cancel and don't ask again`() {
        show(SheetUiState(Presence.Confirm, confirmation = "Send message to Ana?"))
        compose.onNodeWithText("Send message to Ana?").assertIsDisplayed()
        compose.onNodeWithText("Confirm").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Don't ask again").performClick()
        assertThat(events).containsExactly("confirm", "decline", "confirmSession").inOrder()
    }

    @Test fun `error shows the reason and retry`() {
        show(SheetUiState(Presence.Error, error = "Purple has no network permission"))
        compose.onNodeWithText("Purple has no network permission").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        assertThat(events).containsExactly("retry")
    }

    @Test fun `voice captions start at the newest line and scroll back to earlier ones`() {
        show(SheetUiState(Presence.Speaking, captions = (1..12).map { CaptionLine(it.toLong(), Speaker.Model, "line $it") }))
        compose.onNodeWithText("line 12").assertIsDisplayed()
        compose.onNodeWithText("line 1").assertIsNotDisplayed()
        repeat(4) { compose.onNodeWithTag("captions").performTouchInput { swipeDown() } }
        compose.onNodeWithText("line 1").assertIsDisplayed()
        compose.onNodeWithText("line 12").assertIsNotDisplayed()
    }

    @Test fun `source card opens its url and the shape interrupts`() {
        show(SheetUiState(Presence.Searching, sources = listOf(SourceCard("https://bbc.co.uk/x", "Storm news", "bbc.co.uk"))))
        compose.onNodeWithText("Storm news").performClick()
        compose.onNodeWithContentDescription("Searching").performClick()
        assertThat(events).containsExactly("open:https://bbc.co.uk/x", "tap").inOrder()
    }

    @Test fun `reply card shows the full text and can be closed`() {
        show(SheetUiState(Presence.Speaking, card = TextCard("Fix the login bug", "Fixed: the token was expired.")))
        compose.onNodeWithText("Fixed: the token was expired.").assertExists()
        compose.onNodeWithText("Close").performClick()
        assertThat(events).containsExactly("dismissCard")
    }
}
