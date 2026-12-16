package com.maalsi.blackout.p2p

/**
 * Signed alert body — the 85-byte P2P contract (see p2p/README.md).
 *
 * Binary layout (little-endian, RFC-validated envelope):
 * ```
 * offset  size  field
 * 0       1     version (0x01)
 * 1       1     magic   (0x42)
 * 2       8     alertId   u64
 * 10      4     issuedAt  u32 (epoch seconds)
 * 14      2     ttlSec    u16
 * 16      1     severity  u8
 * 17      1     category  u8
 * 18      1     langId    u8   (1 = EN, 2 = FR reserved for P3)
 * 19      2     textRef   u16 (index into AlertTemplates)
 * 21      64    signature Ed25519 over the full 85 bytes with [21..84] zeroed
 * ```
 * Total: 85 bytes. The signature covers the whole body (signature field
 * zeroed), so any field tampering invalidates it.
 */
data class AlertPayload(
    val alertId: Long,
    val issuedAt: Long,
    val ttlSec: Int,
    val severity: Int,
    val category: Int,
    val langId: Int,
    val textRef: Int,
    val signature: ByteArray,
) {
    companion object {
        const val VERSION: Int = 0x01
        const val MAGIC: Int = 0x42
        const val SIGNED_SIZE: Int = 85
        const val SIGNATURE_SIZE: Int = 64
    }

    /** True when issuedAt + ttlSec has elapsed at [nowEpochSeconds]. */
    fun isExpiredAt(nowEpochSeconds: Long): Boolean =
        nowEpochSeconds > issuedAt + ttlSec

    override fun equals(other: Any?): Boolean =
        this === other || (other is AlertPayload &&
            alertId == other.alertId && issuedAt == other.issuedAt &&
            ttlSec == other.ttlSec && severity == other.severity &&
            category == other.category && langId == other.langId &&
            textRef == other.textRef && signature.contentEquals(other.signature))

    override fun hashCode(): Int = alertId.hashCode() * 31 + signature.contentHashCode()
}