package io.github.first_uninteresting_username.purple.core.data

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.cost.GeminiCostCalculator
import io.github.first_uninteresting_username.purple.core.data.cost.GeminiPrices
import io.github.first_uninteresting_username.purple.core.data.cost.GeminiUsageSample
import io.github.first_uninteresting_username.purple.core.data.cost.Modality
import io.github.first_uninteresting_username.purple.core.data.cost.Rate
import org.junit.Test

class GeminiCostCalculatorTest {
    private val p = GeminiPrices.Gemini4Live

    @Test fun `one minute of input audio costs the per-minute price`() {
        val c = GeminiCostCalculator.cost(GeminiUsageSample(promptTokenCount = 1920, promptByModality = mapOf(Modality.AUDIO to 1920)), p)
        assertThat(c.inputUsd).isWithin(1e-9).of(0.005)
        assertThat(c.outputUsd).isEqualTo(0.0)
    }

    @Test fun `one minute of output audio plus thinking`() {
        val c = GeminiCostCalculator.cost(
            GeminiUsageSample(promptTokenCount = 0, responseTokenCount = 1920, responseByModality = mapOf(Modality.AUDIO to 1920), thoughtsTokenCount = 1_000_000),
            p,
        )
        assertThat(c.outputUsd).isWithin(1e-9).of(0.018 + 4.50)
    }

    @Test fun `undetailed prompt tokens and tool-use prompt tokens bill as text`() {
        // the real sample from docs/verify.md: 128 prompt (53 text + 41 audio detailed)
        val c = GeminiCostCalculator.cost(
            GeminiUsageSample(promptTokenCount = 128, promptByModality = mapOf(Modality.TEXT to 53, Modality.AUDIO to 41), toolUsePromptTokenCount = 10),
            p,
        )
        val text = (53 + (128 - 94) + 10) * 0.75 / 1e6
        val audio = 41 / 1920.0 * 0.005
        assertThat(c.inputUsd).isWithin(1e-12).of(text + audio)
    }

    @Test fun `video frames use the image-video rate`() {
        val c = GeminiCostCalculator.cost(GeminiUsageSample(promptTokenCount = 258 * 60, promptByModality = mapOf(Modality.VIDEO to 258 * 60)), p)
        assertThat(c.inputUsd).isWithin(1e-9).of(0.002)
    }

    @Test fun `rates`() {
        assertThat(Rate.PerMillionTokens(2.0).cost(500_000)).isWithin(1e-12).of(1.0)
        assertThat(Rate.PerMinute(0.06, 60.0).cost(30)).isWithin(1e-12).of(0.03)
    }
}
