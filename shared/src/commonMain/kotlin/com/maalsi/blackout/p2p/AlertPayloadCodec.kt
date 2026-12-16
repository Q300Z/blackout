package com.maalsi.blackout.p2p

/**
 * Binary codec for [AlertPayload] — exactly 85 bytes, little-endian.
 * Pure commonMain: no dependencies, unit-tested roundtrip in AlertPayloadCodecTest.
 */
object AlertPayloadCodec {

    fun encode(payload: AlertPayload): ByteArray {
        val out = ByteArray(AlertPayload.SIGNED_SIZE)
        out[0] = AlertPayload.VERSION.toByte()
        out[1] = AlertPayload.MAGIC.toByte()
        writeU64(out, 2, payload.alertId)
        writeU32(out, 10, payload.issuedAt)
        writeU16(out, 14, payload.ttlSec)
        out[16] = payload.severity.toByte()
        out[17] = payload.category.toByte()
        out[18] = payload.langId.toByte()
        writeU16(out, 19, payload.textRef)
        require(payload.signature.size == AlertPayload.SIGNATURE_SIZE) {
            "signature must be ${AlertPayload.SIGNATURE_SIZE} bytes"
        }
        payload.signature.copyInto(out, 21)
        return out
    }

    /** Decodes exactly [AlertPayload.SIGNED_SIZE] bytes. Throws on bad size/magic/version. */
    fun decode(bytes: ByteArray): AlertPayload {
        require(bytes.size == AlertPayload.SIGNED_SIZE) {
            "expected ${AlertPayload.SIGNED_SIZE} bytes, got ${bytes.size}"
        }
        require(bytes[0] == AlertPayload.VERSION.toByte()) { "bad version ${bytes[0]}" }
        require(bytes[1] == AlertPayload.MAGIC.toByte()) { "bad magic ${bytes[1]}" }
        return AlertPayload(
            alertId = readU64(bytes, 2),
            issuedAt = readU32(bytes, 10).toLong(),
            ttlSec = readU16(bytes, 14),
            severity = bytes[16].toInt() and 0xFF,
            category = bytes[17].toInt() and 0xFF,
            langId = bytes[18].toInt() and 0xFF,
            textRef = readU16(bytes, 19),
            signature = bytes.copyOfRange(21, 85),
        )
    }

    /** The bytes actually signed/verified: full 85 bytes with [21..84] zeroed. */
    fun signableBytes(payload: AlertPayload): ByteArray {
        val out = encode(payload)
        // NB: fill(element, fromIndex, toIndex) — the first arg is the VALUE.
        out.fill(0, 21, 85)
        return out
    }

    // --- little-endian primitives (commonMain, no java.nio) ---

    private fun writeU16(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeU32(out: ByteArray, offset: Int, value: Long) {
        writeU16(out, offset, value.toInt())
        writeU16(out, offset + 2, (value ushr 16).toInt())
    }

    private fun writeU64(out: ByteArray, offset: Int, value: Long) {
        writeU32(out, offset, value and 0xFFFF_FFFF)
        writeU32(out, offset + 4, (value ushr 32) and 0xFFFF_FFFF)
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU32(bytes: ByteArray, offset: Int): Long =
        readU16(bytes, offset).toLong() or (readU16(bytes, offset + 2).toLong() shl 16)

    private fun readU64(bytes: ByteArray, offset: Int): Long =
        readU32(bytes, offset) or (readU32(bytes, offset + 4) shl 32)
}