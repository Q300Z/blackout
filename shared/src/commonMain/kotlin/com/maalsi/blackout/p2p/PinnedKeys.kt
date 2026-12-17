package com.maalsi.blackout.p2p

/**
 * Ed25519 trust anchors and signing helpers.
 *
 * Trust model (RFC): receivers ONLY trust alerts whose Ed25519 signature
 * verifies against the pinned MAALSI public key below. Unsigned / bad-signature
 * messages are dropped, never displayed.
 *
 * The pinned key is the DEV keypair used for the P2 demo (DM-2/DM-3): its
 * private half ships in the app's demo sender (`DemoSigningKeys`, androidMain)
 * so the two demo phones can sign/verify without any server. Production will
 * replace both halves with the real MAALSI key (private half in a hardware
 * keystore / signing service, never in the app).
 */
object PinnedKeys {

    /** MAALSI Ed25519 public key (raw 32 bytes, RFC 8032) — dev/demo anchor. */
    val MAALSI_PUBLIC_KEY: ByteArray = hexToBytes(
        "1d7b2ad1be4c401c0d61290e1426a1aee66d9e8eca55d3a55e0aec2cc603d0f6",
    )

    internal fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        fun digit(c: Char): Int = when (c) {
            in '0'..'9' -> c.code - '0'.code
            in 'a'..'f' -> c.code - 'a'.code + 10
            in 'A'..'F' -> c.code - 'A'.code + 10
            else -> error("invalid hex char '$c'")
        }
        return ByteArray(hex.length / 2) { i ->
            ((digit(hex[i * 2]) shl 4) or digit(hex[i * 2 + 1])).toByte()
        }
    }

    internal fun bytesToHex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(digits[v ushr 4]).append(digits[v and 0x0F])
        }
        return out.toString()
    }
}

/** Signature verification contract (androidMain impl: BouncyCastle Ed25519). */
fun interface AlertVerifier {
    /** True iff [payload]'s signature verifies against the pinned MAALSI key. */
    fun verify(payload: AlertPayload): Boolean
}

/**
 * v2 verification contract (P4a): same trust model — the [AlertV2] body's
 * Ed25519 signature must verify against the pinned MAALSI public key.
 * androidMain impl: [DemoSigningKeys.PINNED_V2_VERIFIER] via BouncyCastle.
 */
fun interface AlertV2Verifier {
    fun verify(payload: AlertV2): Boolean
}