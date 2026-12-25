package dev.agdroid.ui

import android.content.Context
import androidx.compose.ui.test.junit4.ComposeTestRule
import dev.agdroid.core.SessionRow
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.ssh.CatalogHub
import dev.agdroid.ssh.DeviceKey
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.HostLogin
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh

/** Телефон входит на [mac] своей парой ключей вместо Android Keystore, которого в JVM нет. */
fun <T> loggedInTo(mac: FakeMac, block: () -> T): T {
    val phone = ecKeyPair()
    mac.allowed += ecOpenSsh(phone)
    HostLogin.auth = { HostConnection.Auth.Key(phone) }
    try { return block() } finally { HostLogin.auth = { DeviceKey.auth(it) } }
}

/** Настоящий MainActivity против [FakeMac]: хост сохранён, каталог уже пришёл; [prepare] — до подключения. */
fun withMac(rule: ComposeTestRule, ctx: Context, block: (FakeMac, Host) -> Unit, prepare: (FakeMac) -> Unit = {}) {
    Welcome.done(ctx)
    FakeMac().use { mac ->
        prepare(mac)
        loggedInTo(mac) {
            val host = Host("Mac Studio", "127.0.0.1", mac.port, "me", mac.hostKeyLine, "mac", presence = true)
            HostStore(ctx).save(host)
            val stream = CatalogHub.shared.acquire(host.streamKey) { HostLogin.open(host) }
            try {
                rule.waitUntil(10_000) { stream.state.value.fresh && stream.state.value.rows.any { it is SessionRow.Item } }
                block(mac, host)
            } finally { CatalogHub.shared.release(host.streamKey, stream) }
        }
    }
}
