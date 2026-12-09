package io.github.first_uninteresting_username.purple.core.data.cost

/** Token modality as reported in Live `usageMetadata.*TokensDetails[].modality`. */
enum class Modality { TEXT, AUDIO, IMAGE, VIDEO }

/** One `usageMetadata` message (Live sends one per model turn; prompt covers the whole context). */
data class GeminiUsageSample(
    val promptTokenCount: Int,
    val promptByModality: Map<Modality, Int> = emptyMap(),
    val responseTokenCount: Int = 0,
    val responseByModality: Map<Modality, Int> = emptyMap(),
    val thoughtsTokenCount: Int = 0,
    val toolUsePromptTokenCount: Int = 0,
)

/** How one modality is billed. */
sealed interface Rate {
    fun cost(tokens: Long): Double

    data class PerMillionTokens(val usd: Double) : Rate {
        override fun cost(tokens: Long) = tokens * usd / 1_000_000.0
    }

    /** Priced per minute of media; tokens are converted with [tokensPerMinute]. */
    data class PerMinute(val usd: Double, val tokensPerMinute: Double) : Rate {
        override fun cost(tokens: Long) = tokens / tokensPerMinute * usd
    }
}

/**
 * Per-model price table. Bundled defaults come from the Gemini pricing page (2026-12-09); users can
 * edit them in settings because pricing isn't available via the API.
 */
data class GeminiPrices(
    val inputText: Rate,
    val inputAudio: Rate,
    val inputImageVideo: Rate,
    val outputText: Rate,
    val outputAudio: Rate,
) {
    companion object {
        /** Audio ≈ 32 tokens/s (measured, docs/verify.md); video 258 tokens/frame at 1 fps. */
        const val AUDIO_TOKENS_PER_MINUTE = 32.0 * 60
        const val VIDEO_TOKENS_PER_MINUTE = 258.0 * 60

        val Gemini4Live = GeminiPrices(
            inputText = Rate.PerMillionTokens(0.75),
            inputAudio = Rate.PerMinute(0.005, AUDIO_TOKENS_PER_MINUTE),
            inputImageVideo = Rate.PerMinute(0.002, VIDEO_TOKENS_PER_MINUTE),
            outputText = Rate.PerMillionTokens(4.50),
            outputAudio = Rate.PerMinute(0.018, AUDIO_TOKENS_PER_MINUTE),
        )

        val bundled: Map<String, GeminiPrices> = mapOf("gemini-4-live" to Gemini4Live)
    }
}

/** Cost of one usage sample, split so history can show where the money went. */
data class GeminiCost(val inputUsd: Double, val outputUsd: Double) {
    val totalUsd get() = inputUsd + outputUsd
}

object GeminiCostCalculator {
    fun cost(sample: GeminiUsageSample, prices: GeminiPrices): GeminiCost {
        // Prompt details can sum to less than the total (system instruction…): bill the rest as text.
        val detailed = sample.promptByModality.values.sum()
        val promptText = (sample.promptByModality[Modality.TEXT] ?: 0) + (sample.promptTokenCount - detailed).coerceAtLeast(0) +
            sample.toolUsePromptTokenCount
        val input = prices.inputText.cost(promptText.toLong()) +
            prices.inputAudio.cost((sample.promptByModality[Modality.AUDIO] ?: 0).toLong()) +
            prices.inputImageVideo.cost(((sample.promptByModality[Modality.IMAGE] ?: 0) + (sample.promptByModality[Modality.VIDEO] ?: 0)).toLong())
        val respDetailed = sample.responseByModality.values.sum()
        val respText = (sample.responseByModality[Modality.TEXT] ?: 0) + (sample.responseTokenCount - respDetailed).coerceAtLeast(0)
        // Thinking is billed as output text (pricing page: "incl. thinking").
        val output = prices.outputText.cost((respText + sample.thoughtsTokenCount).toLong()) +
            prices.outputAudio.cost((sample.responseByModality[Modality.AUDIO] ?: 0).toLong())
        return GeminiCost(input, output)
    }
}
