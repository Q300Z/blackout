package com.maalsi.blackout.p2p

/**
 * Binary codec for [AlertV2] — variable length, little-endian.
 * Pure commonMain, unit-tested roundtrip in AlertV2CodecTest.
 *
 * The signature covers the whole encoded body with the trailing 64 bytes
 * zeroed ([signableBytes]); any field tampering invalidates it.
 */
object AlertV2Codec {

    /** Encoded length of [payload]. */
    fun encodedSize(payload: AlertV2): Int {
        var size = AlertV2.FIXED_SIZE + AlertV2.SIGNATURE_SIZE
        if (payload.durationMin != null) size += 2
        payload.text?.let { size += 2 + it.encodeToByteArray().size }
        return size
    }

    fun encode(payload: AlertV2): ByteArray {
        val textBytes = payload.text?.encodeToByteArray()
        val size = encodedSize(payload)
        val out = ByteArray(size)
        out[0] = AlertV2.VERSION.toByte()
        out[1] = AlertV2.MAGIC.toByte()
        writeU64(out, 2, payload.alertId)
        writeU32(out, 10, payload.issuedAt)
        writeU16(out, 14, payload.ttlSec)
        out[16] = payload.severity.toByte()
        out[17] = payload.category.toByte()
        out[18] = payload.langId.toByte()
        writeU16(out, 19, payload.textRef)
        var flags = 0
        if (textBytes != null) flags = flags or AlertV2.FLAG_HAS_FREE_TEXT
        if (payload.durationMin != null) flags = flags or AlertV2.FLAG_HAS_DURATION
        out[21] = flags.toByte()
        require(payload.revision in 0..0xFF) { "revision out of u8 range" }
        out[22] = payload.revision.toByte()

        var offset = AlertV2.FIXED_SIZE
        if (payload.durationMin != null) {
            require(payload.durationMin in 1..0xFFFF) { "durationMin out of u16 range" }
            writeU16(out, offset, payload.durationMin)
            offset += 2
        }
        if (textBytes != null) {
            require(textBytes.size in 0..0xFFFF) { "text too large" }
            writeU16(out, offset, textBytes.size)
            offset += 2
            textBytes.copyInto(out, offset)
            offset += textBytes.size
        }
        require(payload.signature.size == AlertV2.SIGNATURE_SIZE) {
            "signature must be ${AlertV2.SIGNATURE_SIZE} bytes"
        }
        payload.signature.copyInto(out, offset)
        return out
    }

    /**
     * Decodes a v2 body. Throws [IllegalArgumentException] on bad
     * version/magic/length/consistency — callers must treat any throw as
     * "malformed, drop".
     */
    fun decode(bytes: ByteArray): AlertV2 {
        require(bytes.size >= AlertV2.MIN_SIZE) {
            "too short for v2 payload: ${bytes.size}"
        }
        require(bytes[0] == AlertV2.VERSION.toByte()) { "bad version ${bytes[0]}" }
        require(bytes[1] == AlertV2.MAGIC.toByte()) { "bad magic ${bytes[1]}" }
        val flags = bytes[21].toInt() and 0xFF
        val signatureOffset = bytes.size - AlertV2.SIGNATURE_SIZE

        var offset = AlertV2.FIXED_SIZE
        var durationMin: Int? = null
        if (flags and AlertV2.FLAG_HAS_DURATION != 0) {
            require(offset + 2 <= signatureOffset) { "durationMin overruns body" }
            durationMin = readU16(bytes, offset)
            offset += 2
        }
        var text: String? = null
        if (flags and AlertV2.FLAG_HAS_FREE_TEXT != 0) {
            require(offset + 2 <= signatureOffset) { "textLen overruns body" }
            val textLen = readU16(bytes, offset)
            offset += 2
            require(offset + textLen == signatureOffset) {
                "text length ${textLen} inconsistent with body size ${bytes.size}"
            }
            text = bytes.decodeToString(offset, offset + textLen)
            offset += textLen
        }
        require(offset == signatureOffset) { "trailing garbage before signature" }

        return AlertV2(
            alertId = readU64(bytes, 2),
            issuedAt = readU32(bytes, 10),
            ttlSec = readU16(bytes, 14),
            severity = bytes[16].toInt() and 0xFF,
            category = bytes[17].toInt() and 0xFF,
            langId = bytes[18].toInt() and 0xFF,
            textRef = readU16(bytes, 19),
            revision = bytes[22].toInt() and 0xFF,
            durationMin = durationMin,
            text = text,
            signature = bytes.copyOfRange(signatureOffset, bytes.size),
        )
    }

    /** The bytes actually signed/verified: full body with the signature zeroed. */
    fun signableBytes(payload: AlertV2): ByteArray {
        val out = encode(payload)
        // NB: fill(element, fromIndex, toIndex) — the first arg is the VALUE.
        out.fill(0, out.size - AlertV2.SIGNATURE_SIZE, out.size)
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