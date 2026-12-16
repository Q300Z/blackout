package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AlertCryptoTest {

    private fun payload() = AlertPayload(
        alertId = 1234,
        issuedAt = 1_765_000_000,
        ttlSec = 21_600,
        severity = 2,
        category = 1,
        langId = 1,
        textRef = 1,
        signature = ByteArray(64),
    )

    @Test
    fun demoSignatureVerifiesAgainstPinnedKey() {
        val signed = AlertCrypto.sign(DemoSigningKeys.MAALSI_DEMO_SEED, payload())
        assertTrue(DemoSigningKeys.PINNED_VERIFIER.verify(signed))
    }

    @Test
    fun tamperedPayloadFailsVerification() {
        val signed = AlertCrypto.sign(DemoSigningKeys.MAALSI_DEMO_SEED, payload())
        val tampered = signed.copy(textRef = 2) // attacker changes the message
        assertFalse(DemoSigningKeys.PINNED_VERIFIER.verify(tampered))
    }

    @Test
    fun tamperedSignatureFailsVerification() {
        val signed = AlertCrypto.sign(DemoSigningKeys.MAALSI_DEMO_SEED, payload())
        val tampered = signed.copy(signature = signed.signature.copyOf().also { it[0] = (it[0] + 1).toByte() })
        assertFalse(DemoSigningKeys.PINNED_VERIFIER.verify(tampered))
    }

    @Test
    fun wrongKeyFailsVerification() {
        val signed = AlertCrypto.sign(DemoSigningKeys.MAALSI_DEMO_SEED, payload())
        val otherKey = AlertCrypto.publicKeyFromSeed(AlertCrypto.generateSeed())
        assertFalse(AlertCrypto.verify(otherKey, signed))
    }

    @Test
    fun truncatedSignatureFailsVerification() {
        val signed = AlertCrypto.sign(DemoSigningKeys.MAALSI_DEMO_SEED, payload())
        assertFalse(AlertCrypto.verify(PinnedKeys.MAALSI_PUBLIC_KEY, signed.copy(signature = ByteArray(32))))
    }

    @Test
    fun deviceIdentityKeyGenerationIsDeterministicPerSeed() {
        val seed = AlertCrypto.generateSeed()
        val pub1 = AlertCrypto.publicKeyFromSeed(seed)
        val pub2 = AlertCrypto.publicKeyFromSeed(seed)
        assertEquals(pub1.toList(), pub2.toList())
        assertEquals(32, pub1.size)
    }

    @Test
    fun envelopeRoundtrip() {
        val signed = AlertPayloadCodec.encode(
            AlertCrypto.sign(DemoSigningKeys.MAALSI_DEMO_SEED, payload()),
        )
        val envelope = Envelope.wrap(hops = 2, signedPayload = signed)
        assertEquals(86, envelope.size)
        assertTrue(envelope.size <= 180) // RFC airtime budget
        val (hops, body) = assertNotNull(Envelope.unwrap(envelope))
        assertEquals(2, hops)
        assertEquals(signed.toList(), body.toList())
    }

    @Test
    fun envelopeRejectsBadSize() {
        assertEquals(null, Envelope.unwrap(ByteArray(85)))
    }
}