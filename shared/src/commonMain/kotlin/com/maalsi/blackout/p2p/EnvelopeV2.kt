package com.maalsi.blackout.p2p

/**
 * Over-the-air envelope, version 2 (docs/P4A-PLAN.md §1) — replaces the v1
 * `[hop][85-o payload]` layout. Transport-agnostic serialisation: P4a carries
 * it over BLE (fragmented into 20-byte slices), P4c will carry the SAME bytes
 * whole over a Wi-Fi P2P socket (no fragmentation needed).
 *
 * ```
 * 0   1   version u8 = 0x02
 * 1   1   type    u8  (0x01 = ALERT signed body, 0x02 = PRESENCE record,
 *                      0x03 = MESSAGE encrypted body — P4b)
 * 2   1   hop     u8  (relays increment without re-signing)
 * 3   …   body
 * ```
 *
 * The hop counter lives OUTSIDE the signature: relays increment it without
 * re-signing. The v1 one-byte idle beacon (0x00 marker) is gone — PRESENCE
 * records keep the peer list alive instead.
 *
 * No OTA compatibility v1↔v2: the 16-bit service UUID already breaks cross
 * detection, both demo phones are updated together. The v1 [Envelope] and
 * [AlertPayloadCodec] remain in the tree for reference/tests only.
 */
object EnvelopeV2 {
    const val VERSION: Int = 0x02
    const val HEADER_SIZE: Int = 3

    /** Signed alert body ([AlertV2] wire form, signature included). */
    const val TYPE_ALERT: Int = 0x01

    /** Identity handshake ([PresenceRecord] wire form). */
    const val TYPE_PRESENCE: Int = 0x02

    /** Private 1-à-1 message ([MessageBody] wire form, P4b — docs/P4B-PLAN.md §3). */
    const val TYPE_MESSAGE: Int = 0x03

    /** Delivery acknowledgement for a decrypted private message (8-byte msgId LE). */
    const val TYPE_ACK: Int = 0x04

    /** Invitation de connexion Wi-Fi P2P (P4c). */
    const val TYPE_WIFI_INVITE: Int = 0x05

    fun wrap(type: Int, hops: Int, body: ByteArray): ByteArray {
        require(
            type == TYPE_ALERT ||
                type == TYPE_PRESENCE ||
                type == TYPE_MESSAGE ||
                type == TYPE_ACK ||
                type == TYPE_WIFI_INVITE,
        ) {
            "bad envelope type $type"
        }
        require(hops in 0..255) { "bad hop count $hops" }
        val out = ByteArray(HEADER_SIZE + body.size)
        out[0] = VERSION.toByte()
        out[1] = type.toByte()
        out[2] = hops.toByte()
        body.copyInto(out, HEADER_SIZE)
        return out
    }

    /**
     * Parses an envelope. Returns null on unknown version/type or truncation
     * — callers silently drop (malformed input must never display).
     */
    fun unwrap(bytes: ByteArray): EnvelopeV2Body? {
        if (bytes.size < HEADER_SIZE + 1) return null
        if (bytes[0].toInt() and 0xFF != VERSION) return null
        val type = bytes[1].toInt() and 0xFF
        if (
            type != TYPE_ALERT &&
            type != TYPE_PRESENCE &&
            type != TYPE_MESSAGE &&
            type != TYPE_ACK &&
            type != TYPE_WIFI_INVITE
        ) {
            return null
        }
        return EnvelopeV2Body(
            type = type,
            hops = bytes[2].toInt() and 0xFF,
            body = bytes.copyOfRange(HEADER_SIZE, bytes.size),
        )
    }
}

/** A parsed v2 envelope: [type] discriminates the body parser. */
data class EnvelopeV2Body(
    val type: Int,
    val hops: Int,
    val body: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is EnvelopeV2Body &&
            type == other.type && hops == other.hops && body.contentEquals(other.body))

    override fun hashCode(): Int = 31 * type + body.contentHashCode()
}