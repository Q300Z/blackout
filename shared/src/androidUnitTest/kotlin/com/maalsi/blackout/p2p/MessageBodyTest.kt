package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Wire-format tests for [MessageBody] (P4b — docs/P4B-PLAN.md §3). Pure
 * codec, no crypto: the layout is `[msgId u64 LE][senderPub 32][nonce 12]
 * [ciphertext L][tag 16]`.
 */
class MessageBodyTest {

    /** Deterministic fixture body: 5-byte ciphertext. */
    private fun body(
        msgId: Long = 0x0102030405060708L,
        ctLen: Int = 5,
    ) = MessageBody(
        msgId = msgId,
        senderPub = ByteArray(32) { (it + 1).toByte() },
        nonce = ByteArray(12) { (it + 100).toByte() },
        ciphertext = ByteArray(ctLen) { (it + 200).toByte() },
        tag = ByteArray(16) { (it + 50).toByte() },
    )

    @Test
    fun constantsMatchTheWireSpec() {
        assertEquals(32, MessageBody.SENDER_PUB_SIZE)
        assertEquals(12, MessageBody.NONCE_SIZE)
        assertEquals(16, MessageBody.TAG_SIZE)
        assertEquals(52, MessageBody.HEADER_SIZE) // 8 + 32 + 12
        assertEquals(68, MessageBody.MIN_SIZE)    // header + tag
    }

    @Test
    fun roundTripPreservesAllFields() {
        val original = body()
        val decoded = MessageBody.decode(MessageBody.encode(original))
        assertEquals(original, decoded)
        assertEquals(original.msgId, decoded.msgId)
        assertTrue(decoded.senderPub.contentEquals(original.senderPub))
        assertTrue(decoded.nonce.contentEquals(original.nonce))
        assertTrue(decoded.ciphertext.contentEquals(original.ciphertext))
        assertTrue(decoded.tag.contentEquals(original.tag))
    }

    @Test
    fun encodedSizeIsExact() {
        assertEquals(68, MessageBody.encodedSize(body(ctLen = 0)))
        assertEquals(52 + 5 + 16, MessageBody.encodedSize(body(ctLen = 5)))
        assertEquals(
            MessageBody.HEADER_SIZE + 123 + MessageBody.TAG_SIZE,
            MessageBody.encodedSize(body(ctLen = 123)),
        )
        // encode() must allocate exactly encodedSize() bytes.
        assertEquals(MessageBody.encodedSize(body(ctLen = 40)), MessageBody.encode(body(ctLen = 40)).size)
    }

    @Test
    fun msgIdIsLittleEndian() {
        val encoded = MessageBody.encode(body(msgId = 0x0102030405060708L))
        assertEquals(
            listOf<Byte>(0x08, 0x07, 0x06, 0x05, 0x04, 0x03, 0x02, 0x01),
            encoded.take(8),
        )
    }

    @Test
    fun negativeMsgIdEncodesAsAllOnes() {
        val encoded = MessageBody.encode(body(msgId = -1L))
        assertEquals(List(8) { 0xFF.toByte() }, encoded.take(8))
        assertEquals(-1L, MessageBody.decode(encoded).msgId)
    }

    @Test
    fun emptyCiphertextIsLegalAtMinimumSize() {
        val encoded = MessageBody.encode(body(ctLen = 0))
        assertEquals(MessageBody.MIN_SIZE, encoded.size)
        val decoded = MessageBody.decode(encoded)
        assertEquals(0, decoded.ciphertext.size)
        assertEquals(16, decoded.tag.size)
        // The tag sits at the very end when the ciphertext is empty.
        assertTrue(decoded.tag.contentEquals(encoded.copyOfRange(52, 68)))
    }

    @Test
    fun decodeRejectsTooShortInput() {
        assertFailsWith<IllegalArgumentException> { MessageBody.decode(ByteArray(MessageBody.MIN_SIZE - 1)) }
        assertFailsWith<IllegalArgumentException> { MessageBody.decode(ByteArray(0)) }
    }

    @Test
    fun encodedSizeRejectsBadFieldSizes() {
        assertFailsWith<IllegalArgumentException> { MessageBody.encodedSize(body().copy(senderPub = ByteArray(31))) }
        assertFailsWith<IllegalArgumentException> { MessageBody.encodedSize(body().copy(nonce = ByteArray(11))) }
        assertFailsWith<IllegalArgumentException> { MessageBody.encodedSize(body().copy(tag = ByteArray(15))) }
    }

    @Test
    fun fieldOffsetsMatchTheWireLayout() {
        val original = body()
        val encoded = MessageBody.encode(original)
        // msgId @ 0..8, senderPub @ 8..40, nonce @ 40..52, ciphertext @ 52..
        assertTrue(encoded.copyOfRange(8, 40).contentEquals(original.senderPub))
        assertTrue(encoded.copyOfRange(40, 52).contentEquals(original.nonce))
        assertTrue(encoded.copyOfRange(52, 57).contentEquals(original.ciphertext))
        assertTrue(encoded.copyOfRange(57, 73).contentEquals(original.tag))
        // Little-endian: LSB at offset 0, MSB at offset 7.
        assertEquals(0x08.toByte(), encoded[0])
        assertEquals(0x01.toByte(), encoded[7])
    }
}