package com.maalsi.blackout.p2p

/**
 * Signed alert body, version 2 — variable-length, MINIMISED layout
 * (docs/P4A-PLAN.md §1, arbitration 16/12: send the minimum of information
 * to keep frames small on the 20-byte BLE slices).
 *
 * Binary layout (little-endian; optional region present only when the
 * matching flag bit is set):
 * ```
 * offset  size  field
 * 0       1     version = 0x02
 * 1       1     magic   = 0x42
 * 2       8     alertId   u64
 * 10      4     issuedAt  u32 (epoch seconds)
 * 14      2     ttlSec    u16
 * 16      1     severity  u8
 * 17      1     category  u8
 * 18      1     langId    u8 (1 = EN)
 * 19      2     textRef   u16 (template index, 0 = free text)
 * 21      1     flags     u8  (bit0 hasFreeText, bit1 hasDuration)
 * 22      1     revision  u8  (0 = creation; bumped on each admin edit)
 * --- optional region, only when the flag is set ---
 * 23      2     durationMin u16 (if bit1; 0 = not specified on the wire is
 *                                  impossible — absence is the flag itself)
 * 25      2     textLen   u16 (if bit0)
 * 27      M     text      UTF-8 (if bit0)
 * last 64       signature Ed25519 over the full body with the signature
 *                        field zeroed
 * ```
 *
 * Sizes (payload / envelope +3 / chunks at 20 / time at 180 ms per slice):
 * - template only (absolute minimum): 87 o / 90 o / 5 chunks / ~0.9 s
 * - typical (120-char text + duration): 211 o / 214 o / 11 chunks / ~2.0 s
 * - maximum (240-char text + duration): 331 o / 334 o / 17 chunks / ~3.1 s
 *
 * Deliberately NOT in the payload (see plan §1 "Minimisations"):
 * - sender name: resolved from the DHT-lite registry (PRESENCE records) +
 *   the pinned MAALSI key authenticates the origin;
 * - duration: flag-gated, zero bytes when unspecified.
 *
 * The 64-byte Ed25519 signature is the only irreducible overhead (public
 * verification, MAALSI-only signing; a 32-byte HMAC would require a shared
 * secret and break the trust model).
 */
data class AlertV2(
    val alertId: Long,
    val issuedAt: Long,
    val ttlSec: Int,
    val severity: Int,
    val category: Int,
    val langId: Int,
    val textRef: Int,
    val revision: Int,
    /** Expected duration in minutes, or null when not specified (flag bit1). */
    val durationMin: Int?,
    /** Free text, or null for template-only alerts (flag bit0). */
    val text: String?,
    val signature: ByteArray,
) {
    companion object {
        const val VERSION: Int = 0x02
        const val MAGIC: Int = 0x42
        const val SIGNATURE_SIZE: Int = 64

        /** Fixed prefix length: version..revision (offsets 0..22 inclusive). */
        const val FIXED_SIZE: Int = 23

        // flags bits
        const val FLAG_HAS_FREE_TEXT: Int = 0x01
        const val FLAG_HAS_DURATION: Int = 0x02

        /** Minimum encoded size: fixed prefix + signature, nothing optional. */
        const val MIN_SIZE: Int = FIXED_SIZE + SIGNATURE_SIZE // 87

        /** Category code for return-to-normal alerts (auto-resolves active alerts). */
        const val CATEGORY_NORMALIZATION: Int = 3
    }

    val hasFreeText: Boolean get() = text != null
    val hasDuration: Boolean get() = durationMin != null

    /** True when issuedAt + ttlSec has elapsed at [nowEpochSeconds]. */
    fun isExpiredAt(nowEpochSeconds: Long): Boolean =
        nowEpochSeconds > issuedAt + ttlSec

    override fun equals(other: Any?): Boolean =
        this === other || (other is AlertV2 &&
            alertId == other.alertId && issuedAt == other.issuedAt &&
            ttlSec == other.ttlSec && severity == other.severity &&
            category == other.category && langId == other.langId &&
            textRef == other.textRef && revision == other.revision &&
            durationMin == other.durationMin && text == other.text &&
            signature.contentEquals(other.signature))

    override fun hashCode(): Int {
        var result = alertId.hashCode()
        result = 31 * result + (text?.hashCode() ?: 0)
        result = 31 * result + signature.contentHashCode()
        return result
    }
}