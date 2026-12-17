package com.maalsi.blackout.p2p

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.SecureRandom

/**
 * P4b private-message crypto (docs/P4B-PLAN.md §1/§3) — androidMain only,
 * BouncyCastle light API (same family as [AlertCrypto], no JCE provider
 * registration).
 *
 * Per message: `sharedSecret = X25519(senderPub, recipientPriv)` →
 * `aesKey = HKDF-SHA256(sharedSecret, info = "blackout-dm-v1", L = 32)`
 * (no salt) → AES-256-GCM with **AAD = msgId (8 o LE)** binding the id to
 * the ciphertext. No Ed25519 signature by default: the AEAD under a two-party
 * shared secret already authenticates against third parties (minimal-frame
 * constraint). No forward secrecy — static-static ECDH, accepted for the demo.
 */
object MessageCrypto {

    /** HKDF info string — P4b wire compatibility. */
    const val HKDF_INFO: String = "blackout-dm-v1"

    private const val AES_KEY_BYTES = 32
    // Must match MessageBody.TAG_SIZE (16 bytes): the wire format reserves a
    // 128-bit GCM tag. 96 bits here would emit a 12-byte tag, and the trailing
    // 4 zero bytes of the tag field would corrupt every decryption.
    private const val GCM_TAG_BITS = 128
    private const val NONCE_SIZE = 12

    /** Fresh X25519 keypair: (private 32 o, public 32 o), raw encoded. */
    fun generateKeyPair(): Pair<ByteArray, ByteArray> {
        val priv = X25519PrivateKeyParameters(SecureRandom())
        return priv.encoded to priv.generatePublicKey().encoded
    }

    /** Raw 32-byte X25519 public key from a raw 32-byte private key. */
    fun publicKeyFromPrivate(privateKey: ByteArray): ByteArray =
        X25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded

    /**
     * Encrypt [plaintext] for [recipientPub] under [msgId] (AAD) with a fresh
     * random nonce, and return the full [MessageBody] wire form
     * (`[msgId][senderPub][nonce][ct][tag]`) ready for
     * [GossipEngine.sendMessage].
     */
    fun encrypt(privateKey: ByteArray, recipientPub: ByteArray, msgId: Long, plaintext: String): ByteArray {
        val senderPub = publicKeyFromPrivate(privateKey)
        val nonce = ByteArray(NONCE_SIZE).also { SecureRandom().nextBytes(it) }
        val plain = plaintext.encodeToByteArray()
        val cipher = GCMBlockCipher(AESEngine())
        cipher.init(
            true,
            AEADParameters(KeyParameter(deriveKey(sharedSecret(privateKey, recipientPub))), GCM_TAG_BITS, nonce, msgIdBytes(msgId)),
        )
        // BC light API: processBytes emits block-aligned ciphertext, doFinal
        // flushes the remainder AND appends the GCM tag to the output.
        val out = ByteArray(plain.size + MessageBody.TAG_SIZE)
        var len = cipher.processBytes(plain, 0, plain.size, out, 0)
        len += cipher.doFinal(out, len) // len == plain.size + TAG_SIZE
        return MessageBody.encode(
            MessageBody(
                msgId = msgId,
                senderPub = senderPub,
                nonce = nonce,
                ciphertext = out.copyOfRange(0, plain.size),
                tag = out.copyOfRange(plain.size, plain.size + MessageBody.TAG_SIZE),
            ),
        )
    }

    /**
     * Decrypt a [MessageBody] wire form with [privateKey] against [senderPub].
     * Returns the plaintext, or **null** on any failure (AEAD tag mismatch =
     * not our message, bad key, malformed body) — the engine discards
     * silently, so a null here is normal traffic, not an error.
     */
    fun decrypt(privateKey: ByteArray, senderPub: ByteArray, body: ByteArray): String? = try {
        val msg = MessageBody.decode(body)
        // BC expects ciphertext||tag as input when decrypting; doFinal
        // verifies the tag against the last MAC_SIZE bytes (throws on mismatch).
        val ctWithTag = msg.ciphertext + msg.tag
        val cipher = GCMBlockCipher(AESEngine())
        cipher.init(
            false,
            AEADParameters(KeyParameter(deriveKey(sharedSecret(privateKey, senderPub))), GCM_TAG_BITS, msg.nonce, msgIdBytes(msg.msgId)),
        )
        val out = ByteArray(msg.ciphertext.size)
        var len = cipher.processBytes(ctWithTag, 0, ctWithTag.size, out, 0)
        len += cipher.doFinal(out, len)
        out.decodeToString(0, len)
    } catch (_: Exception) {
        null
    }

    /** X25519(senderPriv, peerPub) — symmetric: both sides derive the same secret. */
    private fun sharedSecret(privateKey: ByteArray, peerPub: ByteArray): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey, 0))
        val out = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(peerPub, 0), out, 0)
        return out
    }

    private fun deriveKey(sharedSecret: ByteArray): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(
            HKDFParameters(
                ByteArray(32), // salt = HashLen zeros — RFC 5869 §2.2 default (no salt supplied)
                sharedSecret,
                HKDF_INFO.encodeToByteArray(),
            ),
        )
        val key = ByteArray(AES_KEY_BYTES)
        hkdf.generateBytes(key, 0, AES_KEY_BYTES)
        return key
    }

    /** msgId as 8-byte little-endian — the GCM AAD (anti-substitution binding). */
    private fun msgIdBytes(msgId: Long): ByteArray {
        val out = ByteArray(8)
        var v = msgId
        for (i in 0 until 8) {
            out[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
        return out
    }
}