package dev.agdroid.device

import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.trilead.ssh2.signature.ECDSASHA2Verify.ECDSASHA2NISTP256Verify
import dev.agdroid.ssh.DeviceKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey

/**
 * Ключ, которым телефон входит на мак: подписывает только после подтверждения личности и не покидает Keystore.
 * JVM-тесты Keystore не исполняют, поэтому тест идёт на устройстве с блокировкой экрана, разблокированном не раньше
 * чем за 5 минут до прогона, через `am instrument`. Ключ сопряжения не трогает: свой ключ под отдельным именем.
 */
@RunWith(AndroidJUnit4::class)
class DeviceKeyTest {
    private val alias = "agdroid-device-test"
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @After fun drop() { store.deleteEntry(alias) }

    @Test fun theKeySignsOnlyForAConfirmedUserAndNeverLeavesTheKeystore() {
        DeviceKey.generate(alias)
        val private = store.getKey(alias, null) as PrivateKey
        val info = KeyFactory.getInstance(private.algorithm, "AndroidKeyStore").getKeySpec(private, KeyInfo::class.java)
        assertTrue(info.isUserAuthenticationRequired)
        assertEquals(300, info.userAuthenticationValidityDurationSeconds)
        assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL, info.userAuthenticationType)
        // новый отпечаток в настройках не должен отрезать телефон от всех маков
        assertFalse(info.isInvalidatedByBiometricEnrollment)
        assertEquals(KeyProperties.PURPOSE_SIGN, info.purposes)
        assertNull(private.encoded)
    }

    @Test fun itsSignatureIsOneTheMacAccepts() {
        DeviceKey.generate(alias)
        val ssh = ECDSASHA2NISTP256Verify.get()
        // мак знает ключ по строке authorized_keys: подпись сверяется с ключом, разобранным из неё
        val public = ssh.decodePublicKey(ssh.encodePublicKey(store.getCertificate(alias).publicKey))
        val message = "session id and request".toByteArray()
        val signature = ssh.generateSignature(message, store.getKey(alias, null) as PrivateKey, null)
        assertTrue(ssh.verifySignature(message, signature, public))
        assertFalse(ssh.verifySignature("another request".toByteArray(), signature, public))
    }
}
