package com.maalsi.blackout.p2p

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * In-memory [BleTransport] for unit tests: inject inbound advertisements with
 * [emit], inspect what the engine broadcast with [sentChunks].
 *
 * Backed by a buffered Channel (not a SharedFlow) so emissions sent BEFORE
 * the engine's collector subscribes (common in runTest, where coroutines only
 * run when virtual time advances) are still delivered instead of dropped.
 */
class FakeTransport : BleTransport {

    private val inboundChannel = Channel<RawAdvert>(capacity = 512)

    /** Every chunk the engine pushed to advertising, in order. */
    val sentChunks: MutableList<ByteArray> = mutableListOf()

    override fun inbound(): Flow<RawAdvert> = inboundChannel.receiveAsFlow()

    override suspend fun sendAdvChunk(chunk: ByteArray) {
        sentChunks += chunk.copyOf()
    }

    /** Test helper: simulate receiving [raw] (non-suspending; buffered). */
    fun emit(raw: RawAdvert) {
        check(inboundChannel.trySend(raw).isSuccess) { "FakeTransport buffer full" }
    }

    /** Convenience: fragment [envelope] and emit every chunk as coming from [sourceId]. */
    fun emitEnvelope(envelope: ByteArray, sourceId: String = "TEST-PEER") {
        Fragmenter.fragment(envelope).forEach { emit(RawAdvert(sourceId, -50, it)) }
    }

    fun reset() {
        sentChunks.clear()
    }

    override fun close() = Unit
}