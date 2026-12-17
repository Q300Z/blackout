package com.maalsi.blackout.p2p

/**
 * P4b device fingerprint (docs/P4B-PLAN.md §1): first 4 bytes of
 * SHA-256(publicKey) as lowercase hex (8 chars) — the stable display
 * identity of an X25519 key (the BLE deviceId is a rotating RPA). Trust
 * model: TOFU (trust on first use).
 */
fun x25519Fingerprint(publicKey: ByteArray): String {
    require(publicKey.size == PresenceRecord.X25519_PUB_SIZE) {
        "bad x25519 pub size ${publicKey.size}"
    }
    return sha256Bytes(publicKey).take(4)
        .joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) }
}
