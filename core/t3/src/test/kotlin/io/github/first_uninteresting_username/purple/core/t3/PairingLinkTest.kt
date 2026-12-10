package io.github.first_uninteresting_username.purple.core.t3

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PairingLinkTest {
    @Test fun `web pairing url`() {
        assertThat(PairingLink.parse("https://t3.example.net/pair#token=ABC123"))
            .isEqualTo(PairingLink("https://t3.example.net", "ABC123"))
    }

    @Test fun `keeps a non default port and drops any path`() {
        assertThat(PairingLink.parse(" http://127.0.0.1:3773/pair#token=x%2By "))
            .isEqualTo(PairingLink("http://127.0.0.1:3773", "x+y"))
    }

    @Test fun `app link wraps the pairing url`() {
        val app = "t3code://pair?pairingUrl=https%3A%2F%2Ft3.example.net%2Fpair%23token%3DTOK"
        assertThat(PairingLink.parse(app)).isEqualTo(PairingLink("https://t3.example.net", "TOK"))
        assertThat(PairingLink.parse("t3code-dev://pair?pairingUrl=https%3A%2F%2Fh%2Fpair%23token%3DT")).isEqualTo(PairingLink("https://h", "T"))
    }

    @Test fun `token in the query is accepted too`() {
        assertThat(PairingLink.parse("https://h/pair?token=Q")).isEqualTo(PairingLink("https://h", "Q"))
    }

    @Test fun `rejects anything else`() {
        assertThat(PairingLink.parse("https://h/pair")).isNull()
        assertThat(PairingLink.parse("hello")).isNull()
        assertThat(PairingLink.parse("ftp://h/pair#token=x")).isNull()
        assertThat(PairingLink.parse("t3code://other?pairingUrl=x")).isNull()
    }

    @Test fun `toString never shows the token`() {
        assertThat(PairingLink("https://h", "SECRET").toString()).doesNotContain("SECRET")
    }
}
