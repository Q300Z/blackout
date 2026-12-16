package com.maalsi.blackout.p2p

import com.maalsi.blackout.data.InMemoryAlertStore
import com.maalsi.blackout.data.ReceivedAlert
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GossipEngineTest {

    private val transport = FakeTransport()
    private val store = InMemoryAlertStore()
    private var nowSec = 1_765_000_000L
    private var nowMillis = 0L
    private val received = mutableListOf<ReceivedAlert>()

    private fun engine() = GossipEngine(
        transport = transport,
        store = store,
        verifier = DemoSigningKeys.PINNED_VERIFIER,
        nowSeconds = { nowSec },
        nowMs = { nowMillis },
        onAlert = { received += it },
    )

    private fun signedPayload(
        alertId: Long = 42,
        issuedAt: Long = nowSec - 10,
        ttlSec: Int = 21_600,
    ): AlertPayload = AlertCrypto.sign(
        DemoSigningKeys.MAALSI_DEMO_SEED,
        AlertPayload(alertId, issuedAt, ttlSec, 2, 1, 1, 1, ByteArray(64)),
    )

    private fun signedEnvelope(hops: Int, alertId: Long = 42): ByteArray =
        Envelope.wrap(hops, AlertPayloadCodec.encode(signedPayload(alertId = alertId)))

    /**
     * Advance virtual time past one full broadcast window (relay = 12 s,
     * slice interval 180 ms → 6 rounds of 11 chunks). Bounded on purpose:
     * the engine's periodic fragment-purge loop never idles, so
     * advanceUntilIdle() would hang.
     */
    private suspend fun TestScope.settle() {
        advanceTimeBy(40_000)
    }

    /** Reassemble whatever chunks the engine broadcast (first round only). */
    private fun relayedEnvelope(): ByteArray? {
        val asm = FragmentAssembler(10_000) { 0L }
        var out: ByteArray? = null
        val chunksPerRound = Fragmenter.fragment(ByteArray(Envelope.ENVELOPE_SIZE)).size
        for (chunk in transport.sentChunks.take(chunksPerRound)) {
            out = asm.offer("RELAY", chunk) ?: out
        }
        return out
    }

    /**
     * Real envelope chunks only: the idle presence beacon (GossipEngine
     * sendBeacon) broadcasts a single-slice chunk ([total=1]) every
     * beaconIntervalMs of virtual time, while a real alert envelope is
     * always fragmented into 11 slices.
     */
    private fun realChunks(): List<ByteArray> =
        transport.sentChunks.filter { it[0] != 1.toByte() }

    @Test
    fun verifiedAlertIsStoredNotifiedAndRelayedWithHopPlusOne() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        transport.emitEnvelope(signedEnvelope(hops = 0), "PEER-A")
        settle()

        // Stored + notified exactly once.
        assertEquals(1, store.inbox().size)
        assertEquals(1, received.size)
        assertEquals(42L, received[0].alertId)
        assertEquals(0, received[0].hops)
        assertTrue(store.isSeen(42L))

        // Relayed once, with hopCount+1 = 1, signature preserved.
        assertEquals(1, engine.relayCount)
        val relayed = assertNotNull(relayedEnvelope())
        val (hops, signed) = assertNotNull(Envelope.unwrap(relayed))
        assertEquals(1, hops)
        val payload = AlertPayloadCodec.decode(signed)
        assertTrue(DemoSigningKeys.PINNED_VERIFIER.verify(payload))
    }

    @Test
    fun duplicateAlertIsDeduplicatedSilently() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val envelope = signedEnvelope(hops = 0)
        transport.emitEnvelope(envelope, "PEER-A")
        settle()
        // Same alert again (e.g. from another peer or a retransmission).
        transport.emitEnvelope(envelope, "PEER-B")
        settle()

        assertEquals(1, store.inbox().size)
        assertEquals(1, received.size)      // notified once
        assertEquals(1, engine.relayCount)  // relayed once
    }

    @Test
    fun maxHopsAlertIsStoredButNeverRelayed() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        transport.emitEnvelope(signedEnvelope(hops = 3), "PEER-X")
        settle()

        assertEquals(1, store.inbox().size)
        assertEquals(1, received.size)
        assertEquals(3, received[0].hops)
        assertEquals(0, engine.relayCount)
        assertTrue(realChunks().isEmpty()) // only idle beacons, no relay
    }

    @Test
    fun hopLimitStopsRelayingAtThree() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        // Distinct alertIds per generation (dedup is per alertId): each received
        // alert with hops < 3 must trigger exactly one relay; hops = 3 must not.
        transport.emitEnvelope(signedEnvelope(hops = 0, alertId = 7), "P0")
        settle()
        transport.emitEnvelope(signedEnvelope(hops = 1, alertId = 8), "P1")
        settle()
        transport.emitEnvelope(signedEnvelope(hops = 2, alertId = 9), "P2")
        settle()
        transport.emitEnvelope(signedEnvelope(hops = 3, alertId = 10), "P3")
        settle()

        assertEquals(4, store.inbox().size)
        assertEquals(4, received.size)
        assertEquals(3, engine.relayCount) // hops 0,1,2 relayed; hops 3 not relayed
    }

    @Test
    fun invalidSignatureIsDropped() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val unsigned = AlertPayload(42, nowSec - 10, 21_600, 2, 1, 1, 1, ByteArray(64))
        transport.emitEnvelope(Envelope.wrap(0, AlertPayloadCodec.encode(unsigned)), "EVIL")
        settle()

        assertTrue(store.inbox().isEmpty())
        assertTrue(received.isEmpty())
        assertEquals(0, engine.relayCount)
        assertTrue(realChunks().isEmpty()) // only idle beacons, no relay
    }

    @Test
    fun tamperedPayloadIsDropped() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val signed = signedEnvelope(hops = 0)
        signed[20] = (signed[20] + 1).toByte() // flip a body byte inside the signed region
        transport.emitEnvelope(signed, "EVIL")
        settle()

        assertTrue(store.inbox().isEmpty())
        assertTrue(received.isEmpty())
    }

    @Test
    fun expiredAlertIsDropped() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        // issuedAt far in the past, ttl 100 s → expired.
        val payload = AlertCrypto.sign(
            DemoSigningKeys.MAALSI_DEMO_SEED,
            AlertPayload(42, nowSec - 100_000, 100, 2, 1, 1, 1, ByteArray(64)),
        )
        transport.emitEnvelope(Envelope.wrap(0, AlertPayloadCodec.encode(payload)), "OLD")
        settle()

        assertTrue(store.inbox().isEmpty())
        assertTrue(received.isEmpty())
    }

    @Test
    fun incompleteFragmentStreamIsCompletedWhenLastSliceArrives() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val chunks = Fragmenter.fragment(signedEnvelope(hops = 0))
        chunks.dropLast(1).forEach { transport.emit(RawAdvert("PEER-A", -50, it)) }
        settle()

        assertTrue(store.inbox().isEmpty())
        assertTrue(received.isEmpty())

        // Complete the stream → now delivered.
        transport.emit(RawAdvert("PEER-A", -50, chunks.last()))
        settle()

        assertEquals(1, store.inbox().size)
        assertEquals(1, received.size)
    }

    @Test
    fun publishSignedBroadcastsHopsZeroEnvelope() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        engine.publishSigned(
            AlertPayloadCodec.encode(signedPayload()),
            // Each chunk occupies one 180 ms slice, so a round of 11 chunks
            // spans 1_980 ms: 7_920 ms → exactly 4 rounds.
            durationMs = 7_920,
        )

        val chunksPerRound = Fragmenter.fragment(ByteArray(Envelope.ENVELOPE_SIZE)).size
        assertEquals(4 * chunksPerRound, transport.sentChunks.size)
        val relayed = assertNotNull(relayedEnvelope())
        val (hops, _) = assertNotNull(Envelope.unwrap(relayed))
        assertEquals(0, hops)
    }
}