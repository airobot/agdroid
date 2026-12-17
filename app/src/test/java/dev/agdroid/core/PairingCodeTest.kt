package dev.agdroid.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PairingCodeTest {
    private val seed = ByteArray(32) { it.toByte() }
    private val k = java.net.URLEncoder.encode(Base64.getEncoder().encodeToString(seed), "UTF-8")
    private val fp = "SHA256%3AdTEKDfmJZpthrLChtXnKhYI%2B2SfZtOdsqHwooHJMoTk"

    private fun fails(code: String, type: Class<*>) {
        try { PairingCode.parse(code); throw AssertionError("ожидали ошибку для $code") }
        catch (e: PairingCode.Error) { assertTrue("${e.javaClass} для $code", type.isInstance(e)) }
    }

    @Test fun parsesFullCode() {
        val c = PairingCode.parse("agterm://host?h=mac.example.ts.net&p=2222&u=me&fp=$fp&k=$k&c=1")
        assertEquals("mac.example.ts.net", c.host)
        assertEquals(2222, c.port)
        assertEquals("me", c.user)
        assertEquals(listOf("SHA256:dTEKDfmJZpthrLChtXnKhYI+2SfZtOdsqHwooHJMoTk"), c.fingerprints)
        assertArrayEquals(seed, c.inviteSeed)
        assertTrue(c.confirm)
    }

    @Test fun defaultsPortAndConfirm() {
        // пример адреса из теста agterm PairingCodeTests.swift:11
        val c = PairingCode.parse("agterm://host?h=fd7a%3A%3A1&u=me&fp=$fp&k=$k")
        assertEquals("fd7a::1", c.host)
        assertEquals(22, c.port)
        assertFalse(c.confirm)
    }

    @Test fun severalFingerprints() {
        val c = PairingCode.parse("agterm://host?h=a&u=me&fp=$fp%2C$fp&k=$k")
        assertEquals(2, c.fingerprints.size)
    }

    @Test fun rejectsBadCodes() {
        fails("https://example.com", PairingCode.Error.NotAgterm::class.java)
        fails("agterm://other?h=a&u=me&fp=$fp&k=$k", PairingCode.Error.NotAgterm::class.java)
        fails("agterm://host?h=a&u=me&fp=$fp", PairingCode.Error.OldAgterm::class.java)
        fails("agterm://host?h=a&h=b&u=me&fp=$fp&k=$k", PairingCode.Error.Malformed::class.java)
        fails("agterm://host?h=a&u=me&fp=SHA256%3Ashort&k=$k", PairingCode.Error.Malformed::class.java)
        fails("agterm://host?h=a&u=me&fp=$fp&k=AAAA", PairingCode.Error.Malformed::class.java)
        fails("agterm://host?h=a&u=me&fp=$fp&k=$k&c=2", PairingCode.Error.Malformed::class.java)
        fails("agterm://host?h=a&p=0&u=me&fp=$fp&k=$k", PairingCode.Error.Malformed::class.java)
        fails("agterm://host?h=bad_host&u=me&fp=$fp&k=$k", PairingCode.Error.Malformed::class.java)
    }

    @Test fun fingerprintMatchesSshKeygen() {
        // ssh-keygen -l печатает SHA256 по blob ключа; пустой blob — известный хеш
        assertEquals("SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU", Remote.fingerprint(ByteArray(0)))
    }

    @Test fun quotesRemoteCommand() {
        assertEquals("'/bin/sh' '-c' 'PATH=\"\$PATH:/usr/local/bin:/opt/homebrew/bin:\$HOME/.local/bin\" && exec agtermctl version --json'",
            Remote.agtermctl("version --json"))
        assertEquals("'it'\\''s'", Remote.shQuote("it's"))
    }
}
