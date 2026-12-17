package com.maalsi.blackout.p2p

/**
 * SHA-256 of [bytes] — platform implementation (androidMain: MessageDigest).
 *
 * NB: kept expect-only (no regular top-level declarations) so this file does
 * not emit a JVM facade that would clash with androidMain/Sha256.kt.
 * [x25519Fingerprint] lives in Fingerprint.kt instead.
 */
internal expect fun sha256Bytes(bytes: ByteArray): ByteArray