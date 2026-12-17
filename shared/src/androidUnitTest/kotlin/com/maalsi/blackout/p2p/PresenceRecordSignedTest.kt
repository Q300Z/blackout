package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Security fix #1 — v2 SIGNED PRESENCE records: round-trip through the real
 * wire codec with real Ed25519 signatures ([AlertCrypto.signRaw] /
 * [AlertCrypto.verifyRaw] — the same primitives MeshService uses to build and
 * verify identity), plus the strict size discrimination that keeps legacy
 * (unsigned) records ACCEPTED so mixed-version meshes keep working during
 * demos (old builds never claim verification, they just stay "unverified").
 */
class PresenceRecordSignedTest {

    private val seed: ByteArray = AlertCrypto.generateSeed()
    private val edPub: ByteArray = AlertCrypto.publicKeyFromSeed(seed)
    private val x25519Pub: ByteArray = ByteArray(32) { (it + 1).toByte() }

    /** A fully-formed v2 record: keys + real Ed25519 signature over the payload. */
    private fun signedRecord(
        name: String = "Pixel-9",
        role: Int = PresenceRecord.ROLE_ADMIN,
        tsSec: Long = 1_766_000_000L,
    ): PresenceRecord {
        val unsigned = PresenceRecord(
            name = name,
            role = role,
            versionMajor = 1,
            versionMinor = 0,
            versionPatch = 0,
            x25519Pub = x25519Pub,
            pubKeyEd25519 = edPub,
            timestampSec = tsSec,
        )
        val sig = AlertCrypto.signRaw(seed, PresenceRecord.signaturePayload(unsigned))
        return unsigned.copy(signature = sig)
    }

    @Test
    fun signedRecordRoundTripsThroughWireCodec() {
        val record = signedRecord()
        val bytes = PresenceRecord.encode(record)
        assertEquals(PresenceRecord.encodedSize(record), bytes.size)

        val decoded = PresenceRecord.decode(bytes)
        assertEquals(record.name, decoded.name)
        assertEquals(record.role, decoded.role)
        assertEquals(record.versionMajor, decoded.versionMajor)
        assertEquals(record.versionMinor, decoded.versionMinor)
        assertEquals(record.versionPatch, decoded.versionPatch)
        assertNotNull(decoded.x25519Pub)
        assertContentEquals(x25519Pub, decoded.x25519Pub)
        assertNotNull(decoded.pubKeyEd25519)
        assertContentEquals(edPub, decoded.pubKeyEd25519)
        assertNotNull(decoded.signature)
        assertContentEquals(record.signature!!, decoded.signature)
        assertEquals(record.timestampSec, decoded.timestampSec)
    }

    @Test
    fun decodedSignatureVerifiesAgainstDecodedKeyAndPayload() {
        val decoded = PresenceRecord.decode(PresenceRecord.encode(signedRecord()))
        assertTrue(
            AlertCrypto.verifyRaw(
                publicKey = decoded.pubKeyEd25519!!,
                payload = PresenceRecord.signaturePayload(decoded),
                signature = decoded.signature!!,
            ),
            "a correctly signed v2 record must verify",
        )
    }

    @Test
    fun tamperedPayloadDoesNotVerify() {
        val decoded = PresenceRecord.decode(PresenceRecord.encode(signedRecord(name = "Alice")))
        // Same keys/signature, but the signed name changed → payload differs.
        val tampered = decoded.copy(name = "MALLORY")
        assertFalse(
            AlertCrypto.verifyRaw(
                publicKey = decoded.pubKeyEd25519!!,
                payload = PresenceRecord.signaturePayload(tampered),
                signature = decoded.signature!!,
            ),
            "a forged identity must not verify under the original key",
        )
    }

    @Test
    fun signatureDoesNotVerifyUnderAnotherKey() {
        val record = signedRecord()
        val otherPub = AlertCrypto.publicKeyFromSeed(AlertCrypto.generateSeed())
        assertFalse(
            AlertCrypto.verifyRaw(
                otherPub,
                PresenceRecord.signaturePayload(record),
                record.signature!!,
            ),
        )
    }

    @Test
    fun legacyRecordWithoutKeysStillDecodesUnsigned() {
        // base format (P4a): name + role + version only.
        val legacy = PresenceRecord("old-build", PresenceRecord.ROLE_USER, 0, 9, 1)
        val decoded = PresenceRecord.decode(PresenceRecord.encode(legacy))
        assertEquals("old-build", decoded.name)
        assertEquals(PresenceRecord.ROLE_USER, decoded.role)
        assertNull(decoded.x25519Pub)
        assertNull(decoded.pubKeyEd25519)
        assertNull(decoded.signature)
        assertNull(decoded.timestampSec)
    }

    @Test
    fun legacyRecordWithX25519KeyStillDecodesUnsigned() {
        // base+32 format (P4b): X25519 key advertised, still no signature.
        val p4b = PresenceRecord(
            "mid-build", PresenceRecord.ROLE_ADMIN, 1, 2, 0, x25519Pub = x25519Pub,
        )
        val decoded = PresenceRecord.decode(PresenceRecord.encode(p4b))
        assertEquals("mid-build", decoded.name)
        assertEquals(PresenceRecord.ROLE_ADMIN, decoded.role)
        assertNotNull(decoded.x25519Pub)
        assertContentEquals(x25519Pub, decoded.x25519Pub)
        assertNull(decoded.pubKeyEd25519)
        assertNull(decoded.signature)
    }

    @Test
    fun strictSizeDiscriminationRejectsInconsistentLengths() {
        val base = PresenceRecord.encode(PresenceRecord("n", 0, 1, 0, 0)) // 6 bytes
        // Allowed: base, base+32, base+132. Everything else is rejected.
        assertFailsWith<IllegalArgumentException> { PresenceRecord.decode(base + ByteArray(1)) }
        assertFailsWith<IllegalArgumentException> { PresenceRecord.decode(base + ByteArray(33)) }
        val signed = PresenceRecord.encode(signedRecord())
        assertFailsWith<IllegalArgumentException> { PresenceRecord.decode(signed + ByteArray(1)) }
        assertFailsWith<IllegalArgumentException> {
            PresenceRecord.decode(signed.copyOfRange(0, signed.size - 1))
        }
    }

    @Test
    fun signedEncodeRequiresFullSignatureBundle() {
        // pubKeyEd25519 without x25519Pub → inconsistent v2 record.
        assertFailsWith<IllegalArgumentException> {
            PresenceRecord.encode(
                PresenceRecord(
                    "n", 0, 1, 0, 0,
                    pubKeyEd25519 = edPub, timestampSec = 1L,
                ),
            )
        }
        // Keys + timestamp but no signature → incomplete v2 record.
        assertFailsWith<IllegalArgumentException> {
            PresenceRecord.encode(
                PresenceRecord(
                    "n", 0, 1, 0, 0,
                    x25519Pub = x25519Pub, pubKeyEd25519 = edPub, timestampSec = 1L,
                ),
            )
        }
    }

    @Test
    fun signaturePayloadIsDeterministicAndDomainSeparated() {
        val a = PresenceRecord.signaturePayload(signedRecord(name = "abc", tsSec = 7L))
        val b = PresenceRecord.signaturePayload(signedRecord(name = "abc", tsSec = 7L))
        assertContentEquals(a, b)
        val domain = "MAALSI-PRESENCE-V2\n".encodeToByteArray()
        assertTrue(
            a.size >= domain.size && a.copyOfRange(0, domain.size).contentEquals(domain),
            "signed payload must carry the domain-separation prefix",
        )
    }

    @Test
    fun overlongNameIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            PresenceRecord.encode(PresenceRecord("x".repeat(33), 0, 1, 0, 0))
        }
    }
}