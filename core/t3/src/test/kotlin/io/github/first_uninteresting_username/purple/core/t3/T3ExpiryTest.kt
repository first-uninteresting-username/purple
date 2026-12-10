package io.github.first_uninteresting_username.purple.core.t3

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class T3ExpiryTest {
    private val day = 24L * 60 * 60 * 1000
    private fun creds(at: Long?) = T3Credentials("https://t3.example", "tok", at)

    @Test fun `states and labels`() {
        val now = 1_000_000_000_000
        assertThat(T3Expiry.of(creds(null), now)).isEqualTo(T3Expiry.Unknown)
        assertThat(T3Expiry.of(creds(now + 12 * day + 5), now)).isEqualTo(T3Expiry.Valid(12))
        assertThat(T3Expiry.of(creds(now + 3 * day), now)).isEqualTo(T3Expiry.Valid(3))
        assertThat(T3Expiry.of(creds(now + 2 * day + 1), now)).isEqualTo(T3Expiry.Soon(2))
        assertThat(T3Expiry.of(creds(now + 1), now)).isEqualTo(T3Expiry.Soon(0))
        assertThat(T3Expiry.of(creds(now), now)).isEqualTo(T3Expiry.Expired)
        assertThat(T3Expiry.label(T3Expiry.Valid(12))).isEqualTo("expires in 12 days")
        assertThat(T3Expiry.label(T3Expiry.Soon(1))).isEqualTo("expires tomorrow, pair again soon")
        assertThat(T3Expiry.label(T3Expiry.Expired)).contains("pair again")
        assertThat(T3Expiry.Valid(5).notifyKey).isNull()
        assertThat(T3Expiry.Soon(1).notifyKey).isEqualTo("soon")
    }
}
