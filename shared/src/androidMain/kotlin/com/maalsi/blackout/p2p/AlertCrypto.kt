package com.maalsi.blackout.p2p

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.SecureRandom

/**
 * Ed25519 via BouncyCastle (bcprov-jdk18on) — androidMain only.
 * The signature covers [AlertPayloadCodec.signableBytes]: the full 85-byte
 * body with the signature field zeroed.
 */
object AlertCrypto {

    fun generateSeed(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }

    /** Raw 32-byte Ed25519 public key derived from a 32-byte seed. */
    fun publicKeyFromSeed(seed: ByteArray): ByteArray =
        Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    /** Fill [payload.signature] with a valid Ed25519 signature (seed = private key). */
    fun sign(seed: ByteArray, payload: AlertPayload): AlertPayload {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
        val body = AlertPayloadCodec.signableBytes(payload)
        signer.update(body, 0, body.size)
        return payload.copy(signature = signer.generateSignature())
    }

    /** v2 (P4a): sign a variable-length [AlertV2] the same way. */
    fun signV2(seed: ByteArray, payload: AlertV2): AlertV2 {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
        val body = AlertV2Codec.signableBytes(payload)
        signer.update(body, 0, body.size)
        return payload.copy(signature = signer.generateSignature())
    }

    /** True iff the payload signature verifies against [publicKey] (raw 32 bytes). */
    fun verify(publicKey: ByteArray, payload: AlertPayload): Boolean {
        if (payload.signature.size != AlertPayload.SIGNATURE_SIZE) return false
        return try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            val body = AlertPayloadCodec.signableBytes(payload)
            signer.update(body, 0, body.size)
            signer.verifySignature(payload.signature)
        } catch (_: Exception) {
            false // malformed key/sig → untrusted, never displayed
        }
    }

    /**
     * Security fix #1: raw-byte Ed25519 signing — used for v2 PRESENCE
     * records (the canonical payload comes from [PresenceRecord.signaturePayload]).
     */
    fun signRaw(seed: ByteArray, payload: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
        signer.update(payload, 0, payload.size)
        return signer.generateSignature()
    }

    /** Security fix #1: raw-byte Ed25519 verification (false on any malformed input). */
    fun verifyRaw(publicKey: ByteArray, payload: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != 64) return false
        return try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            signer.update(payload, 0, payload.size)
            signer.verifySignature(signature)
        } catch (_: Exception) {
            false // malformed key/sig → unverified, never dropped
        }
    }

    /** v2 (P4a): verify a variable-length [AlertV2] against [publicKey]. */
    fun verifyV2(publicKey: ByteArray, payload: AlertV2): Boolean {
        if (payload.signature.size != AlertV2.SIGNATURE_SIZE) return false
        return try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            val body = AlertV2Codec.signableBytes(payload)
            signer.update(body, 0, body.size)
            signer.verifySignature(payload.signature)
        } catch (_: Exception) {
            false // malformed key/sig → untrusted, never displayed
        }
    }
}

/**
 * Dev/demo signing key for the "MAALSI" sender section (DM-2/DM-3).
 *
 * DEV-ONLY: the private half of the pinned demo keypair (see PinnedKeys) ships
 * in the app so two demo phones can sign/verify without any server. Production
 * replaces it with a hardware-keystore / signing-service key and drops this
 * constant. Do not reuse this seed for anything real.
 */
object DemoSigningKeys {
    /** RFC 8032 seed of the pinned MAALSI demo keypair. */
    val MAALSI_DEMO_SEED: ByteArray = PinnedKeys.hexToBytes(
        "fa96713f4fc4fbe70fafd2c07f794495b6c07e5e0282c21b97384cf6e2a70f49",
    )

    /** Verifier wired to the pinned MAALSI key — the only trust anchor. */
    val PINNED_VERIFIER: AlertVerifier = AlertVerifier { payload ->
        AlertCrypto.verify(PinnedKeys.MAALSI_PUBLIC_KEY, payload)
    }

    /** v2 (P4a) verifier wired to the same pinned MAALSI key. */
    val PINNED_V2_VERIFIER: AlertV2Verifier = AlertV2Verifier { payload ->
        AlertCrypto.verifyV2(PinnedKeys.MAALSI_PUBLIC_KEY, payload)
    }
}