package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end crypto tests for P4b private messaging (androidMain
 * [MessageCrypto]: X25519 ECDH → HKDF-SHA256 → AES-256-GCM with AAD =
 * msgId). BouncyCastle is available in androidUnitTest (same as
 * AlertCryptoTest).
 */
class MessageCryptoTest {

    // NB: destructuring declarations are not allowed on class properties —
    // keep the pairs and expose the halves as separate properties.
    private val aliceKeyPair = MessageCrypto.generateKeyPair()
    private val alicePriv = aliceKeyPair.first
    private val alicePub = aliceKeyPair.second
    private val bobKeyPair = MessageCrypto.generateKeyPair()
    private val bobPriv = bobKeyPair.first
    private val bobPub = bobKeyPair.second

    @Test
    fun generateKeyPairReturnsFreshDistinctPairs() {
        val (priv1, pub1) = MessageCrypto.generateKeyPair()
        val (priv2, pub2) = MessageCrypto.generateKeyPair()
        assertEquals(32, priv1.size)
        assertEquals(32, pub1.size)
        assertEquals(32, priv2.size)
        assertEquals(32, pub2.size)
        assertFalse(priv1.contentEquals(priv2), "two keypairs must differ")
        assertFalse(pub1.contentEquals(pub2))
        // Sanity: a private key never equals a public key.
        assertFalse(priv1.contentEquals(pub1))
    }

    @Test
    fun publicKeyFromPrivateMatchesTheGeneratedPair() {
        val (priv, pub) = MessageCrypto.generateKeyPair()
        assertTrue(MessageCrypto.publicKeyFromPrivate(priv).contentEquals(pub))
    }

    @Test
    fun roundTripCarriesPlaintextAndBindsMsgIdAndSender() {
        val msgId = 0x1122334455667788L
        val text = "coucou — ça casse ?"
        val body = MessageCrypto.encrypt(alicePriv, bobPub, msgId, text)

        // The wire body carries the msgId and the sender's public key.
        val decoded = MessageBody.decode(body)
        assertEquals(msgId, decoded.msgId)
        assertTrue(decoded.senderPub.contentEquals(alicePub))

        // Bob decrypts with his private key + Alice's public key.
        assertEquals(text, MessageCrypto.decrypt(bobPriv, alicePub, body))
    }

    @Test
    fun emptyTextRoundTrips() {
        val body = MessageCrypto.encrypt(alicePriv, bobPub, 7L, "")
        assertEquals("", MessageCrypto.decrypt(bobPriv, alicePub, body))
    }

    @Test
    fun longUnicodeTextRoundTrips() {
        // Multi-byte UTF-8 (accents, emoji) + repeated to exceed one AES block.
        val text = "🚨 Blackout ! Réunion à 20h — prévoyez lampes + radio 🔦 ".repeat(50)
        val body = MessageCrypto.encrypt(alicePriv, bobPub, 99L, text)
        assertEquals(text, MessageCrypto.decrypt(bobPriv, alicePub, body))
    }

    @Test
    fun tamperedCiphertextDecryptsToNullWithoutThrowing() {
        val body = MessageCrypto.encrypt(alicePriv, bobPub, 5L, "alterez-moi")
        val tampered = body.copyOf()
        // Flip one byte inside the ciphertext region (offset HEADER_SIZE).
        tampered[MessageBody.HEADER_SIZE] = (tampered[MessageBody.HEADER_SIZE] + 1).toByte()
        assertNull(MessageCrypto.decrypt(bobPriv, alicePub, tampered))
    }

    @Test
    fun tamperedTagDecryptsToNullWithoutThrowing() {
        val body = MessageCrypto.encrypt(alicePriv, bobPub, 5L, "intact payload")
        val tampered = body.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1] + 1).toByte()
        assertNull(MessageCrypto.decrypt(bobPriv, alicePub, tampered))
    }

    @Test
    fun wrongRecipientPrivateKeyDecryptsToNull() {
        val (evePriv, _) = MessageCrypto.generateKeyPair()
        val body = MessageCrypto.encrypt(alicePriv, bobPub, 5L, "for bob only")
        assertNull(MessageCrypto.decrypt(evePriv, alicePub, body))
    }

    @Test
    fun msgIdIsBoundAsAadSoReEncodingFails() {
        val body = MessageCrypto.encrypt(alicePriv, bobPub, 42L, "bound id")
        // Same ciphertext but msgId+1 in the header → AAD mismatch → tag fails.
        val msg = MessageBody.decode(body)
        val reencoded = MessageBody.encode(msg.copy(msgId = msg.msgId + 1))
        assertNull(MessageCrypto.decrypt(bobPriv, alicePub, reencoded))
    }

    @Test
    fun garbageInputReturnsNullWithoutThrowing() {
        // Too short for a valid body.
        assertNull(MessageCrypto.decrypt(bobPriv, alicePub, ByteArray(10)))
        // ≥ MIN_SIZE but random bytes: decode passes, GCM must reject.
        val junk = ByteArray(MessageBody.MIN_SIZE + 5) { ((it * 7 + 3) and 0xFF).toByte() }
        assertNull(MessageCrypto.decrypt(bobPriv, alicePub, junk))
    }

    @Test
    fun twoEncryptionsUseDistinctNoncesAndBothDecrypt() {
        val body1 = MessageCrypto.encrypt(alicePriv, bobPub, 42L, "same text")
        val body2 = MessageCrypto.encrypt(alicePriv, bobPub, 42L, "same text")
        val msg1 = MessageBody.decode(body1)
        val msg2 = MessageBody.decode(body2)
        assertFalse(msg1.nonce.contentEquals(msg2.nonce), "nonce must be random per message")
        assertEquals("same text", MessageCrypto.decrypt(bobPriv, alicePub, body1))
        assertEquals("same text", MessageCrypto.decrypt(bobPriv, alicePub, body2))
    }
}