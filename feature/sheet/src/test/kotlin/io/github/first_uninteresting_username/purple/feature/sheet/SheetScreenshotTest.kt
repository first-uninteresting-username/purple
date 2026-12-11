package io.github.first_uninteresting_username.purple.feature.sheet

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.first_uninteresting_username.purple.core.live.session.ThinkingLevel
import io.github.first_uninteresting_username.purple.core.live.state.Presence
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * One screenshot per presence state (PLAN.md "Testing"). Images are only written/compared when
 * Roborazzi is enabled (`recordRoborazziDebug` / `verifyRoborazziDebug`); plain `test` still
 * renders every state, which catches crashes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class SheetScreenshotTest {
    @get:Rule val compose = createComposeRule()

    // Neutral green-grey test schemes (all roles set, so no baseline purple leaks in). The app
    // itself uses dynamic colour, which Robolectric can't provide reliably.
    private val light = lightColorScheme(
        primary = Color(0xFF3B6939), onPrimary = Color.White, primaryContainer = Color(0xFFBCF0B4), onPrimaryContainer = Color(0xFF002204),
        secondary = Color(0xFF52634F), onSecondary = Color.White, secondaryContainer = Color(0xFFD5E8CF), onSecondaryContainer = Color(0xFF101F0F),
        tertiary = Color(0xFF38656A), onTertiary = Color.White, tertiaryContainer = Color(0xFFBCEBF0), onTertiaryContainer = Color(0xFF002023),
        background = Color(0xFFF8FAF0), onBackground = Color(0xFF191D17), surface = Color(0xFFF8FAF0), onSurface = Color(0xFF191D17),
        surfaceVariant = Color(0xFFDEE5D8), onSurfaceVariant = Color(0xFF424940), outline = Color(0xFF72796F), outlineVariant = Color(0xFFC2C9BD),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF2F5EA), surfaceContainer = Color(0xFFECEFE4),
        surfaceContainerHigh = Color(0xFFE6E9DF), surfaceContainerHighest = Color(0xFFE1E4D9),
    )
    private val dark = darkColorScheme(
        primary = Color(0xFFA1D39A), onPrimary = Color(0xFF0A390F), primaryContainer = Color(0xFF235024), onPrimaryContainer = Color(0xFFBCF0B4),
        secondary = Color(0xFFB9CCB4), onSecondary = Color(0xFF253423), secondaryContainer = Color(0xFF3B4B39), onSecondaryContainer = Color(0xFFD5E8CF),
        tertiary = Color(0xFFA0CFD4), onTertiary = Color(0xFF00363B), tertiaryContainer = Color(0xFF1F4D52), onTertiaryContainer = Color(0xFFBCEBF0),
        background = Color(0xFF11140F), onBackground = Color(0xFFE1E4D9), surface = Color(0xFF11140F), onSurface = Color(0xFFE1E4D9),
        surfaceVariant = Color(0xFF424940), onSurfaceVariant = Color(0xFFC2C9BD), outline = Color(0xFF8C9388), outlineVariant = Color(0xFF424940),
        surfaceContainerLowest = Color(0xFF0C0F0A), surfaceContainerLow = Color(0xFF191D17), surfaceContainer = Color(0xFF1D211B),
        surfaceContainerHigh = Color(0xFF282B25), surfaceContainerHighest = Color(0xFF32362F),
    )

    private val captions = listOf(
        CaptionLine(1, Speaker.User, "What's the weather in Warsaw tomorrow?"),
        CaptionLine(2, Speaker.Model, "Tomorrow in Warsaw: cloudy, around three degrees, light rain after six."),
    )

    private fun choices(selected: ThinkingLevel?) = listOf(ThinkingLevel.LOW to "Low", ThinkingLevel.MEDIUM to "Medium", ThinkingLevel.HIGH to "High")
        .map { (l, label) -> ThinkingChoice(l, label, selected = l == selected) }

    private fun stateFor(p: Presence) = baseState(p).let { it.copy(thinkingChoices = choices(if (it.thinkingHarder) ThinkingLevel.LOW else null)) }

    private fun baseState(p: Presence) = when (p) {
        Presence.Searching -> SheetUiState(p, captions.take(1), sources = listOf(
            SourceCard("https://a.example", "Warsaw weather forecast", "meteo.pl"),
            SourceCard("https://b.example", "10-day forecast", "yr.no"),
        ))
        Presence.Confirm -> SheetUiState(p, captions, confirmation = "Send “running late” to Ana?")
        Presence.Error -> SheetUiState(p, error = "Purple has no network permission")
        Presence.Reconnecting -> SheetUiState(p, captions, notice = "Reconnecting…")
        Presence.Thinking -> SheetUiState(p, captions.take(1), thinkingHarder = true, thinkingLabel = "Think: low")
        Presence.Acting -> SheetUiState(p, captions, sharingScreen = true)
        else -> SheetUiState(p, captions)
    }

    private fun capture(
        name: String, p: Presence, darkTheme: Boolean = false, reducedMotion: Boolean = false, amplitude: Float = 0f,
        state: SheetUiState = stateFor(p),
    ) {
        compose.setContent {
            MaterialTheme(colorScheme = if (darkTheme) dark else light) {
                Box { AssistantSheet(state, SheetActions(), amplitude = { amplitude }, reducedMotion = reducedMotion) }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png")
    }

    @Test fun connecting() = capture("sheet_connecting", Presence.Connecting)
    @Test fun listening() = capture("sheet_listening", Presence.Listening)
    @Test fun userSpeaking() = capture("sheet_user_speaking", Presence.UserSpeaking, amplitude = 1f)
    @Test fun thinking() = capture("sheet_thinking", Presence.Thinking)
    @Test fun searching() = capture("sheet_searching", Presence.Searching)
    @Test fun speaking() = capture("sheet_speaking", Presence.Speaking, amplitude = 0.5f)
    @Test fun acting() = capture("sheet_acting", Presence.Acting)
    @Test fun confirm() = capture("sheet_confirm", Presence.Confirm)
    @Test fun reconnecting() = capture("sheet_reconnecting", Presence.Reconnecting)
    @Test fun error() = capture("sheet_error", Presence.Error)
    @Test fun listeningDark() = capture("sheet_listening_dark", Presence.Listening, darkTheme = true)
    @Test fun textMode() = capture(
        "sheet_text_mode", Presence.Listening,
        state = SheetUiState(Presence.Listening, captions + CaptionLine(3, Speaker.User, "And on Saturday?"), textMode = true, thinkingChoices = choices(null)),
    )
    @Test fun textModeFormatted() = capture(
        "sheet_text_mode_formatted", Presence.Listening,
        state = SheetUiState(
            Presence.Listening,
            listOf(
                CaptionLine(1, Speaker.User, "Convert 5, 10 and 21 km to miles"),
                CaptionLine(2, Speaker.Model, "Here they are in a table."),
                CaptionLine(3, Speaker.Model, "| km | miles |\n|---|---|\n| 5 | **3.1** |\n| 10 | 6.2 |\n| 21 | 13.0 |\n\nWorked out with `km × 0.621`:\n1. Multiply\n2. Round to one decimal", formatted = true),
            ),
            textMode = true, thinkingChoices = choices(null),
        ),
    )
    @Test fun speakingReducedMotion() = capture("sheet_speaking_reduced_motion", Presence.Speaking, reducedMotion = true)
}
