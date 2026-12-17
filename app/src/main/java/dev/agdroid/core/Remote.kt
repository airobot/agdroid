package dev.agdroid.core

import java.security.MessageDigest
import java.util.Base64

/** Строки команд для мака и отпечатки ключей, как у iPhone-приложения (docs/protocol/01 §1). */
object Remote {
    private const val PATH = "PATH=\"\$PATH:/usr/local/bin:/opt/homebrew/bin:\$HOME/.local/bin\""

    fun shQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** `'/bin/sh' '-c' 'PATH=… && exec agtermctl <args>'`: по ssh `.zshrc` не читается, PATH урезан. */
    fun agtermctl(args: String) = "'/bin/sh' '-c' " + shQuote("$PATH && exec agtermctl $args")

    /** `SHA256:<base64 без паддинга>` от blob ключа, как печатает `ssh-keygen -l -E sha256`. */
    fun fingerprint(keyBlob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(keyBlob))
}
