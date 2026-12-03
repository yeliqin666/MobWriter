package dev.mobwriter.app.core.net

import dev.mobwriter.app.core.model.BlogException
import java.net.URI

/**
 * Cleartext HTTP is permitted only for loopback, matching the network security config.
 * Every other http URL is rejected before a request is sent.
 */
object PublicUrls {
    const val CLEARTEXT_BLOCKED = "请使用 HTTPS。明文 HTTP 无法打开。"

    fun isLoopback(host: String?): Boolean {
        val cleaned = host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
        return cleaned == "localhost" || cleaned == "127.0.0.1" || cleaned == "::1"
    }

    fun cleartextBlocked(url: String): Boolean {
        val parsed = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return parsed.scheme?.lowercase() == "http" && !isLoopback(parsed.host)
    }

    fun requireFetchable(url: String, blockedMessage: String = CLEARTEXT_BLOCKED): URI {
        val parsed = runCatching { URI(url) }.getOrElse { throw BlogException("网址格式无效。") }
        val scheme = parsed.scheme?.lowercase()
        if (parsed.host.isNullOrBlank() || (scheme != "https" && scheme != "http")) {
            throw BlogException("请输入完整的网址。")
        }
        if (scheme == "http" && !isLoopback(parsed.host)) throw BlogException(blockedMessage)
        return parsed
    }
}
