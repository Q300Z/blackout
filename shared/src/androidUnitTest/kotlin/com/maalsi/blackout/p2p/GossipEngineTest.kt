package com.maalsi.blackout.p2p

import com.maalsi.blackout.data.AlertHistoryRecord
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

    /**
     * PRESENCE is disabled by default (interval = 1 h): during the tests
     * `sentChunks` then holds ONLY real transmissions, which keeps the
     * chunk-count assertions deterministic. [presenceIsBroadcastWhenIdle]
     * re-enables the default 15 s interval on purpose.
     */
    private fun engine(config: GossipConfig = GossipConfig(presenceIntervalMs = 3_600_000)) =
        GossipEngine(
            transport = transport,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = { received += it },
            localDevice = { LocalDevice(name = "TEST-SELF") },
            config = config,
        )

    /** Template-only signed v2 alert body (text = null → 87-o minimum size). */
    private fun signedPayload(
        alertId: Long = 42,
        issuedAt: Long = nowSec - 10,
        ttlSec: Int = 21_600,
        revision: Int = 0,
    ): AlertV2 = AlertCrypto.signV2(
        DemoSigningKeys.MAALSI_DEMO_SEED,
        AlertV2(
            alertId = alertId,
            issuedAt = issuedAt,
            ttlSec = ttlSec,
            severity = 2,
            category = 1,
            langId = 1,
            textRef = 1,
            revision = revision,
            durationMin = null,
            text = null,
            signature = ByteArray(AlertV2.SIGNATURE_SIZE),
        ),
    )

    private fun signedEnvelope(
        hops: Int,
        alertId: Long = 42,
        revision: Int = 0,
    ): ByteArray = EnvelopeV2.wrap(
        EnvelopeV2.TYPE_ALERT,
        hops,
        AlertV2Codec.encode(signedPayload(alertId = alertId, revision = revision)),
    )

    /**
     * Advance virtual time past one full broadcast window (relay = 12 s,
     * slice interval 180 ms). Bounded on purpose: the engine's periodic
     * fragment-purge loop never idles, so advanceUntilIdle() would hang.
     */
    private suspend fun TestScope.settle() {
        advanceTimeBy(40_000)
    }

    /** Reassemble whatever chunks the engine broadcast (first round only). */
    private fun relayedEnvelope(): ByteArray? {
        val asm = FragmentAssembler(10_000) { 0L }
        var out: ByteArray? = null
        val chunksPerRound = Fragmenter.fragment(signedEnvelope(hops = 0)).size
        for (chunk in transport.sentChunks.take(chunksPerRound)) {
            out = asm.offer("RELAY", chunk) ?: out
        }
        return out
    }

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

        // History row recorded with the sender resolved from the registry.
        val history = assertNotNull(store.historyByAlertId(42L))
        assertEquals(AlertHistoryRecord.STATUS_ACTIVE, history.status)

        // Relayed once, with hopCount+1 = 1, signature preserved.
        assertEquals(1, engine.relayCount)
        val relayed = assertNotNull(relayedEnvelope())
        val parsed = assertNotNull(EnvelopeV2.unwrap(relayed))
        assertEquals(EnvelopeV2.TYPE_ALERT, parsed.type)
        assertEquals(1, parsed.hops)
        val payload = AlertV2Codec.decode(parsed.body)
        assertTrue(DemoSigningKeys.PINNED_V2_VERIFIER.verify(payload))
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
    fun revisionReplacesActiveAlertAndReopensRelayGate() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        transport.emitEnvelope(signedEnvelope(hops = 0, alertId = 42, revision = 0), "PEER-A")
        settle()
        // Admin edit of the SAME alertId with a higher revision → replace.
        transport.emitEnvelope(signedEnvelope(hops = 0, alertId = 42, revision = 1), "PEER-B")
        settle()

        assertEquals(1, store.inbox().size) // INSERT OR REPLACE, not a second row
        assertEquals(2, received.size)      // the revision IS notified
        assertEquals(2, engine.relayCount)  // revision re-opens the relay gate
        assertEquals(1, store.historyByAlertId(42)?.revision)

        // A stale revision (lower than the stored one) stays a silent duplicate.
        transport.emitEnvelope(signedEnvelope(hops = 0, alertId = 42, revision = 0), "PEER-C")
        settle()
        assertEquals(2, received.size)
        assertEquals(2, engine.relayCount)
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
        assertTrue(transport.sentChunks.isEmpty()) // PRESENCE disabled → nothing sent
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

        val unsigned = AlertV2(
            alertId = 42,
            issuedAt = nowSec - 10,
            ttlSec = 21_600,
            severity = 2,
            category = 1,
            langId = 1,
            textRef = 1,
            revision = 0,
            durationMin = null,
            text = null,
            signature = ByteArray(AlertV2.SIGNATURE_SIZE),
        )
        transport.emitEnvelope(
            EnvelopeV2.wrap(EnvelopeV2.TYPE_ALERT, 0, AlertV2Codec.encode(unsigned)),
            "EVIL",
        )
        settle()

        assertTrue(store.inbox().isEmpty())
        assertTrue(received.isEmpty())
        assertEquals(0, engine.relayCount)
        assertTrue(transport.sentChunks.isEmpty())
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
        val payload = AlertCrypto.signV2(
            DemoSigningKeys.MAALSI_DEMO_SEED,
            AlertV2(
                alertId = 42,
                issuedAt = nowSec - 100_000,
                ttlSec = 100,
                severity = 2,
                category = 1,
                langId = 1,
                textRef = 1,
                revision = 0,
                durationMin = null,
                text = null,
                signature = ByteArray(AlertV2.SIGNATURE_SIZE),
            ),
        )
        transport.emitEnvelope(
            EnvelopeV2.wrap(EnvelopeV2.TYPE_ALERT, 0, AlertV2Codec.encode(payload)),
            "OLD",
        )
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
    fun publishSignedAlertBroadcastsHopsZeroAndRecordsHistory() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val body = AlertV2Codec.encode(signedPayload())
        val chunksPerRound = Fragmenter.fragment(
            EnvelopeV2.wrap(EnvelopeV2.TYPE_ALERT, 0, body),
        ).size
        // Each chunk occupies one 180 ms slice: 7 920 ms is an exact number
        // of rounds for any chunk count that divides it.
        val durationMs = 7_920L
        val rounds = (durationMs / (chunksPerRound * 180L)).toInt()

        engine.publishSignedAlert(body, label = "test alert", durationMs = durationMs)
        settle()

        assertEquals(rounds * chunksPerRound, transport.sentChunks.size)
        val relayed = relayedEnvelope()
        assertNotNull(relayed)
        val parsed = assertNotNull(EnvelopeV2.unwrap(relayed))
        assertEquals(EnvelopeV2.TYPE_ALERT, parsed.type)
        assertEquals(0, parsed.hops)

        // The alert is recorded in the local history (sender = this device).
        val history = store.history(limit = 10)
        assertEquals(1, history.size)
        assertEquals("TEST-SELF", history[0].senderName)
        assertEquals(AlertHistoryRecord.STATUS_ACTIVE, history[0].status)
    }

    @Test
    fun presenceRecordFeedsTheDhtLiteRegistry() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val record = PresenceRecord(
            name = "ALICE",
            role = PresenceRecord.ROLE_ADMIN,
            versionMajor = 1,
            versionMinor = 2,
            versionPatch = 3,
        )
        transport.emitEnvelope(
            EnvelopeV2.wrap(EnvelopeV2.TYPE_PRESENCE, 0, PresenceRecord.encode(record)),
            "PEER-A",
        )
        settle()

        val peers = engine.registry.peers()
        assertEquals(1, peers.size)
        assertEquals("PEER-A", peers[0].deviceId)
        assertEquals("ALICE", peers[0].name)
        assertTrue(peers[0].isAdmin)
        assertEquals("1.2.3", peers[0].appVersion)
        assertEquals(0, engine.relayCount) // PRESENCE is never relayed
    }

    @Test
    fun presenceIsBroadcastWhenIdle() = runTest {
        // Default config: PRESENCE every 15 s (replaces the v1 idle beacon).
        val engine = engine(GossipConfig())
        engine.start(backgroundScope)
        settle() // 40 s → bursts at 15 s and 30 s

        // "TEST-SELF" (9 chars) → record 14 B → envelope 17 B → ONE chunk per
        // round; a 600 ms burst = 3 rounds → 3 chunks per burst, 6 total.
        assertEquals(6, transport.sentChunks.size)
        // Each sent item is a fragment chunk carrying the 2-o [total, seq]
        // header — strip it before unwrapping the envelope.
        val chunk = transport.sentChunks[0]
        assertEquals(1, chunk[0].toInt(), "presence envelope fits in one chunk")
        val envelope = chunk.copyOfRange(Fragmenter.HEADER_SIZE, chunk.size)
        val parsed = assertNotNull(EnvelopeV2.unwrap(envelope))
        assertEquals(EnvelopeV2.TYPE_PRESENCE, parsed.type)
        val record = PresenceRecord.decode(parsed.body)
        assertEquals("TEST-SELF", record.name)
        assertEquals(PresenceRecord.ROLE_USER, record.role)
    }
}