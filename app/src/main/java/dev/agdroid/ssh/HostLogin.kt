package dev.agdroid.ssh

import dev.agdroid.hosts.Host

/** Вход на сопряжённый хост: закреплённый ключ хоста и ключ телефона, которым его сопрягли. Другого входа у экранов и службы нет. */
object HostLogin {
    /** В JVM нет Android Keystore: тесты экранов против FakeMac ставят здесь свою пару ключей. */
    @androidx.annotation.VisibleForTesting
    internal var auth: (Host) -> HostConnection.Auth = { DeviceKey.auth(it) }

    fun open(host: Host): HostConnection =
        HostConnection.open(host.address, host.port, host.user, HostCheck.Pinned(host.hostKey), auth(host))
}
