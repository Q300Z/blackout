package com.maalsi.blackout.p2p

/**
 * Over-the-air envelope: 1-byte hop counter + the 85-byte signed payload = 86
 * bytes (envelope stays ≤ 180 bytes per the RFC airtime budget).
 *
 * The hop counter lives OUTSIDE the signature: relays increment it without
 * re-signing (the Ed25519 signature only covers the immutable alert body).
 */
object Envelope {
    const val HOPS_SIZE = 1
    const val ENVELOPE_SIZE = HOPS_SIZE + AlertPayload.SIGNED_SIZE // 86

    fun wrap(hops: Int, signedPayload: ByteArray): ByteArray {
        require(signedPayload.size == AlertPayload.SIGNED_SIZE)
        val out = ByteArray(ENVELOPE_SIZE)
        out[0] = hops.toByte()
        signedPayload.copyInto(out, HOPS_SIZE)
        return out
    }

    fun unwrap(envelope: ByteArray): Pair<Int, ByteArray>? {
        if (envelope.size != ENVELOPE_SIZE) return null
        return envelope[0].toInt() to envelope.copyOfRange(HOPS_SIZE, ENVELOPE_SIZE)
    }
}

/**
 * Sequential fragmentation for legacy BLE advertisements (31-byte packets).
 *
 * Chunk layout: [total u8][seq u8][slice…]. With the mesh service UUID as a
 * 16-bit UUID (0xB10A, P4a) the AD structure leaves 24 service-data bytes per
 * advertisement (flags 3 o + UUID header 4 o) → MAX_SLICE = 20 keeps a safety
 * margin (same 10→8 ratio as the v1 128-bit UUID layout). A 90-byte envelope
 * (template alert) therefore needs 5 chunks; 214 bytes (typical alert) needs 11.
 *
 * BLE 5 extended advertising (API 33+) is used by the Android transport when
 * available for better range/reliability; the chunk format is unchanged and
 * the reassembler is slice-size agnostic.
 */
object Fragmenter {
    const val HEADER_SIZE = 2
    const val MAX_SLICE = 20
    const val MAX_TOTAL = 64

    fun fragment(data: ByteArray, maxSlice: Int = MAX_SLICE): List<ByteArray> {
        require(maxSlice in 1..255 - HEADER_SIZE)
        val total = (data.size + maxSlice - 1) / maxSlice
        require(total <= MAX_TOTAL) { "data too large: $total chunks" }
        return (0 until total).map { seq ->
            val start = seq * maxSlice
            val end = minOf(start + maxSlice, data.size)
            val slice = data.copyOfRange(start, end)
            ByteArray(HEADER_SIZE + slice.size).also { out ->
                out[0] = total.toByte()
                out[1] = seq.toByte()
                slice.copyInto(out, HEADER_SIZE)
            }
        }
    }
}

/**
 * Per-source reassembly with timeout. Chunks may arrive out of order (BLE
 * advertisements are not ordered); an entry is dropped if not completed within
 * [timeoutMs] (measured with the injected [nowMs] clock).
 */
class FragmentAssembler(
    private val timeoutMs: Long,
    private val nowMs: () -> Long,
) {
    private class Partial(
        var total: Int,
        val slices: MutableMap<Int, ByteArray>,
        var firstSeenAt: Long,
        var lastSliceAt: Long = firstSeenAt,
    )

    private val partials = mutableMapOf<String, Partial>()

    /** Feed one raw chunk. Returns the complete envelope when the last slice arrives. */
    fun offer(sourceId: String, chunk: ByteArray): ByteArray? {
        val now = nowMs()
        purgeExpired(now)
        if (chunk.size < Fragmenter.HEADER_SIZE + 1) return null
        val total = chunk[0].toInt() and 0xFF
        val seq = chunk[1].toInt() and 0xFF
        if (total == 0 || total > Fragmenter.MAX_TOTAL || seq >= total) return null

        val slice = chunk.copyOfRange(Fragmenter.HEADER_SIZE, chunk.size)
        // Paquet BLE 5 extended 1-chunk : retourner immédiatement sans perturber un assemblage legacy multi-chunks en cours.
        if (total == 1) return slice
        val partial = partials.getOrPut(sourceId) { Partial(total, mutableMapOf(), now) }
        // Ne purger sur reprise à seq == 0 que si un seul chunk de fin traînait
        // ou si le fragment précédent est inactif depuis plus de 600 ms ;
        // sinon (arrivée mi-round dans le même burst), conserver les slices déjà reçues.
        val staleTrailingRestart = seq == 0 &&
            0 !in partial.slices &&
            (total - 1) in partial.slices &&
            (partial.slices.size == 1 || (now - partial.lastSliceAt > 600L))
        val differentSlice = partial.slices[seq]?.let { !it.contentEquals(slice) } == true
        if (partial.total != total || staleTrailingRestart || differentSlice) {
            // New burst or different in-flight message from the same source: restart cleanly.
            partial.slices.clear()
            partial.firstSeenAt = now
        }
        partial.total = total
        partial.slices[seq] = slice
        partial.lastSliceAt = now

        if (partial.slices.size == partial.total) {
            partials.remove(sourceId)
            var totalSize = 0
            for (s in 0 until partial.total) {
                totalSize += partial.slices[s]?.size ?: return null
            }
            val out = ByteArray(totalSize)
            var offset = 0
            for (s in 0 until partial.total) {
                partial.slices[s]!!.copyInto(out, offset)
                offset += partial.slices[s]!!.size
            }
            return out
        }
        return null
    }

    /** Drop partial messages older than the timeout. Call periodically. */
    fun purgeExpired(now: Long = nowMs()) {
        val iterator = partials.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value.firstSeenAt > timeoutMs) iterator.remove()
        }
    }

    fun clear() = partials.clear()
}