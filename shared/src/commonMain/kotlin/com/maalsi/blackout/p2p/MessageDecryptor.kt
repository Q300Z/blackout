package com.maalsi.blackout.p2p

/**
 * P4b decryption seam for TYPE_MESSAGE bodies — same pattern as
 * [AlertV2Verifier]: commonMain never sees BouncyCastle. The real
 * implementation (X25519 ECDH → HKDF-SHA256 info `"blackout-dm-v1"` →
 * AES-256-GCM with AAD = msgId) lives in androidMain `MessageCrypto` and
 * is wired into the engine by MeshService.
 *
 * Returns the plaintext on success, **null** on any failure (AEAD tag
 * mismatch — not our message, unknown key, malformed body): the engine
 * discards silently, never surfaces the error.
 */
fun interface MessageDecryptor {
    fun decrypt(msgId: Long, senderPub: ByteArray, body: ByteArray): String?
}