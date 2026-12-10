package io.github.first_uninteresting_username.purple.core.data.cost

import io.github.first_uninteresting_username.purple.core.data.db.CostProvider
import io.github.first_uninteresting_username.purple.core.data.db.UsageDao
import io.github.first_uninteresting_username.purple.core.data.db.UsageEntity
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Soft monthly cap state (PLAN.md "Cost tracking"): warn at 80% and 100%, never block. */
enum class CapLevel { None, Warn80, Reached }

/** A cap threshold newly crossed by the last recorded cost; show notification + sheet banner. */
data class CapCrossing(val level: CapLevel, val monthTotalUsd: Double, val capUsd: Double)

/**
 * Records Gemini usage (priced with the model's table) and Exa calls, and reports cap crossings.
 * [prices] resolves the price table for a model (user-edited or bundled); unknown models fall back
 * to gemini-4-live prices so costs are never silently zero.
 */
class CostTracker(
    private val usage: UsageDao,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val prices: (model: String) -> GeminiPrices? = { GeminiPrices.bundled[it] },
    private val monthlyCapUsd: () -> Double? = { null },
) {
    /** What [sample] costs on [model] (same table as [recordGemini]); for live session totals. */
    fun geminiCost(model: String, sample: GeminiUsageSample): Double =
        GeminiCostCalculator.cost(sample, prices(model) ?: GeminiPrices.Gemini4Live).totalUsd

    suspend fun recordGemini(conversationId: Long?, model: String, sample: GeminiUsageSample): CapCrossing? {
        val table = prices(model) ?: GeminiPrices.Gemini4Live
        val cost = GeminiCostCalculator.cost(sample, table)
        return record(
            UsageEntity(
                conversationId = conversationId, provider = CostProvider.GEMINI, kind = "turn",
                inputTokens = sample.promptTokenCount.toLong() + sample.toolUsePromptTokenCount,
                outputTokens = sample.responseTokenCount.toLong() + sample.thoughtsTokenCount,
                costUsd = cost.totalUsd, at = clock.millis(),
            ),
        )
    }

    /** [kind]: lite / auto / contents / agent; [usd] from the response or the Exa price table. */
    suspend fun recordExa(conversationId: Long?, kind: String, usd: Double): CapCrossing? =
        record(UsageEntity(conversationId = conversationId, provider = CostProvider.EXA, kind = kind, costUsd = usd, at = clock.millis()))

    suspend fun conversationCost(conversationId: Long): ConversationCost {
        val rows = usage.costByProvider(conversationId)
        fun of(p: CostProvider) = rows.firstOrNull { it.provider == p }?.usd ?: 0.0
        return ConversationCost(gemini = of(CostProvider.GEMINI), exa = of(CostProvider.EXA))
    }

    suspend fun monthTotal(): Double {
        val (from, until) = monthBounds(clock.instant())
        return usage.totalBetween(from, until)
    }

    fun monthBounds(now: Instant): Pair<Long, Long> {
        val start = ZonedDateTime.ofInstant(now, zone()).withDayOfMonth(1).toLocalDate().atStartOfDay(zone())
        return start.toInstant().toEpochMilli() to start.plusMonths(1).toInstant().toEpochMilli()
    }

    private suspend fun record(e: UsageEntity): CapCrossing? {
        val cap = monthlyCapUsd()
        val before = if (cap != null) monthTotal() else 0.0
        usage.insert(e)
        if (cap == null || cap <= 0) return null
        val after = before + e.costUsd
        val was = level(before, cap)
        val now = level(after, cap)
        return if (now > was) CapCrossing(now, after, cap) else null
    }

    companion object {
        fun level(total: Double, cap: Double): CapLevel = when {
            cap <= 0 -> CapLevel.None
            total >= cap -> CapLevel.Reached
            total >= cap * 0.8 -> CapLevel.Warn80
            else -> CapLevel.None
        }
    }
}

data class ConversationCost(val gemini: Double, val exa: Double) {
    val total get() = gemini + exa
}

