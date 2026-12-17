package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Binary codec roundtrip for [AlertV2] (P4a envelope body, docs/P4A-PLAN.md §2). */
class AlertV2CodecTest {

    private fun payload(
        text: String? = null,
        durationMin: Int? = null,
        revision: Int = 0,
    ) = AlertV2(
        alertId = 0x0102030405060708L,
        issuedAt = 1_765_000_000L,
        ttlSec = 21_600,
        severity = 2,
        category = 4,
        langId = 1,
        textRef = 3,
        revision = revision,
        durationMin = durationMin,
        text = text,
        signature = ByteArray(AlertV2.SIGNATURE_SIZE) { (it + 1).toByte() },
    )

    @Test
    fun templateOnlyRoundtripsAtMinimumSize() {
        val original = payload()
        val encoded = AlertV2Codec.encode(original)
        assertEquals(AlertV2.MIN_SIZE, encoded.size) // 87 o: no text, no duration
        assertEquals(AlertV2Codec.encodedSize(original), encoded.size)

        val decoded = AlertV2Codec.decode(encoded)
        assertEquals(original.alertId, decoded.alertId)
        assertEquals(original.issuedAt, decoded.issuedAt)
        assertEquals(original.ttlSec, decoded.ttlSec)
        assertEquals(original.severity, decoded.severity)
        assertEquals(original.category, decoded.category)
        assertEquals(original.langId, decoded.langId)
        assertEquals(original.textRef, decoded.textRef)
        assertEquals(original.revision, decoded.revision)
        assertNull(decoded.durationMin)
        assertNull(decoded.text)
        assertContentEquals(original.signature, decoded.signature)
    }

    @Test
    fun freeTextAndDurationRoundtrip() {
        val original = payload(
            text = "Coupe électrique confirmée — restez près d'un point lumineux. ⚡🔌",
            durationMin = 720,
            revision = 3,
        )
        val encoded = AlertV2Codec.encode(original)
        // +2 duration, +2 length, + UTF-8 bytes of the text (emoji = 4 o each).
        assertEquals(
            AlertV2.MIN_SIZE + 2 + 2 + original.text!!.encodeToByteArray().size,
            encoded.size,
        )

        val decoded = AlertV2Codec.decode(encoded)
        assertEquals(original.text, decoded.text)
        assertEquals(original.durationMin, decoded.durationMin)
        assertEquals(original.revision, decoded.revision)
    }

    @Test
    fun signableBytesZeroTheSignature() {
        val original = payload(text = "hello", durationMin = 30)
        val signed = AlertV2Codec.signableBytes(original)
        val tail = signed.copyOfRange(
            signed.size - AlertV2.SIGNATURE_SIZE,
            signed.size,
        )
        assertContentEquals(
            ByteArray(AlertV2.SIGNATURE_SIZE),
            tail,
        )
        // Everything before the signature still matches the encoded body.
        val encoded = AlertV2Codec.encode(original)
        assertContentEquals(
            encoded.copyOfRange(0, encoded.size - AlertV2.SIGNATURE_SIZE),
            signed.copyOfRange(0, signed.size - AlertV2.SIGNATURE_SIZE),
        )
    }

    @Test
    fun tamperingAnyFieldChangesTheSignedBytes() {
        val base = payload(text = "hello", durationMin = 30)
        val reference = AlertV2Codec.signableBytes(base)

        val tampered = base.copy(severity = 0)
        kotlin.test.assertFalse(reference.contentEquals(AlertV2Codec.signableBytes(tampered)))
        val tamperedId = base.copy(alertId = base.alertId + 1)
        kotlin.test.assertFalse(reference.contentEquals(AlertV2Codec.signableBytes(tamperedId)))
        val tamperedRev = base.copy(revision = base.revision + 1)
        kotlin.test.assertFalse(reference.contentEquals(AlertV2Codec.signableBytes(tamperedRev)))
    }

    @Test
    fun malformedBodiesThrowIllegalArgument() {
        val good = AlertV2Codec.encode(payload(text = "hello"))

        assertFailsWith<IllegalArgumentException> { AlertV2Codec.decode(ByteArray(10)) } // too short

        val badVersion = good.copyOf().also { it[0] = 0x01 }
        assertFailsWith<IllegalArgumentException> { AlertV2Codec.decode(badVersion) }

        val badMagic = good.copyOf().also { it[1] = 0x00 }
        assertFailsWith<IllegalArgumentException> { AlertV2Codec.decode(badMagic) }

        // Truncated text: length flag says there is text but the body ends early.
        val truncated = good.copyOfRange(0, good.size - 5)
        assertFailsWith<IllegalArgumentException> { AlertV2Codec.decode(truncated) }
    }
}