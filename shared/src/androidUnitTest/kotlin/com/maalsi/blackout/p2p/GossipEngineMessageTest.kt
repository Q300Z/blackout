package com.maalsi.blackout.p2p

import com.maalsi.blackout.data.InMemoryAlertStore
import com.maalsi.blackout.data.InMemoryMessageStore
import com.maalsi.blackout.data.MessageRecord
import com.maalsi.blackout.data.MessageStore
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P4b engine-level tests: TYPE_MESSAGE dispatch in [GossipEngine] —
 * dedup by msgId, epidemic relay (hop ≤ maxMessageHops = 2, relay happens
 * BEFORE decryption so non-recipients still forward), decrypt → store →
 * notify, plus the outbound [GossipEngine.sendMessage] path.
 *
 * Mirrors [GossipEngineTest]: FakeTransport, bounded settle() (never
 * advanceUntilIdle — the purge/PRESENCE loops never idle), PRESENCE disabled
 * via a 1 h interval so sentChunks holds only real transmissions.
 */
class GossipEngineMessageTest {

    private val transport = FakeTransport()
    private val alertStore = InMemoryAlertStore()
    private val messageStore = InMemoryMessageStore()
    private var nowSec = 1_765_000_000L
    private var nowMillis = 0L

    /** decrypt(msgId, senderPub, body) call counter (all tests). */
    private var decryptCalls = 0

    /** (fingerprint, text, sentAtMs) triples handed to the onMessage hook. */
    private val notified = mutableListOf<Triple<String, String, Long>>()

    /** Real X25519 identities: Alice sends, Bob (this engine's key holder) receives. */
    private val aliceKeyPair = MessageCrypto.generateKeyPair()
    private val alicePriv = aliceKeyPair.first
    private val alicePub = aliceKeyPair.second
    private val bobPriv = MessageCrypto.generateKeyPair().first

    /** Bob's decryptor: real MessageCrypto against the fixture private key. */
    private val bobDecryptor = MessageDecryptor { _, senderPub, body ->
        decryptCalls++
        MessageCrypto.decrypt(bobPriv, senderPub, body)
    }

    private fun engine(
        decryptor: MessageDecryptor = bobDecryptor,
        config: GossipConfig = GossipConfig(presenceIntervalMs = 3_600_000),
    ) = GossipEngine(
        transport = transport,
        store = alertStore,
        verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
        nowSeconds = { nowSec },
        nowMs = { nowMillis },
        onAlert = { error("message tests must not produce alerts") },
        localDevice = { LocalDevice(name = "TEST-SELF") },
        config = config,
        messageDecryptor = decryptor,
        messageStore = messageStore,
        onMessage = { fingerprint, text, sentAtMs -> notified += Triple(fingerprint, text, sentAtMs) },
    )

    /** Bounded virtual-time advance (see GossipEngineTest.settle). */
    private suspend fun TestScope.settle() {
        advanceTimeBy(40_000)
    }

    /**
     * Reassemble the FIRST round of whatever the engine broadcast (the queue
     * worker repeats the envelope for the whole broadcast window). The relay
     * envelope has the same size as [originalBody]'s TYPE_MESSAGE envelope,
     * so the chunk count is identical.
     */
    private fun relayedEnvelope(originalBody: ByteArray): ByteArray? {
        val asm = FragmentAssembler(10_000) { 0L }
        var out: ByteArray? = null
        val chunksPerRound = Fragmenter.fragment(
            EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, 0, originalBody),
        ).size
        for (chunk in transport.sentChunks.take(chunksPerRound)) {
            out = asm.offer("RELAY", chunk) ?: out
        }
        return out
    }

    private fun aliceEnvelope(body: ByteArray, hops: Int, sourceId: String) {
        transport.emitEnvelope(
            EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, hops, body),
            sourceId,
        )
    }

    @Test
    fun decryptableMessageIsStoredNotifiedAndRelayedWithHopPlusOne() = runTest {
        val engine = engine()
        engine.start(backgroundScope)
        nowMillis = 5_000L

        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), 0xAABB, "hello mesh")
        aliceEnvelope(body, hops = 0, sourceId = "PEER-ALICE")
        settle()

        val fingerprint = x25519Fingerprint(alicePub)

        // Stored exactly once, inbound, keyed by the sender's fingerprint.
        val thread = messageStore.thread(fingerprint)
        assertEquals(1, thread.size)
        assertEquals(MessageRecord.DIR_IN, thread[0].direction)
        assertEquals("hello mesh", thread[0].text)
        // No PRESENCE seen → registry name unknown → peerName = fingerprint.
        assertEquals(fingerprint, thread[0].peerName)
        assertEquals(5_000L, thread[0].sentAtMs)
        assertNull(thread[0].readAtMs)

        // Decryptor called once, notification hook fired once.
        assertEquals(1, decryptCalls)
        assertEquals(1, notified.size)
        assertEquals(Triple(fingerprint, "hello mesh", 5_000L), notified[0])

        // Relayed exactly once at hop 1, body preserved byte-for-byte.
        assertEquals(1, engine.relayCount)
        val relayed = assertNotNull(relayedEnvelope(body))
        val parsed = assertNotNull(EnvelopeV2.unwrap(relayed))
        assertEquals(EnvelopeV2.TYPE_MESSAGE, parsed.type)
        assertEquals(1, parsed.hops)
        assertContentEquals(body, parsed.body)

        // No alert leaked through the message pipeline.
        assertEquals(0, alertStore.inbox().size)
    }

    /** Fixture: Bob's X25519 public key matching [bobPriv]. */
    private fun bobPubOf(): ByteArray = MessageCrypto.publicKeyFromPrivate(bobPriv)

    @Test
    fun duplicateMessageIsProcessedOnce() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), 0x1111, "once only")
        val envelope = EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, 0, body)
        transport.emitEnvelope(envelope, "PEER-A")
        settle()
        // Same msgId retransmitted by the same peer → global dedup.
        transport.emitEnvelope(envelope, "PEER-A")
        settle()

        assertEquals(1, decryptCalls)
        assertEquals(1, messageStore.thread(x25519Fingerprint(alicePub)).size)
        assertEquals(1, notified.size)
        assertEquals(1, engine.relayCount) // dedup happens before the relay gate
    }

    @Test
    fun sameMsgIdFromDifferentSourcesIsProcessedOnce() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), 0x2222, "global dedup")
        transport.emitEnvelope(EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, 0, body), "PEER-A")
        settle()
        // Same msgId arriving from ANOTHER source must not be processed twice.
        transport.emitEnvelope(EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, 0, body), "PEER-B")
        settle()

        assertEquals(1, decryptCalls)
        assertEquals(1, messageStore.thread(x25519Fingerprint(alicePub)).size)
        assertEquals(1, notified.size)
        assertEquals(1, engine.relayCount)
    }

    @Test
    fun undecryptableMessageIsDiscardedSilentlyButStillRelayed() = runTest {
        // Reject-all decryptor: the engine does not hold Bob's key.
        val engine = engine(decryptor = MessageDecryptor { _, _, _ -> null })
        engine.start(backgroundScope)

        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), 0x3333, "not for me")
        aliceEnvelope(body, hops = 0, sourceId = "PEER-A")
        settle()

        // Silent discard: nothing stored, no notification, no error surfaced.
        assertTrue(messageStore.conversations().isEmpty())
        assertTrue(notified.isEmpty())

        // BUT the relay precedes decryption: a non-recipient still forwards.
        assertEquals(1, engine.relayCount)
        val relayed = assertNotNull(relayedEnvelope(body))
        val parsed = assertNotNull(EnvelopeV2.unwrap(relayed))
        assertEquals(EnvelopeV2.TYPE_MESSAGE, parsed.type)
        assertEquals(1, parsed.hops)
        assertContentEquals(body, parsed.body)
    }

    @Test
    fun messageHopBoundIsTwoRelayAtOneStoreAtTwo() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        // hops = 1 (< maxMessageHops = 2) → relayed at hop 2.
        val body1 = MessageCrypto.encrypt(alicePriv, bobPubOf(), 101L, "hop one")
        aliceEnvelope(body1, hops = 1, sourceId = "P1")
        settle()
        assertEquals(1, engine.relayCount)
        val relayed = assertNotNull(relayedEnvelope(body1))
        val parsed = assertNotNull(EnvelopeV2.unwrap(relayed))
        assertEquals(2, parsed.hops)
        assertContentEquals(body1, parsed.body)

        // hops = 2 (== maxMessageHops) → stored + notified, NEVER relayed.
        val body2 = MessageCrypto.encrypt(alicePriv, bobPubOf(), 102L, "hop two")
        aliceEnvelope(body2, hops = 2, sourceId = "P2")
        settle()

        assertEquals(1, engine.relayCount) // unchanged: no second relay job
        val fingerprint = x25519Fingerprint(alicePub)
        assertEquals(2, messageStore.thread(fingerprint).size)
        assertEquals(2, notified.size)
    }

    @Test
    fun sendMessageBroadcastsMessageEnvelopeHopZeroAndCompletes() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), 0x4444, "outbound")
        val envelope = EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, 0, body)
        val chunksPerRound = Fragmenter.fragment(envelope).size
        // Exact number of rounds so the chunk count is deterministic.
        val durationMs = chunksPerRound * 180L * 2

        val id = engine.sendMessage(body, label = "dm test", durationMs = durationMs)
        settle()

        // Queue item finished successfully as a MESSAGE transmission.
        val item = engine.queue.items.value.first { it.id == id }
        assertEquals(TransmissionKind.MESSAGE, item.kind)
        assertEquals(TransmissionState.DONE, item.state)
        assertTrue(item.isSuccess)

        // First transport round = the envelope: TYPE_MESSAGE, hop 0, exact body.
        val sent = assertNotNull(relayedEnvelope(body))
        val parsed = assertNotNull(EnvelopeV2.unwrap(sent))
        assertEquals(EnvelopeV2.TYPE_MESSAGE, parsed.type)
        assertEquals(0, parsed.hops)
        assertContentEquals(body, parsed.body)
        assertEquals(2 * chunksPerRound, transport.sentChunks.size)
    }

    @Test
    fun sendMessageRejectsGarbageBody() = runTest {
        val engine = engine()
        // 10 bytes < MIN_SIZE → MessageBody.decode throws → rethrown as IAE,
        // and nothing is enqueued.
        assertFailsWith<IllegalArgumentException> {
            engine.sendMessage(ByteArray(10), label = "bad")
        }
        assertTrue(engine.queue.items.value.isEmpty())
    }

    @Test
    fun presenceCarriesX25519KeyToTheRegistry() = runTest {
        val engine = engine()
        engine.start(backgroundScope)

        val record = PresenceRecord(
            name = "ALICE",
            role = PresenceRecord.ROLE_USER,
            versionMajor = 0,
            versionMinor = 0,
            versionPatch = 0,
            x25519Pub = alicePub,
        )
        transport.emitEnvelope(
            EnvelopeV2.wrap(EnvelopeV2.TYPE_PRESENCE, 0, PresenceRecord.encode(record)),
            "PEER-ALICE",
        )
        settle()

        val entry = engine.registry.peers().single { it.deviceId == "PEER-ALICE" }
        assertNotNull(entry.x25519Pub)
        assertContentEquals(alicePub, entry.x25519Pub!!)

        // Fingerprint is consistent with the advertised key: 8 lowercase hex chars.
        val fingerprint = x25519Fingerprint(entry.x25519Pub!!)
        assertEquals(8, fingerprint.length)
        assertEquals(fingerprint.lowercase(), fingerprint)
        assertTrue(fingerprint.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(fingerprint, x25519Fingerprint(alicePub))

        assertEquals(0, engine.relayCount) // PRESENCE is never relayed
    }

    @Test
    fun decryptedMessageEmitsAckAndSenderReceivesAckCallback() = runTest {
        val receiverEngine = engine()
        receiverEngine.start(backgroundScope)

        val ackedMsgIds = mutableListOf<Long>()
        val senderTransport = FakeTransport()
        val senderEngine = GossipEngine(
            transport = senderTransport,
            store = InMemoryAlertStore(),
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = { },
            localDevice = { LocalDevice(name = "ALICE") },
            config = GossipConfig(presenceIntervalMs = 3_600_000),
            onMessageAck = { ackedMsgIds += it },
        )
        senderEngine.start(backgroundScope)

        val msgId = 0x1234_5678_9ABC_DEF0L
        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), msgId, "ping ack")
        aliceEnvelope(body, hops = 0, sourceId = "PEER-ALICE")
        settle()

        // Receiver must have emitted a TYPE_ACK envelope in transport.sentChunks.
        val ackEnvelopes = Fragmenter.fragment(ByteArray(0)) // unused, inspect sentChunks via FragmentAssembler
        val asm = FragmentAssembler(10_000) { nowMillis }
        val completed = transport.sentChunks.mapNotNull { asm.offer("BOB", it) }
        val ackEnv = completed.firstOrNull { EnvelopeV2.unwrap(it)?.type == EnvelopeV2.TYPE_ACK }
        assertNotNull(ackEnv, "receiver must emit a TYPE_ACK envelope after decrypting")

        // Feed that ACK envelope to senderEngine → onMessageAck must fire with msgId.
        senderTransport.emitEnvelope(ackEnv, "PEER-BOB")
        settle()
        assertEquals(listOf(msgId), ackedMsgIds)
    }

    @Test
    fun tracerTelemetryIsRelayedAndNotifiedWithoutMessageStoreInsertOrAck() = runTest {
        val engine = engine()
        engine.start(backgroundScope)
        nowMillis = 7_000L

        val tracerPayload = "[TRC]v2|49.3827|1.0747|1797498566"
        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), 0x5566, tracerPayload)
        aliceEnvelope(body, hops = 0, sourceId = "PEER-ALICE")
        settle()

        val fingerprint = x25519Fingerprint(alicePub)
        assertTrue(messageStore.thread(fingerprint).isEmpty(), "la télémétrie Tracer ne doit pas polluer le fil de messages")
        assertEquals(listOf(Triple(fingerprint, tracerPayload, 7_000L)), notified)

        val relayed = relayedEnvelope(body)
        assertNotNull(relayed, "la télémétrie Tracer doit tout de même être relayée")
        val unwrappedRelay = assertNotNull(EnvelopeV2.unwrap(relayed))
        assertEquals(EnvelopeV2.TYPE_MESSAGE, unwrappedRelay.type)
        assertEquals(1, unwrappedRelay.hops)

        val asm = FragmentAssembler(10_000) { nowMillis }
        val completed = transport.sentChunks.mapNotNull { asm.offer("BOB", it) }
        val ackEnv = completed.firstOrNull { EnvelopeV2.unwrap(it)?.type == EnvelopeV2.TYPE_ACK }
        assertNull(ackEnv, "la télémétrie Tracer ne doit pas émettre de TYPE_ACK")
    }

    @Test
    fun manualLocationShareIsStoredNotifiedAndAcked() = runTest {
        val engine = engine()
        engine.start(backgroundScope)
        nowMillis = 8_000L

        val manualPayload = "[LOC]v2|49.3827|1.0747|1797498566"
        val body = MessageCrypto.encrypt(alicePriv, bobPubOf(), 0x7788, manualPayload)
        aliceEnvelope(body, hops = 0, sourceId = "PEER-ALICE")
        settle()

        val fingerprint = x25519Fingerprint(alicePub)
        val thread = messageStore.thread(fingerprint)
        assertEquals(1, thread.size)
        assertEquals(manualPayload, thread[0].text)
        assertEquals(listOf(Triple(fingerprint, manualPayload, 8_000L)), notified)

        val asm = FragmentAssembler(10_000) { nowMillis }
        val completed = transport.sentChunks.mapNotNull { asm.offer("BOB", it) }
        val ackEnv = completed.firstOrNull { EnvelopeV2.unwrap(it)?.type == EnvelopeV2.TYPE_ACK }
        assertNotNull(ackEnv, "un partage manuel de position doit émettre un TYPE_ACK")
    }
}