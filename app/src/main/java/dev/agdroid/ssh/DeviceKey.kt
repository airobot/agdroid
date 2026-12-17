package dev.agdroid.ssh

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.trilead.ssh2.auth.SignatureProxy
import com.trilead.ssh2.signature.ECDSASHA2Verify.ECDSASHA2NISTP256Verify
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec

/**
 * Ключ устройства: EC P-256 в Android Keystore, приватная часть не покидает хранилище.
 * Хост agterm принимает для телефона только `ecdsa-sha2-nistp256`.
 */
object DeviceKey {
    private const val ALIAS = "agdroid-device"
    private const val PROVIDER = "AndroidKeyStore"

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    fun exists(): Boolean = keyStore().containsAlias(ALIAS)

    /** Создаёт ключ, если его ещё нет. Возвращает, где он лежит: StrongBox или TEE. */
    fun ensure(): String {
        if (exists()) return "есть"
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setIsStrongBoxBacked(strongBox)
            .build()
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
        return try {
            gen.initialize(spec(strongBox = true)); gen.generateKeyPair(); "создан в StrongBox"
        } catch (e: Exception) {
            gen.initialize(spec(strongBox = false)); gen.generateKeyPair(); "создан в TEE (StrongBox недоступен: ${e.javaClass.simpleName})"
        }
    }

    fun publicKey(): PublicKey = keyStore().getCertificate(ALIAS).publicKey

    private fun privateKey(): PrivateKey = keyStore().getKey(ALIAS, null) as PrivateKey

    /** Строка для authorized_keys: `ecdsa-sha2-nistp256 <base64> <comment>`. */
    fun openSshLine(comment: String): String {
        val blob = ECDSASHA2NISTP256Verify.get().encodePublicKey(publicKey())
        return "ecdsa-sha2-nistp256 " + Base64.encodeToString(blob, Base64.NO_WRAP) + " " + comment
    }

    /** Подпись для SSH: sshlib упакует подпись Keystore в формат `ecdsa-sha2-nistp256`. */
    fun auth() = HostConnection.Auth.Signer(signatureProxy())

    fun signatureProxy(): SignatureProxy = object : SignatureProxy(publicKey()) {
        override fun sign(message: ByteArray, hashAlgorithm: String): ByteArray =
            ECDSASHA2NISTP256Verify.get().generateSignature(message, privateKey(), null)
    }

    fun delete() = keyStore().deleteEntry(ALIAS)
}
