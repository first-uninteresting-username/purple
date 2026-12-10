package io.github.first_uninteresting_username.purple.history

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Test

class HistoryFormatTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private val now = Instant.parse("2026-12-10T11:00:00Z")

    @Test fun `search words become prefix terms and punctuation is dropped`() {
        assertThat(HistoryFormat.ftsQuery("Eiffel tow")).isEqualTo("eiffel* tow*")
        assertThat(HistoryFormat.ftsQuery("  \"OR\" -* ")).isEqualTo("or*")
        assertThat(HistoryFormat.ftsQuery("  ")).isNull()
    }

    @Test fun `when labels`() {
        fun label(iso: String) = HistoryFormat.whenLabel(Instant.parse(iso).toEpochMilli(), now, zone, Locale.UK)
        assertThat(label("2026-12-10T09:02:00Z")).isEqualTo("Today 10:02")
        assertThat(label("2026-12-09T17:30:00Z")).isEqualTo("Yesterday 18:30")
        assertThat(label("2026-12-01T08:00:00Z")).isEqualTo("Tue 1 Dec 09:00")
        assertThat(label("2025-12-01T08:00:00Z")).isEqualTo("1 Dec 2025 09:00")
    }

    @Test fun `cost split`() {
        assertThat(HistoryFormat.cost(0.0124, 0.004)).isEqualTo("Gemini \$0.012 · Exa \$0.004")
        assertThat(HistoryFormat.cost(0.0004, 0.0)).isEqualTo("Gemini <\$0.001")
        assertThat(HistoryFormat.cost(0.0, 0.0)).isNull()
    }
}
