package dev.agdroid.core

import dev.agdroid.R
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/**
 * Код сопряжения agterm (QR = текст URL), см. docs/protocol/03 §1.1:
 * `agterm://host?h=<addr>[&p=<port>]&u=<user>&fp=<SHA256:…>[,…][&k=<base64 seed>][&c=1]`.
 */
data class PairingCode(
    val host: String,
    val port: Int,
    val user: String,
    val fingerprints: List<String>,
    val inviteSeed: ByteArray,
    val confirm: Boolean,
) {
    sealed class Error(override val text: UiText) : Exception(text.toString()), HasUiText {
        class NotAgterm : Error(UiText.of(R.string.code_not_agterm))
        class Malformed(what: UiText) : Error(UiText.of(R.string.code_malformed, what))
        class OldAgterm : Error(UiText.of(R.string.code_old))
    }

    companion object {
        private val fingerprintRe = Regex("^SHA256:[A-Za-z0-9+/]{43}$")

        fun parse(text: String): PairingCode {
            val uri = try { URI(text.trim()) } catch (e: Exception) { throw Error.NotAgterm() }
            if (uri.scheme != "agterm" || uri.host != "host") throw Error.NotAgterm()
            val params = mutableMapOf<String, String>()
            for (part in (uri.rawQuery ?: "").split('&').filter { it.isNotEmpty() }) {
                val i = part.indexOf('=')
                if (i <= 0) throw Error.Malformed(UiText.of(R.string.code_part_param))
                val key = part.substring(0, i)
                // '+' в коде всегда закодирован как %2B; литеральный '+' не превращаем в пробел
                val value = URLDecoder.decode(part.substring(i + 1).replace("+", "%2B"), "UTF-8")
                if (params.put(key, value) != null) throw Error.Malformed(UiText.of(R.string.code_part_repeat, key))
            }
            val host = params["h"]?.takeIf { isDialable(it) } ?: throw Error.Malformed(UiText.of(R.string.code_part_host))
            val port = params["p"]?.let { it.toIntOrNull()?.takeIf { p -> p in 1..65535 } ?: throw Error.Malformed(UiText.of(R.string.code_part_port)) } ?: 22
            val user = params["u"]?.takeIf { u -> u.isNotEmpty() && u.none { it.isWhitespace() || it.isISOControl() } }
                ?: throw Error.Malformed(UiText.of(R.string.code_part_user))
            val fps = params["fp"]?.split(',') ?: throw Error.Malformed(UiText.of(R.string.code_part_fp))
            if (fps.any { !fingerprintRe.matches(it) }) throw Error.Malformed(UiText.of(R.string.code_part_fp))
            val k = params["k"] ?: throw Error.OldAgterm()
            val seed = try { Base64.getDecoder().decode(k) } catch (e: IllegalArgumentException) { throw Error.Malformed(UiText.of(R.string.code_part_key)) }
            if (seed.size != 32) throw Error.Malformed(UiText.of(R.string.code_part_key))
            val confirm = when (params["c"]) { null -> false; "1" -> true; else -> throw Error.Malformed(UiText.of(R.string.code_part_confirm)) }
            return PairingCode(host, port, user, fps, seed, confirm)
        }

        private fun isDialable(h: String): Boolean {
            if (h.contains(':')) return h.all { it.isLetterOrDigit() || it == ':' || it == '.' } // IPv6
            if (h.isEmpty() || h.length > 253) return false
            return h.trimEnd('.').split('.').all { label ->
                label.length in 1..63 && label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
            }
        }
    }

    override fun equals(other: Any?) = other is PairingCode && host == other.host && port == other.port &&
        user == other.user && fingerprints == other.fingerprints && inviteSeed.contentEquals(other.inviteSeed) && confirm == other.confirm

    override fun hashCode() = listOf(host, port, user, fingerprints, inviteSeed.contentHashCode(), confirm).hashCode()
}
