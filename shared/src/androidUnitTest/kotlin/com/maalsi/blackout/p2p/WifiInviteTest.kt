package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests unitaires du codec d'invitation [WifiInvite]. */
class WifiInviteTest {

    private val validInvite = WifiInvite(
        goFingerprint = "a1b2c3d4",
        port = 42_123,
        ssid = "DIRECT-Xy-Blackout",
        passphrase = "correct-horse-battery",
    )

    @Test
    fun roundtripEncodeDecode() {
        val encoded = WifiInvite.encode(validInvite)
        assertEquals(WifiInvite.VERSION_V2, encoded[0])
        val decoded = WifiInvite.decode(encoded)
        assertEquals(validInvite, decoded)

        val adminInvite = validInvite.copy(isAdmin = true)
        val encodedAdmin = WifiInvite.encode(adminInvite)
        assertEquals(WifiInvite.VERSION_V2, encodedAdmin[0])
        assertEquals(adminInvite, WifiInvite.decode(encodedAdmin))
    }

    @Test
    fun toStringMasquePassphrase() {
        val str = validInvite.toString()
        assertFalse(str.contains(validInvite.passphrase))
        assertTrue(str.contains("passphrase=***"))
        assertEquals(
            "WifiInvite(goFingerprint=a1b2c3d4, port=42123, ssid=DIRECT-Xy-Blackout, isAdmin=false, passphrase=***)",
            str,
        )
    }

    @Test
    fun retrocompatibiliteVersion1EstSupportee() {
        val fpBytes = validInvite.goFingerprint.encodeToByteArray()
        val ssidBytes = validInvite.ssid.encodeToByteArray()
        val passBytes = validInvite.passphrase.encodeToByteArray()
        val v1Bytes = byteArrayOf(
            WifiInvite.VERSION_V1,
            (validInvite.port ushr 8).toByte(),
            validInvite.port.toByte(),
            fpBytes.size.toByte(),
        ) + fpBytes + byteArrayOf(ssidBytes.size.toByte()) + ssidBytes + byteArrayOf(passBytes.size.toByte()) + passBytes

        val decoded = WifiInvite.decode(v1Bytes)
        assertEquals(validInvite.copy(isAdmin = false), decoded)
    }

    @Test
    fun portInvalideEstRejete() {
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(port = 0))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(port = -1))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(port = 65_536))
        }

        // Décodage avec port = 0 forgé dans le binaire v2 (octets 2 et 3).
        val forged = WifiInvite.encode(validInvite)
        forged[2] = 0x00
        forged[3] = 0x00
        assertNull(WifiInvite.decode(forged))
    }

    @Test
    fun ssidInvalideEstRejete() {
        // Ne commence pas par DIRECT-xx.
        listOf(
            "Blackout-AP",
            "DIRECT-",
            "DIRECT-a",
            "DIRECT-a!",
            "DIRECT_ab",
            "DIRECT-Ab-\u00e9",
            "DIRECT-Ab-\u001f",
            "DIRECT-Ab-" + "x".repeat(23), // 33 octets (> 32)
        ).forEach { badSsid ->
            assertFailsWith<IllegalArgumentException> {
                WifiInvite.encode(validInvite.copy(ssid = badSsid))
            }
        }

        // 32 octets exacts doivent passer.
        val maxSsid = "DIRECT-Ab-" + "x".repeat(22)
        assertEquals(32, maxSsid.encodeToByteArray().size)
        val maxInvite = validInvite.copy(ssid = maxSsid)
        assertEquals(maxInvite, WifiInvite.decode(WifiInvite.encode(maxInvite)))

        // Décodage avec SSID altéré ne commençant plus par DIRECT-.
        val forged = WifiInvite.encode(validInvite)
        // En v2 : version(1) + flags(1) + port(2) + fpLen(1) + fp + ssidLen(1) = 6 + fpLen.
        val ssidStart = 6 + validInvite.goFingerprint.length
        forged[ssidStart] = 'X'.code.toByte()
        assertNull(WifiInvite.decode(forged))
    }

    @Test
    fun passphraseHorsBornesOuNonAsciiEstRejetee() {
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(passphrase = "1234567"))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(passphrase = "a".repeat(64)))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(passphrase = "passw\u00f6rd12"))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(passphrase = "pass\nword12"))
        }

        // Les bornes exactes 8 et 63 doivent passer.
        val minPass = validInvite.copy(passphrase = "12345678")
        val maxPass = validInvite.copy(passphrase = "a".repeat(63))
        assertEquals(minPass, WifiInvite.decode(WifiInvite.encode(minPass)))
        assertEquals(maxPass, WifiInvite.decode(WifiInvite.encode(maxPass)))

        // Décodage avec passphrase contenant un octet non-ASCII imprimable.
        val forged = WifiInvite.encode(validInvite)
        forged[forged.lastIndex] = 0x7F
        assertNull(WifiInvite.decode(forged))
    }

    @Test
    fun fingerprintInvalideEstRejete() {
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(goFingerprint = ""))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(goFingerprint = "0123456789abcdef0"))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(goFingerprint = "g1b2c3d4"))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiInvite.encode(validInvite.copy(goFingerprint = "a1b2-3d4"))
        }

        // Décodage avec fingerprint non-hex forgé.
        val forged = WifiInvite.encode(validInvite)
        forged[5] = 'z'.code.toByte()
        assertNull(WifiInvite.decode(forged))
    }

    @Test
    fun troncatureEtVersionInvalideRetournentNull() {
        val encoded = WifiInvite.encode(validInvite)

        // Toute troncature retourne null.
        for (len in 0 until encoded.size) {
            assertNull(WifiInvite.decode(encoded.copyOfRange(0, len)))
        }

        // Octets supplémentaires en fin de trame retournent null.
        assertNull(WifiInvite.decode(encoded + byteArrayOf(0x00)))

        // Version inconnue retourne null.
        val wrongVersion = encoded.copyOf()
        wrongVersion[0] = 0x03
        assertNull(WifiInvite.decode(wrongVersion))
    }
}
