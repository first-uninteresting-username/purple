package io.github.first_uninteresting_username.purple.feature.history

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryScreenTest {
    @get:Rule val compose = createComposeRule()
    private val events = mutableListOf<String>()
    private val actions = HistoryActions(
        onQuery = { events += "q:$it" }, onSelect = { events += "select:$it" }, onCloseDetail = { events += "close" },
        onDelete = { events += "delete:$it" }, onOpenSource = { events += "open:$it" }, onContinue = { events += "continue:$it" },
    )
    private val items = listOf(HistoryItem(1, "Weather in Warsaw", "Today 10:02"), HistoryItem(2, "Pasta recipe", "Yesterday"))
    private val detail = HistoryDetail(
        1, "Weather in Warsaw", "Today 10:02",
        listOf(HistoryLine(true, "What's the weather?"), HistoryLine(false, "Cloudy, three degrees.")),
        listOf(HistorySource("https://weather.example/waw", "Warsaw forecast")), "Gemini \$0.004 · Exa \$0.004", "1 tool call",
    )

    private fun show(state: HistoryUiState) = compose.setContent { MaterialTheme(colorScheme = lightColorScheme()) { HistoryScreen(state, actions) } }

    @Test fun `list selects a conversation and search types queries`() {
        show(HistoryUiState(items = items))
        compose.onNodeWithText("Pasta recipe").performClick()
        compose.onNodeWithText("Search conversations").performTextInput("eiffel")
        assertThat(events).containsExactly("select:2", "q:eiffel").inOrder()
    }

    @Test fun `phone width shows only the detail with back, sources and cost`() {
        show(HistoryUiState(items = items, selected = detail))
        compose.onNodeWithText("Pasta recipe").assertDoesNotExist()
        compose.onNodeWithText("Cloudy, three degrees.").assertExists()
        compose.onNodeWithText("Today 10:02 · Gemini \$0.004 · Exa \$0.004 · 1 tool call").assertExists()
        compose.onNodeWithText("Warsaw forecast").performClick()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Continue").performClick()
        assertThat(events).containsExactly("open:https://weather.example/waw", "close", "delete:1", "continue:1").inOrder()
    }

    @Config(qualifiers = "w1000dp-h800dp")
    @Test fun `expanded width shows list and detail side by side`() {
        show(HistoryUiState(items = items, selected = detail))
        compose.onNodeWithText("Pasta recipe").assertExists()
        compose.onNodeWithText("Cloudy, three degrees.").assertExists()
    }

    @Test fun `empty and no-match states`() {
        show(HistoryUiState(query = "zzz"))
        compose.onNodeWithText("Nothing matches “zzz”.").assertExists()
    }
}
