package dev.agdroid.core

import java.net.URI

/**
 * Адрес dev-сервера мака из источника `forwarded` (`Core/ForwardedPage.swift`, 04 §6): куда открыть `direct-tcpip`
 * на маке и какой URL дать WebView — тот же, но с портом телефона (хост сохраняется ради cookies, CORS и TLS-имени).
 */
data class ForwardedPage(val url: URI, val host: String, val port: Int) {
    /** URL для WebView: заменён только порт. */
    fun local(port: Int): String = URI(url.scheme, url.rawUserInfo, url.host, port, url.rawPath, url.rawQuery, url.rawFragment).toString()

    /** Адрес, который видит мак: порт телефона обратно на порт мака (только у адресов этой же страницы). */
    fun origin(address: String, localPort: Int): String {
        val u = runCatching { URI(address) }.getOrNull() ?: return address
        if (u.port != localPort || u.host?.lowercase() != url.host?.lowercase()) return address
        return URI(u.scheme, u.rawUserInfo, u.host, if (url.port == -1) -1 else port, u.rawPath, u.rawQuery, u.rawFragment).toString()
    }

    companion object {
        fun of(text: String): ForwardedPage? {
            val u = runCatching { URI(text) }.getOrNull() ?: return null
            val scheme = u.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val h = u.host?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return null
            val host = when {
                h == "localhost" || h.endsWith(".localhost") -> "localhost"
                h == "127.0.0.1" -> "127.0.0.1"
                h == "::1" || h == "0:0:0:0:0:0:0:1" -> "::1"
                else -> return null // пробрасываем только loopback мака
            }
            val port = if (u.port != -1) u.port else if (scheme == "https") 443 else 80
            if (port !in 1..65535) return null // URI берёт любое число, такой порт не открыть
            return ForwardedPage(u, host, port)
        }
    }
}
