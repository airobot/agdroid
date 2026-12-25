package dev.agdroid.hosts

import dev.agdroid.core.HasUiText
import dev.agdroid.core.UiText
import dev.agdroid.R
import com.google.crypto.tink.subtle.Ed25519Sign
import com.trilead.ssh2.ChannelCondition
import com.trilead.ssh2.crypto.keys.Ed25519PrivateKey
import com.trilead.ssh2.crypto.keys.Ed25519PublicKey
import dev.agdroid.core.PairingCode
import dev.agdroid.core.Remote
import dev.agdroid.ssh.DeviceKey
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.KeyPair

/**
 * Сопряжение по коду agterm (docs/protocol/03 §1.6):
 * 1) вход одноразовым ed25519-ключом из кода, ключ мака сверяется с отпечатками из кода;
 * 2) forced command `agtermctl phone redeem` получает наш P-256 ключ и имя телефона;
 * 3) вход уже своим ключом с закреплением ключа мака, `version --json` для вида хоста.
 */
/** Ключ телефона для сопряжения: строка публичного ключа для redeem и способ входа им. */
interface PhoneKey {
    /** [fresh] — ключом не сопряжён ни один хост: сделать новый вместо прежнего. */
    fun prepare(fresh: Boolean) {}
    fun publicLine(comment: String): String
    fun auth(): HostConnection.Auth
}

object KeystorePhoneKey : PhoneKey {
    override fun prepare(fresh: Boolean) { if (fresh) DeviceKey.renew() else DeviceKey.ensure() }
    override fun publicLine(comment: String) = DeviceKey.openSshLine(comment)
    override fun auth() = DeviceKey.auth(presence = true)
}

class Pairer(private val store: HostRegistry, private val deviceName: String, private val key: PhoneKey = KeystorePhoneKey) {

    sealed interface Step {
        data object Connecting : Step
        data class Confirm(val digits: String) : Step
        data object Finishing : Step
    }

    class Failed(override val text: UiText) : Exception(text.toString()), HasUiText

    fun pair(code: PairingCode, onStep: (Step) -> Unit): Host {
        // хост, сопряжённый прежним ключом без подтверждения личности, сопрягают заново поверх: запись заменится
        val previous = store.find(code.host, code.port, code.user)
        previous?.takeIf { it.presence }?.let { throw Failed(UiText.of(R.string.pair_already, it.name)) }
        key.prepare(fresh = store.all().none { it.presence })
        onStep(Step.Connecting)

        val invite = KeyPair(
            Ed25519PublicKey(Ed25519Sign.KeyPair.newKeyPairFromSeed(code.inviteSeed).publicKey),
            Ed25519PrivateKey(code.inviteSeed),
        )
        var phoneId: String? = null
        val verifiedHostKey = HostConnection.open(code.host, code.port, code.user,
            HostCheck.Fingerprints(code.fingerprints), HostConnection.Auth.Key(invite)).use { c ->
            val request = buildJsonObject {
                put("key", key.publicLine(deviceName.replace(' ', '-')))
                put("name", deviceName)
            }.toString()
            // Команду подменяет forced command приглашения; строка нужна только для протокола.
            val s = c.open(Remote.agtermctl("phone redeem"))
            try {
                s.stdin.use { it.write(request.toByteArray()) }
                var added: Boolean? = null
                s.stdout.bufferedReader().forEachLine { line ->
                    val obj = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@forEachLine
                    obj["confirm"]?.jsonPrimitive?.content?.let { onStep(Step.Confirm(it)) }
                    if (obj["confirmed"]?.jsonPrimitive?.booleanOrNull == false) throw Failed(UiText.of(R.string.pair_declined))
                    obj["added"]?.jsonPrimitive?.booleanOrNull?.let { added = it }
                    (obj["phone"] as? JsonObject)?.get("id")?.jsonPrimitive?.content?.let { phoneId = it }
                }
                s.waitForCondition(ChannelCondition.EXIT_STATUS, 5_000)
                val err = s.stderr.readBytes().toString(Charsets.UTF_8).trim()
                if (added == null && phoneId == null) {
                    throw Failed(if (err.isNotEmpty()) UiText.of(R.string.pair_refused, err) else UiText.of(R.string.pair_no_answer))
                }
            } finally { s.close() }
            c.hostKey
        }

        onStep(Step.Finishing)
        val kind = HostConnection.open(code.host, code.port, code.user,
            HostCheck.Pinned(verifiedHostKey), key.auth()).use { c ->
            val r = c.run(Remote.agtermctl("version --json"))
            when (dev.agdroid.ssh.CatalogStream.probeVersion(r.status, r.stdout)) {
                dev.agdroid.ssh.CatalogStream.VersionProbe.Server -> "server"
                dev.agdroid.ssh.CatalogStream.VersionProbe.Mac -> "mac"
                else -> "unknown"
            }
        }
        val host = Host(
            // имя, данное хосту в приложении, переживает сопряжение заново
            name = previous?.name ?: Host.nameAt(code.host),
            address = code.host, port = code.port, user = code.user,
            hostKey = verifiedHostKey, kind = kind, phoneId = phoneId, presence = true,
        )
        store.save(host)
        return host
    }
}

/** Имя телефона на хосте, как его чистит agterm (agtermCore `AuthorizedPhones.cleanName`): без пробелов, кавычек и управляющих, до 64 символов. */
fun cleanPhoneName(name: String): String =
    name.filter { !it.isISOControl() && !it.isWhitespace() && it !in "\"'`‘’“”" }.take(64)
