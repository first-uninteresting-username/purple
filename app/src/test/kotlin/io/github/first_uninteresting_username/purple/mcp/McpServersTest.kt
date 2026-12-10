package io.github.first_uninteresting_username.purple.mcp

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.mcp.McpServerConfig
import org.junit.Test

class McpServersTest {
    @Test fun `config round trip, null allowlist means all`() {
        val list = listOf(McpServerConfig("a", "GitHub", "https://x/mcp"), McpServerConfig("b", "Home", "https://h/mcp", setOf("lights"), enabled = false))
        assertThat(McpServers.decode(McpServers.encode(list))).isEqualTo(list)
        assertThat(McpServers.decode("garbage")).isEmpty()
    }

    @Test fun `bare tokens become bearer headers`() {
        assertThat(McpServers.normalizeAuth(" abc ")).isEqualTo("Bearer abc")
        assertThat(McpServers.normalizeAuth("Token xyz")).isEqualTo("Token xyz")
    }
}
