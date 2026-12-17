package com.maalsi.blackout.p2p

/**
 * P4b wire form of a TYPE_MESSAGE envelope body (docs/P4B-PLAN.md §3):
 * ```
 * 0   8   msgId   u64 LE (random — dedup + AAD binding)
 * 8   32  senderX25519Pub — sender's stable identity (RPA-free)
 * 40  12  nonce   — random per message (AES-GCM)
 * 52  L   ciphertext
 * 52+L 16  tag    — GCM tag, appended by GCMBlockCipher
 * ```
 * The codec is pure (no crypto): encryption happens app-side via
 * androidMain `MessageCrypto`, mirroring how `publishSignedAlert` receives
 * an already-signed body.
 */
data class MessageBody(
    val msgId: Long,
    val senderPub: ByteArray,
    val nonce: ByteArray,
    val ciphertext: ByteArray,
    val tag: ByteArray,
) {
    companion object {
        const val SENDER_PUB_SIZE: Int = 32
        const val NONCE_SIZE: Int = 12
        const val TAG_SIZE: Int = 16

        /** msgId + senderPub + nonce — everything before the ciphertext. */
        const val HEADER_SIZE: Int = 8 + SENDER_PUB_SIZE + NONCE_SIZE // 52

        /** Minimum valid size: header + tag (empty ciphertext is legal AEAD-wise). */
        const val MIN_SIZE: Int = HEADER_SIZE + TAG_SIZE

        /** Exact encoded size of [body]. */
        fun encodedSize(body: MessageBody): Int {
            require(body.senderPub.size == SENDER_PUB_SIZE) { "bad senderPub size ${body.senderPub.size}" }
            require(body.nonce.size == NONCE_SIZE) { "bad nonce size ${body.nonce.size}" }
            require(body.tag.size == TAG_SIZE) { "bad tag size ${body.tag.size}" }
            return HEADER_SIZE + body.ciphertext.size + TAG_SIZE
        }

        fun encode(body: MessageBody): ByteArray {
            val out = ByteArray(encodedSize(body))
            var msgId = body.msgId
            for (i in 0 until 8) {
                out[i] = (msgId and 0xFF).toByte()
                msgId = msgId ushr 8
            }
            body.senderPub.copyInto(out, 8)
            body.nonce.copyInto(out, 8 + SENDER_PUB_SIZE)
            body.ciphertext.copyInto(out, HEADER_SIZE)
            body.tag.copyInto(out, HEADER_SIZE + body.ciphertext.size)
            return out
        }

        /** Throws [IllegalArgumentException] on bad size; otherwise strict. */
        fun decode(bytes: ByteArray): MessageBody {
            require(bytes.size >= MIN_SIZE) { "message body too short: ${bytes.size}" }
            var msgId = 0L
            for (i in 0 until 8) {
                msgId = msgId or ((bytes[i].toLong() and 0xFF) shl (8 * i))
            }
            val ctLen = bytes.size - HEADER_SIZE - TAG_SIZE
            return MessageBody(
                msgId = msgId,
                senderPub = bytes.copyOfRange(8, 8 + SENDER_PUB_SIZE),
                nonce = bytes.copyOfRange(8 + SENDER_PUB_SIZE, HEADER_SIZE),
                ciphertext = bytes.copyOfRange(HEADER_SIZE, HEADER_SIZE + ctLen),
                tag = bytes.copyOfRange(bytes.size - TAG_SIZE, bytes.size),
            )
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is MessageBody &&
            msgId == other.msgId &&
            senderPub.contentEquals(other.senderPub) &&
            nonce.contentEquals(other.nonce) &&
            ciphertext.contentEquals(other.ciphertext) &&
            tag.contentEquals(other.tag))

    override fun hashCode(): Int {
        var result = msgId.hashCode()
        result = 31 * result + senderPub.contentHashCode()
        result = 31 * result + nonce.contentHashCode()
        result = 31 * result + ciphertext.contentHashCode()
        result = 31 * result + tag.contentHashCode()
        return result
    }
}