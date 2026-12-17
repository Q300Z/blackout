package com.maalsi.blackout.p2p

/**
 * PRESENCE record (envelope type 0x02) — the identity handshake that feeds
 * the DHT-lite [PeerRegistry] (docs/P4A-PLAN.md §4).
 *
 * Binary layout (little-endian). Three formats, discriminated STRICTLY by
 * encoded size (no flag byte — [decode] stays strict):
 * ```
 * 0   1   nameLen u8 (≤ 32)
 * 1   N   name    UTF-8
 * 1+N 1   role    u8 (0 = user, 1 = admin)
 * 2+N 1   versionMajor u8
 * 3+N 1   versionMinor u8
 * 4+N 1   versionPatch u8
 * [5+N 32  x25519Pub — legacy-P4b format]
 * [base+32 … v2 SIGNED format (x25519Pub mandatory here):
 *  base+32  32  x25519Pub
 *  base+64  4   timestampSec u32 LE (signing freshness)
 *  base+68  32  pubKeyEd25519 (raw 32 bytes)
 *  base+100 64  signature     (Ed25519 over [signaturePayload])
 * ```
 * Sizes: `base` (legacy, no key) · `base+32` (legacy + X25519 key) ·
 * `base+132` (v2 signed: X25519 + timestamp + Ed25519 key + signature).
 *
 * Security model (security fix #1): a v2 record carries an Ed25519 signature
 * over [signaturePayload]; verifiers mark the peer "verified" when it checks
 * out, "unverified" otherwise — a legacy (unsigned) record is still ACCEPTED
 * (display-hint name, TOFU pinning in PeerKeyStore stays the fallback) and
 * simply never claims verification. This keeps mixed-version meshes working
 * while surfacing key substitution in the UI.
 *
 * With a 12-char name this is ~20 bytes → envelope 23 bytes → ONE 20-byte
 * slice when nameLen ≤ 13, two slices otherwise. Emitted every 15 s (replaces
 * the v1 one-byte idle beacon) and on unknown-peer discovery.
 */
data class PresenceRecord(
    val name: String,
    val role: Int,
    val versionMajor: Int,
    val versionMinor: Int,
    val versionPatch: Int,
    /** P4b: X25519 public key (32 bytes) advertised for private messaging. */
    val x25519Pub: ByteArray? = null,
    /**
     * Security fix #1: Ed25519 public key (raw 32 bytes) advertised in v2
     * records; together with [signature] and [timestampSec] it lets peers
     * verify the record was produced by this identity's key holder.
     */
    val pubKeyEd25519: ByteArray? = null,
    /** Ed25519 signature (64 bytes) over [signaturePayload]; v2 records only. */
    val signature: ByteArray? = null,
    /** Signing timestamp (seconds, u32 LE on the wire); v2 records only. */
    val timestampSec: Long? = null,
) {
    companion object {
        const val MAX_NAME_LEN: Int = 32

        /** Size of the X25519 public key appended in P4b records. */
        const val X25519_PUB_SIZE: Int = 32

        /** Security fix #1: v2 signed-record component sizes. */
        const val TIMESTAMP_SIZE: Int = 4
        const val ED25519_PUB_SIZE: Int = 32
        const val SIGNATURE_SIZE: Int = 64

        /** v2 tail appended after the legacy X25519 key: ts + ed25519Pub + sig. */
        const val V2_EXTRA_SIZE: Int = TIMESTAMP_SIZE + ED25519_PUB_SIZE + SIGNATURE_SIZE

        const val ROLE_USER: Int = 0
        const val ROLE_ADMIN: Int = 1

        /** Domain-separation prefix for the signed payload (v2 records). */
        private const val SIGNATURE_DOMAIN = "MAALSI-PRESENCE-V2\n"

        /**
         * Canonical bytes signed in v2 records: domain prefix + name + role +
         * app version + X25519 key + timestamp + Ed25519 key. Deterministic
         * layout (fixed-width fields except the name) so any verifier rebuilds
         * exactly the same bytes.
         */
        fun signaturePayload(record: PresenceRecord): ByteArray {
            val nameBytes = record.name.encodeToByteArray()
            val x25519 = requireNotNull(record.x25519Pub) { "v2 signature requires x25519Pub" }
            val ed = requireNotNull(record.pubKeyEd25519) { "v2 signature requires pubKeyEd25519" }
            val ts = requireNotNull(record.timestampSec) { "v2 signature requires timestampSec" }
            val domain = SIGNATURE_DOMAIN.encodeToByteArray()
            return ByteArray(
                domain.size + 1 + nameBytes.size + 4 + x25519.size + ed.size + TIMESTAMP_SIZE,
            ).also { out ->
                var o = 0
                domain.copyInto(out, o); o += domain.size
                out[o++] = nameBytes.size.toByte()
                nameBytes.copyInto(out, o); o += nameBytes.size
                out[o++] = record.role.toByte()
                out[o++] = record.versionMajor.toByte()
                out[o++] = record.versionMinor.toByte()
                out[o] = record.versionPatch.toByte(); o += 1
                x25519.copyInto(out, o); o += x25519.size
                ed.copyInto(out, o); o += ed.size
                // Timestamp LAST, u32 LE (bounds checked by [encode]).
                var t = ts
                repeat(TIMESTAMP_SIZE) { i ->
                    out[o + i] = (t and 0xFF).toByte()
                    t = t ushr 8
                }
            }
        }

        /** Exact encoded size of [record]. */
        fun encodedSize(record: PresenceRecord): Int {
            val nameBytes = record.name.encodeToByteArray()
            require(nameBytes.size in 0..MAX_NAME_LEN) { "name too long (${nameBytes.size} bytes)" }
            val signed = record.pubKeyEd25519 != null
            if (signed) {
                // v2: X25519 key mandatory + full signature bundle.
                require(record.x25519Pub != null && record.x25519Pub.size == X25519_PUB_SIZE) {
                    "v2 presence requires a 32-byte x25519Pub"
                }
                require(record.pubKeyEd25519.size == ED25519_PUB_SIZE) { "bad pubKeyEd25519 size" }
                require(record.signature != null && record.signature.size == SIGNATURE_SIZE) {
                    "v2 presence requires a 64-byte signature"
                }
                require(record.timestampSec != null && record.timestampSec!! in 0..0xFFFF_FFFFL) {
                    "v2 presence requires a u32 timestampSec"
                }
                return 1 + nameBytes.size + 4 + X25519_PUB_SIZE + V2_EXTRA_SIZE
            }
            val keyExtra = if (record.x25519Pub != null) {
                require(record.x25519Pub.size == X25519_PUB_SIZE) { "bad x25519Pub size" }
                X25519_PUB_SIZE
            } else 0
            return 1 + nameBytes.size + 4 + keyExtra
        }

        fun encode(record: PresenceRecord): ByteArray {
            val nameBytes = record.name.encodeToByteArray()
            require(nameBytes.size in 0..MAX_NAME_LEN) { "name too long (${nameBytes.size} bytes)" }
            val out = ByteArray(encodedSize(record))
            out[0] = nameBytes.size.toByte()
            nameBytes.copyInto(out, 1)
            var offset = 1 + nameBytes.size
            out[offset++] = record.role.toByte()
            out[offset++] = record.versionMajor.toByte()
            out[offset++] = record.versionMinor.toByte()
            out[offset++] = record.versionPatch.toByte()
            record.x25519Pub?.copyInto(out, offset)
            offset += X25519_PUB_SIZE
            record.pubKeyEd25519?.let { ed ->
                var ts = record.timestampSec ?: 0
                repeat(TIMESTAMP_SIZE) { i ->
                    out[offset + i] = (ts and 0xFF).toByte()
                    ts = ts ushr 8
                }
                ed.copyInto(out, offset + TIMESTAMP_SIZE)
                record.signature!!.copyInto(out, offset + TIMESTAMP_SIZE + ED25519_PUB_SIZE)
            }
            return out
        }

        /** Throws [IllegalArgumentException] on bad length/consistency. */
        fun decode(bytes: ByteArray): PresenceRecord {
            require(bytes.size >= 5) { "presence record too short: ${bytes.size}" }
            val nameLen = bytes[0].toInt() and 0xFF
            require(nameLen in 1..MAX_NAME_LEN) { "bad nameLen $nameLen" }
            val base = 1 + nameLen + 4
            val signed = bytes.size == base + X25519_PUB_SIZE + V2_EXTRA_SIZE
            require(
                bytes.size == base ||
                    bytes.size == base + X25519_PUB_SIZE ||
                    signed,
            ) {
                "presence size inconsistent: ${bytes.size} for nameLen $nameLen"
            }
            val name = bytes.decodeToString(1, 1 + nameLen)
            val offset = 1 + nameLen
            val x25519 = when {
                signed -> bytes.copyOfRange(base, base + X25519_PUB_SIZE)
                bytes.size == base + X25519_PUB_SIZE -> bytes.copyOfRange(base, base + X25519_PUB_SIZE)
                else -> null
            }
            var ed25519: ByteArray? = null
            var signature: ByteArray? = null
            var timestampSec: Long? = null
            if (signed) {
                var ts = 0L
                repeat(TIMESTAMP_SIZE) { i -> ts = ts or ((bytes[base + X25519_PUB_SIZE + i].toLong() and 0xFF) shl (8 * i)) }
                timestampSec = ts
                ed25519 = bytes.copyOfRange(base + X25519_PUB_SIZE + TIMESTAMP_SIZE, base + X25519_PUB_SIZE + TIMESTAMP_SIZE + ED25519_PUB_SIZE)
                signature = bytes.copyOfRange(base + X25519_PUB_SIZE + V2_EXTRA_SIZE - SIGNATURE_SIZE, bytes.size)
            }
            return PresenceRecord(
                name = name,
                role = bytes[offset].toInt() and 0xFF,
                versionMajor = bytes[offset + 1].toInt() and 0xFF,
                versionMinor = bytes[offset + 2].toInt() and 0xFF,
                versionPatch = bytes[offset + 3].toInt() and 0xFF,
                x25519Pub = x25519,
                pubKeyEd25519 = ed25519,
                signature = signature,
                timestampSec = timestampSec,
            )
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is PresenceRecord &&
            name == other.name && role == other.role &&
            versionMajor == other.versionMajor && versionMinor == other.versionMinor &&
            versionPatch == other.versionPatch &&
            x25519Pub.contentEquals(other.x25519Pub) &&
            pubKeyEd25519.contentEquals(other.pubKeyEd25519) &&
            signature.contentEquals(other.signature) &&
            timestampSec == other.timestampSec)

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + role
        result = 31 * result + versionMajor
        result = 31 * result + versionMinor
        result = 31 * result + versionPatch
        result = 31 * result + (x25519Pub?.contentHashCode() ?: 0)
        result = 31 * result + (pubKeyEd25519?.contentHashCode() ?: 0)
        result = 31 * result + (signature?.contentHashCode() ?: 0)
        result = 31 * result + (timestampSec?.hashCode() ?: 0)
        return result
    }
}