package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FragmentationTest {

    private fun assembler(now: () -> Long = { 0L }) = FragmentAssembler(timeoutMs = 5_000, nowMs = now)

    @Test
    fun fragment86ByteEnvelopeInto5Chunks() {
        val envelope = ByteArray(Envelope.ENVELOPE_SIZE) { it.toByte() }
        val chunks = Fragmenter.fragment(envelope)
        assertEquals(5, chunks.size)
        assertEquals(5, chunks[0][0].toInt()) // total
        assertEquals(0, chunks[0][1].toInt())  // seq
        assertEquals(4, chunks[4][1].toInt())
        assertEquals(6, chunks[4].size - Fragmenter.HEADER_SIZE) // last slice: 86 - 4*20
    }

    @Test
    fun reassemblyInOrder() {
        val data = ByteArray(86) { (it * 3 % 251).toByte() }
        val asm = assembler()
        var result: ByteArray? = null
        for (chunk in Fragmenter.fragment(data)) {
            result = asm.offer("A", chunk) ?: result
        }
        assertContentEquals(data, result)
    }

    @Test
    fun reassemblyOutOfOrder() {
        val data = ByteArray(86) { (it % 127).toByte() }
        val chunks = Fragmenter.fragment(data)
        val asm = assembler()
        var result: ByteArray? = null
        // Deliver every chunk except the last, then the last → completes.
        for (i in chunks.indices.reversed().drop(1)) {
            result = asm.offer("A", chunks[i]) ?: result
        }
        assertNull(result)
        result = asm.offer("A", chunks.last()) ?: result
        assertContentEquals(data, result)
    }

    @Test
    fun missingSliceTimesOutAndRestarts() {
        var now = 0L
        val asm = assembler { now }
        val data = ByteArray(86) { it.toByte() }
        val chunks = Fragmenter.fragment(data)

        // First message: only half the slices arrive (3 of 5 chunks).
        chunks.take(3).forEach { asm.offer("A", it) }
        // Time passes beyond the timeout → partial dropped.
        now = 6_000
        // A fresh message from the same source restarts cleanly.
        var result: ByteArray? = null
        chunks.forEach { result = asm.offer("A", it) ?: result }
        assertContentEquals(data, result)
    }

    @Test
    fun interleavedSourcesDoNotMix() {
        val dataA = ByteArray(86) { (it % 127).toByte() }
        val dataB = ByteArray(86) { ((it + 50) % 127).toByte() }
        val chunksA = Fragmenter.fragment(dataA)
        val chunksB = Fragmenter.fragment(dataB)
        val asm = assembler()

        var resultA: ByteArray? = null
        var resultB: ByteArray? = null
        // Interleave A and B chunks; each source reassembles independently.
        for (i in chunksA.indices) {
            resultA = asm.offer("A", chunksA[i]) ?: resultA
            resultB = asm.offer("B", chunksB[i]) ?: resultB
        }
        assertContentEquals(dataA, resultA)
        assertContentEquals(dataB, resultB)
    }

    @Test
    fun malformedChunkIsIgnored() {
        val asm = assembler()
        assertNull(asm.offer("A", ByteArray(0)))
        assertNull(asm.offer("A", byteArrayOf(0))) // total = 0 invalid
        assertNull(asm.offer("A", byteArrayOf(3, 9))) // seq >= total invalid
    }

    @Test
    fun staleTrailingChunkDoesNotCorruptNextEnvelope() {
        val asm = assembler()
        val dataA = ByteArray(50) { 0x11 }
        val dataB = ByteArray(50) { 0x22 }
        val chunksA = Fragmenter.fragment(dataA)
        val chunksB = Fragmenter.fragment(dataB)
        assertEquals(chunksA.size, chunksB.size)

        // Trailing last chunk of burst A arrives alone.
        assertNull(asm.offer("PEER", chunksA.last()))

        // Full burst B of the same chunk count arrives next: must reassemble B cleanly.
        var result: ByteArray? = null
        for (c in chunksB) {
            result = asm.offer("PEER", c)
        }
        assertContentEquals(dataB, result)
    }

    @Test
    fun midRoundArrivalAssemblesWithoutLosingCollectedSlices() {
        var now = 0L
        val asm = assembler { now }
        val data = ByteArray(150) { (it * 7 % 251).toByte() }
        val chunks = Fragmenter.fragment(data)
        assertEquals(8, chunks.size)

        // Réception des chunks 3..7 à t = 100..500.
        for (seq in 3..7) {
            now = (seq - 2) * 100L
            assertNull(asm.offer("PEER", chunks[seq]))
        }

        // Réception des chunks 0..2 à t = 600..800 : ne doit pas purger 3..7.
        now = 600L
        assertNull(asm.offer("PEER", chunks[0]))
        now = 700L
        assertNull(asm.offer("PEER", chunks[1]))
        now = 800L
        val assembled = asm.offer("PEER", chunks[2])
        assertContentEquals(data, assembled)
    }

    @Test
    fun singleChunkExtendedDoesNotCorruptInFlightLegacyAssembly() {
        val asm = assembler()
        val legacyData = ByteArray(150) { (it * 5 % 251).toByte() }
        val legacyChunks = Fragmenter.fragment(legacyData)
        assertEquals(8, legacyChunks.size)

        // Réception des 4 premiers chunks legacy.
        for (seq in 0..3) {
            assertNull(asm.offer("PEER", legacyChunks[seq]))
        }

        // Réception d'un paquet BLE 5 extended 1-chunk au milieu de l'assemblage legacy.
        val extPayload = ByteArray(10) { 0x7F }
        val extChunk = ByteArray(Fragmenter.HEADER_SIZE + extPayload.size).apply {
            this[0] = 1 // total = 1
            this[1] = 0 // seq = 0
            extPayload.copyInto(this, Fragmenter.HEADER_SIZE)
        }
        assertContentEquals(extPayload, asm.offer("PEER", extChunk))

        // La suite des chunks legacy doit terminer l'assemblage sans perte des 4 premiers.
        for (seq in 4..6) {
            assertNull(asm.offer("PEER", legacyChunks[seq]))
        }
        assertContentEquals(legacyData, asm.offer("PEER", legacyChunks[7]))
    }
}