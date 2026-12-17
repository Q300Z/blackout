package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Tests unitaires de [WifiFrameCodec] (cadrage binaire TCP Wi-Fi Direct). */
class WifiFrameCodecTest {

    /**
     * Source simulant un flux TCP avec taille maximale de lecture par appel
     * (permet de tester la lecture fragmentée 1 octet par 1 octet).
     */
    private class ChunkedByteSource(
        private val bytes: ByteArray,
        private val maxBytesPerRead: Int = bytes.size,
    ) {
        private var cursor = 0

        fun readExact(buffer: ByteArray, offset: Int, length: Int): Boolean {
            var remaining = length
            var dst = offset
            while (remaining > 0) {
                if (cursor >= bytes.size) return false
                val take = minOf(remaining, maxBytesPerRead, bytes.size - cursor)
                bytes.copyInto(buffer, destinationOffset = dst, startIndex = cursor, endIndex = cursor + take)
                cursor += take
                dst += take
                remaining -= take
            }
            return true
        }
    }

    @Test
    fun roundtripMultiTrames() {
        val env1 = byteArrayOf(1, 2, 3, 4)
        val env2 = ByteArray(1024) { idx -> (idx * 31).toByte() }
        val env3 = byteArrayOf(0x7F, 0x00, 0x10, 0x20, 0x30)

        val stream = WifiFrameCodec.encode(env1) +
            WifiFrameCodec.encode(env2) +
            WifiFrameCodec.encode(env3)

        val source = ChunkedByteSource(stream)
        assertContentEquals(env1, WifiFrameCodec.decodeFrom(source::readExact))
        assertContentEquals(env2, WifiFrameCodec.decodeFrom(source::readExact))
        assertContentEquals(env3, WifiFrameCodec.decodeFrom(source::readExact))
        // EOF propre après la dernière trame.
        assertNull(WifiFrameCodec.decodeFrom(source::readExact))
    }

    @Test
    fun lecturesFragmenteesUnOctetParUnOctet() {
        val payload = "hello-wifi-direct-mesh".encodeToByteArray()
        val encoded = WifiFrameCodec.encode(payload)
        // Simule un readExact qui ne progresse que d'un octet par itération interne.
        val source = ChunkedByteSource(encoded, maxBytesPerRead = 1)

        val decoded = WifiFrameCodec.decodeFrom(source::readExact)
        assertContentEquals(payload, decoded)
        assertNull(WifiFrameCodec.decodeFrom(source::readExact))
    }

    @Test
    fun eofPropreSurFluxVideRetourneNull() {
        val source = ChunkedByteSource(ByteArray(0))
        assertNull(WifiFrameCodec.decodeFrom(source::readExact))
    }

    @Test
    fun troncatureEnTeteLeveIllegalArgument() {
        val encoded = WifiFrameCodec.encode(byteArrayOf(1, 2, 3, 4))
        for (len in 1 until WifiFrameCodec.HEADER_SIZE) {
            val truncated = encoded.copyOfRange(0, len)
            val source = ChunkedByteSource(truncated)
            assertFailsWith<IllegalArgumentException> {
                WifiFrameCodec.decodeFrom(source::readExact)
            }
        }
    }

    @Test
    fun troncaturePayloadLeveIllegalArgument() {
        val encoded = WifiFrameCodec.encode(byteArrayOf(1, 2, 3, 4, 5, 6))
        val truncated = encoded.copyOfRange(0, encoded.size - 2)
        val source = ChunkedByteSource(truncated)
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.decodeFrom(source::readExact)
        }
    }

    @Test
    fun magicInvalideLeveIllegalArgument() {
        val badMagic = WifiFrameCodec.encode(byteArrayOf(1, 2, 3, 4))
        badMagic[0] = 0x00
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.decodeFrom(ChunkedByteSource(badMagic)::readExact)
        }

        val badMagic2 = WifiFrameCodec.encode(byteArrayOf(1, 2, 3, 4))
        badMagic2[1] = 0xFF.toByte()
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.decodeFrom(ChunkedByteSource(badMagic2)::readExact)
        }
    }

    @Test
    fun longueurHorsBornesEstRejetee() {
        // Encodage : trop court ou trop long.
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.encode(ByteArray(WifiFrameCodec.MIN_FRAME_BYTES - 1))
        }
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.encode(ByteArray(WifiFrameCodec.MAX_FRAME_BYTES + 1))
        }

        // Décodage : en-tête annonçant une longueur < MIN_FRAME_BYTES.
        val tooSmallHeader = byteArrayOf(
            WifiFrameCodec.MAGIC_0,
            WifiFrameCodec.MAGIC_1,
            0x00, 0x00, 0x00, 0x03,
            0x01, 0x02, 0x03,
        )
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.decodeFrom(ChunkedByteSource(tooSmallHeader)::readExact)
        }

        // Décodage : en-tête annonçant une longueur > MAX_FRAME_BYTES.
        val tooLargeLen = WifiFrameCodec.MAX_FRAME_BYTES + 1
        val tooLargeHeader = byteArrayOf(
            WifiFrameCodec.MAGIC_0,
            WifiFrameCodec.MAGIC_1,
            (tooLargeLen ushr 24).toByte(),
            (tooLargeLen ushr 16).toByte(),
            (tooLargeLen ushr 8).toByte(),
            tooLargeLen.toByte(),
        )
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.decodeFrom(ChunkedByteSource(tooLargeHeader)::readExact)
        }
    }

    @Test
    fun bornesExactesMinEtMaxSontAcceptees() {
        val minPayload = ByteArray(WifiFrameCodec.MIN_FRAME_BYTES) { 0x42 }
        val maxPayload = ByteArray(WifiFrameCodec.MAX_FRAME_BYTES) { (it and 0xFF).toByte() }

        val minDecoded = WifiFrameCodec.decodeFrom(ChunkedByteSource(WifiFrameCodec.encode(minPayload))::readExact)
        val maxDecoded = WifiFrameCodec.decodeFrom(ChunkedByteSource(WifiFrameCodec.encode(maxPayload))::readExact)

        assertEquals(WifiFrameCodec.MIN_FRAME_BYTES, minDecoded?.size)
        assertEquals(WifiFrameCodec.MAX_FRAME_BYTES, maxDecoded?.size)
        assertContentEquals(minPayload, minDecoded)
        assertContentEquals(maxPayload, maxDecoded)
    }

    @Test
    fun pingEstIgnoreSilencieusementAvantEtEntreEnveloppes() {
        val env1 = byteArrayOf(1, 2, 3, 4)
        val env2 = byteArrayOf(5, 6, 7, 8, 9)
        val ping = WifiFrameCodec.encodePing()

        assertContentEquals(byteArrayOf(WifiFrameCodec.MAGIC_0, WifiFrameCodec.MAGIC_PING_1), ping)

        val stream = ping +
            ping +
            WifiFrameCodec.encode(env1) +
            ping +
            WifiFrameCodec.encode(env2) +
            ping

        // Lecture normale.
        val source = ChunkedByteSource(stream)
        assertContentEquals(env1, WifiFrameCodec.decodeFrom(source::readExact))
        assertContentEquals(env2, WifiFrameCodec.decodeFrom(source::readExact))
        assertNull(WifiFrameCodec.decodeFrom(source::readExact))

        // Lecture fragmentée 1 octet par 1 octet.
        val chunkedSource = ChunkedByteSource(stream, maxBytesPerRead = 1)
        assertContentEquals(env1, WifiFrameCodec.decodeFrom(chunkedSource::readExact))
        assertContentEquals(env2, WifiFrameCodec.decodeFrom(chunkedSource::readExact))
        assertNull(WifiFrameCodec.decodeFrom(chunkedSource::readExact))
    }

    @Test
    fun pingSeulSuiviEofRetourneNullEtPingTronqueLeveIllegalArgument() {
        val pingOnly = ChunkedByteSource(WifiFrameCodec.encodePing(), maxBytesPerRead = 1)
        assertNull(WifiFrameCodec.decodeFrom(pingOnly::readExact))

        val truncatedPing = ChunkedByteSource(byteArrayOf(WifiFrameCodec.MAGIC_0))
        assertFailsWith<IllegalArgumentException> {
            WifiFrameCodec.decodeFrom(truncatedPing::readExact)
        }
    }
}
