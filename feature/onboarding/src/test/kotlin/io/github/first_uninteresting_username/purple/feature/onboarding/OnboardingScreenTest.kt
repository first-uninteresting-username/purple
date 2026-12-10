package io.github.first_uninteresting_username.purple.feature.onboarding

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h3000dp")
class OnboardingScreenTest {
    @get:Rule val compose = createComposeRule()
    private val events = mutableListOf<String>()
    private val actions = OnboardingActions(onSaveGeminiKey = { events += "gemini:$it" }, onFinish = { events += "finish" }, onSetCap = { events += "cap:$it" })
    private fun facts(gemini: Boolean, mic: Boolean) = Checklist.Facts(gemini, null, false, null, mic, false, false, false, null)
    private fun show(f: Checklist.Facts) = compose.setContent { MaterialTheme(colorScheme = lightColorScheme()) { OnboardingScreen(OnboardingUiState(Checklist.steps(f)), actions) } }

    @Test fun `required steps gate finishing, optional ones don't`() {
        assertThat(OnboardingUiState(Checklist.steps(facts(true, true))).requiredDone).isTrue()
        assertThat(OnboardingUiState(Checklist.steps(facts(true, false))).requiredDone).isFalse()
        show(facts(false, true))
        compose.onNodeWithText("Add a working Gemini key and allow the microphone to finish").performScrollTo().assertIsNotEnabled()
    }

    @Test fun `save key and set cap`() {
        show(facts(false, true))
        compose.onNodeWithText("USD per month").performScrollTo().performTextInput("12.5")
        compose.onNodeWithText("Set").performClick()
        assertThat(events).containsExactly("cap:12.5")
    }

    @Test fun `done when ready`() {
        show(facts(true, true))
        compose.onNodeWithText("Done").performScrollTo().assertIsEnabled().performClick()
        assertThat(events).containsExactly("finish")
    }
}
