package io.github.first_uninteresting_username.purple.core.data

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.cost.CapLevel
import io.github.first_uninteresting_username.purple.core.data.cost.CostTracker
import io.github.first_uninteresting_username.purple.core.data.cost.GeminiPrices
import io.github.first_uninteresting_username.purple.core.data.cost.GeminiUsageSample
import io.github.first_uninteresting_username.purple.core.data.cost.Modality
import io.github.first_uninteresting_username.purple.core.data.cost.Rate
import io.github.first_uninteresting_username.purple.core.data.db.CostProvider
import io.github.first_uninteresting_username.purple.core.data.db.ProviderCost
import io.github.first_uninteresting_username.purple.core.data.db.UsageDao
import io.github.first_uninteresting_username.purple.core.data.db.UsageEntity
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class FakeUsageDao : UsageDao {
    val rows = mutableListOf<UsageEntity>()
    override suspend fun insert(u: UsageEntity): Long { rows += u.copy(id = rows.size + 1L); return rows.size.toLong() }
    override suspend fun costByProvider(conversationId: Long) =
        rows.filter { it.conversationId == conversationId }.groupBy { it.provider }.map { (p, l) -> ProviderCost(p, l.sumOf { it.costUsd }) }
    override suspend fun totalBetween(from: Long, until: Long) = rows.filter { it.at in from until until }.sumOf { it.costUsd }
    override fun observeTotalBetween(from: Long, until: Long): Flow<Double> = flowOf(0.0)
}

class CostTrackerTest {
    private val dao = FakeUsageDao()
    private var now = Instant.parse("2026-12-15T10:00:00Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?) = this
        override fun instant() = now
    }
    private var cap: Double? = null
    private val cheap = GeminiPrices(
        Rate.PerMillionTokens(1_000_000.0), Rate.PerMillionTokens(0.0), Rate.PerMillionTokens(0.0), Rate.PerMillionTokens(0.0), Rate.PerMillionTokens(0.0),
    ) // 1 text token = $1
    private val tracker = CostTracker(dao, clock, zone = { ZoneOffset.UTC }, prices = { if (it == "test") cheap else null }, monthlyCapUsd = { cap })

    @Test fun `gemini and exa costs are split per conversation`() = runTest {
        tracker.recordGemini(1, "test", GeminiUsageSample(promptTokenCount = 2))
        tracker.recordExa(1, "lite", 0.004)
        tracker.recordExa(2, "auto", 0.007)
        val c = tracker.conversationCost(1)
        assertThat(c.gemini).isWithin(1e-9).of(2.0)
        assertThat(c.exa).isWithin(1e-9).of(0.004)
        assertThat(c.total).isWithin(1e-9).of(2.004)
        assertThat(dao.rows.first().provider).isEqualTo(CostProvider.GEMINI)
        assertThat(dao.rows.first().inputTokens).isEqualTo(2)
    }

    @Test fun `geminiCost prices a sample without recording it`() {
        assertThat(tracker.geminiCost("test", GeminiUsageSample(promptTokenCount = 3))).isWithin(1e-9).of(3.0)
        assertThat(tracker.geminiCost("gemini-9-unknown", GeminiUsageSample(promptTokenCount = 1920, promptByModality = mapOf(Modality.AUDIO to 1920))))
            .isWithin(1e-9).of(0.005)
        assertThat(dao.rows).isEmpty()
    }

    @Test fun `unknown models fall back to gemini-4-live prices`() = runTest {
        tracker.recordGemini(1, "gemini-9-unknown", GeminiUsageSample(promptTokenCount = 1920, promptByModality = mapOf(Modality.AUDIO to 1920)))
        assertThat(dao.rows.single().costUsd).isWithin(1e-9).of(0.005)
    }

    @Test fun `month total only counts this calendar month`() = runTest {
        now = Instant.parse("2026-11-30T23:59:00Z"); tracker.recordExa(null, "lite", 1.0)
        now = Instant.parse("2026-12-01T00:00:00Z"); tracker.recordExa(null, "lite", 2.0)
        now = Instant.parse("2026-12-31T23:59:59Z"); tracker.recordExa(null, "lite", 3.0)
        assertThat(tracker.monthTotal()).isWithin(1e-9).of(5.0)
    }

    @Test fun `cap warns once at 80 percent and once at 100 percent`() = runTest {
        cap = 10.0
        assertThat(tracker.recordExa(null, "x", 5.0)).isNull()
        val w = tracker.recordExa(null, "x", 3.0)
        assertThat(w!!.level).isEqualTo(CapLevel.Warn80)
        assertThat(w.monthTotalUsd).isWithin(1e-9).of(8.0)
        assertThat(tracker.recordExa(null, "x", 1.0)).isNull()
        assertThat(tracker.recordExa(null, "x", 1.0)!!.level).isEqualTo(CapLevel.Reached)
        assertThat(tracker.recordExa(null, "x", 1.0)).isNull()
    }

    @Test fun `jumping straight past the cap reports reached`() = runTest {
        cap = 1.0
        assertThat(tracker.recordExa(null, "x", 5.0)!!.level).isEqualTo(CapLevel.Reached)
    }

    @Test fun `no cap, no crossings`() = runTest {
        assertThat(tracker.recordExa(null, "x", 1000.0)).isNull()
    }
}
