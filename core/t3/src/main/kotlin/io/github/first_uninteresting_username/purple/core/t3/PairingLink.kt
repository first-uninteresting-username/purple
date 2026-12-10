package io.github.first_uninteresting_username.purple.core.t3

import java.net.URI
import java.net.URLDecoder

/**
 * A T3 Code pairing link as printed by `t3 pair` / shown as a QR code (docs/t3code.md):
 * `https://<origin>/pair#token=<token>`, or the app link `t3code://pair?pairingUrl=<that url>`.
 */
data class PairingLink(val origin: String, val token: String) {
    override fun toString() = "PairingLink(origin=$origin, token=<redacted>)"

    companion object {
        private val APP_SCHEME = Regex("^t3code(-[a-z]+)?$")

        fun parse(text: String): PairingLink? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (APP_SCHEME.matches(scheme)) {
                if (uri.host != "pair" && uri.authority != "pair") return null
                val inner = params(uri.rawQuery)["pairingUrl"] ?: return null
                return parse(inner)
            }
            if (scheme != "https" && scheme != "http") return null
            val host = uri.host ?: return null
            val token = params(uri.rawFragment)["token"] ?: params(uri.rawQuery)["token"] ?: return null
            if (token.isBlank()) return null
            val port = if (uri.port == -1) "" else ":${uri.port}"
            return PairingLink("$scheme://$host$port", token)
        }

        private fun params(raw: String?): Map<String, String> = raw.orEmpty().split('&').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else decode(part.substring(0, i)) to decode(part.substring(i + 1))
        }.toMap()

        private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
    }
}
