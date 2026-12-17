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

    /**
     * Test hook (audit fix 1): how many times [inbound] was called — the
     * engine's scan supervision re-arms it after every flow end/error.
     */
    var inboundAttempts = 0
        private set

    /**
     * Test hook (audit cause #8): every advertising interval the engine asked
     * the transport to apply, in order (empty when the duty cycle never ran).
     */
    val appliedIntervals: MutableList<Long> = mutableListOf()

    override suspend fun applyAdvertisingIntervalMs(intervalMs: Long) {
        appliedIntervals += intervalMs
    }

    /** Compteur de tests pour le nombre d'arrêts d'extended advertising. */
    var extendedStops: Int = 0

    override suspend fun stopExtendedAdvertising() {
        extendedStops++
    }

    /**
     * Test hook: when set, every [inbound] call throws it (simulates a scan
     * failure — e.g. a [ScanUnavailableException] from the platform).
     */
    var failWith: Exception? = null

    override fun inbound(): Flow<RawAdvert> {
        inboundAttempts++
        failWith?.let { throw it }
        return inboundChannel.receiveAsFlow()
    }

    override suspend fun sendAdvChunk(chunk: ByteArray) {
        sentChunks += chunk.copyOf()
    }

    /** Test helper: simulate receiving [raw] (non-suspending; buffered). */
    fun emit(raw: RawAdvert) {
        check(inboundChannel.trySend(raw).isSuccess) { "FakeTransport buffer full" }
    }

    /**
     * Test helper (audit fix 1): end the inbound flow — buffered adverts are
     * still delivered, then the flow completes, exactly like a platform scan
     * that stops. The engine's supervision loop must re-arm it.
     */
    fun closeInbound() {
        inboundChannel.close()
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