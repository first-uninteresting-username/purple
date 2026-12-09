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

    // Neutral test scheme: the app uses dynamic colour, which Robolectric can't provide reliably.
    private val light = lightColorScheme(
        primary = Color(0xFF3B6939), secondary = Color(0xFF52634F), tertiary = Color(0xFF38656A),
        surfaceContainerLow = Color(0xFFF3F4EC), outline = Color(0xFF73796F),
    )
    private val dark = darkColorScheme(
        primary = Color(0xFFA1D39A), secondary = Color(0xFFB9CCB4), tertiary = Color(0xFFA0CFD4),
        surfaceContainerLow = Color(0xFF1A1C18), outline = Color(0xFF8D9387),
    )

    private val captions = listOf(
        CaptionLine(1, Speaker.User, "What's the weather in Warsaw tomorrow?"),
        CaptionLine(2, Speaker.Model, "Tomorrow in Warsaw: cloudy, around three degrees, light rain after six."),
    )

    private fun stateFor(p: Presence) = when (p) {
        Presence.Searching -> SheetUiState(p, captions.take(1), sources = listOf(
            SourceCard("https://a.example", "Warsaw weather forecast", "meteo.pl"),
            SourceCard("https://b.example", "10-day forecast", "yr.no"),
        ))
        Presence.Confirm -> SheetUiState(p, captions, confirmation = "Send “running late” to Ana?")
        Presence.Error -> SheetUiState(p, error = "Purple has no network permission")
        Presence.Reconnecting -> SheetUiState(p, captions, notice = "Reconnecting…")
        Presence.Thinking -> SheetUiState(p, captions.take(1), thinkingHarder = true)
        Presence.Acting -> SheetUiState(p, captions, sharingScreen = true)
        else -> SheetUiState(p, captions)
    }

    private fun capture(name: String, p: Presence, darkTheme: Boolean = false, reducedMotion: Boolean = false, amplitude: Float = 0f) {
        compose.setContent {
            MaterialTheme(colorScheme = if (darkTheme) dark else light) {
                Box { AssistantSheet(stateFor(p), SheetActions(), amplitude = { amplitude }, reducedMotion = reducedMotion) }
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
    @Test fun speakingReducedMotion() = capture("sheet_speaking_reduced_motion", Presence.Speaking, reducedMotion = true)
}
