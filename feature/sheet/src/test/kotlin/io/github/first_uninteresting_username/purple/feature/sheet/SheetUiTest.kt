package io.github.first_uninteresting_username.purple.feature.sheet

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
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
        onThinkHarder = { events += "think:$it" },
        onEnd = { events += "end" },
        onConfirm = { events += "confirm" },
        onConfirmForSession = { events += "confirmSession" },
        onDecline = { events += "decline" },
        onRetry = { events += "retry" },
        onOpenSource = { events += "open:$it" },
        onTapShape = { events += "tap" },
        onDismissCard = { events += "dismissCard" },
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
        assertThat(events).containsExactly("mute:false", "camera:true", "share:true", "think:true", "end").inOrder()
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

    @Test fun `only the last three caption lines are shown`() {
        show(SheetUiState(Presence.Speaking, captions = (1..5).map { CaptionLine(it.toLong(), Speaker.Model, "line $it") }))
        compose.onNodeWithText("line 5").assertIsDisplayed()
        compose.onNodeWithText("line 3").assertIsDisplayed()
        compose.onNodeWithText("line 2").assertDoesNotExist()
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
