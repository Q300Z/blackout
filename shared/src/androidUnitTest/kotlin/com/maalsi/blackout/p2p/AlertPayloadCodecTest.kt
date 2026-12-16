package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AlertPayloadCodecTest {

    private fun sample(): AlertPayload = AlertPayload(
        alertId = 0x0102_0304_0506_0708uL.toLong(),
        issuedAt = 1_765_000_000,
        ttlSec = 21_600,
        severity = 2,
        category = 1,
        langId = 1,
        textRef = 3,
        signature = ByteArray(64) { (it * 7 % 251).toByte() },
    )

    @Test
    fun roundtrip() {
        val original = sample()
        val decoded = AlertPayloadCodec.decode(AlertPayloadCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun encodedSizeIsExactly85Bytes() {
        assertEquals(85, AlertPayloadCodec.encode(sample()).size)
    }

    @Test
    fun littleEndianLayout() {
        val bytes = AlertPayloadCodec.encode(sample())
        assertEquals(0x01, bytes[0].toInt()) // version
        assertEquals(0x42, bytes[1].toInt()) // magic
        // alertId u64 LE at offset 2: 0x08 at [2], 0x07 at [3] …
        assertEquals(0x08, bytes[2].toInt() and 0xFF)
        assertEquals(0x07, bytes[3].toInt() and 0xFF)
        // ttlSec 21600 = 0x5460 LE at offset 14: low byte first.
        assertEquals(0x60, bytes[14].toInt() and 0xFF)
        assertEquals(0x54, bytes[15].toInt() and 0xFF)
    }

    @Test
    fun wrongSizeThrows() {
        assertFailsWith<IllegalArgumentException> {
            AlertPayloadCodec.decode(ByteArray(84))
        }
    }

    @Test
    fun badMagicThrows() {
        val bytes = AlertPayloadCodec.encode(sample())
        bytes[1] = 0x00
        assertFailsWith<IllegalArgumentException> { AlertPayloadCodec.decode(bytes) }
    }

    @Test
    fun badVersionThrows() {
        val bytes = AlertPayloadCodec.encode(sample())
        bytes[0] = 0x09
        assertFailsWith<IllegalArgumentException> { AlertPayloadCodec.decode(bytes) }
    }

    @Test
    fun signableBytesZeroesSignatureField() {
        val bytes = AlertPayloadCodec.signableBytes(sample())
        assertTrue(bytes.copyOfRange(21, 85).all { it == 0.toByte() })
    }
}