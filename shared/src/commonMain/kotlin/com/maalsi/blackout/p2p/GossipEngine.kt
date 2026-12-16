package com.maalsi.blackout.p2p

import com.maalsi.blackout.data.AlertStore
import com.maalsi.blackout.data.ReceivedAlert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class GossipConfig(
    /** RFC: hopCount ≤ 3 — an alert received with hops == maxHops is never forwarded. */
    val maxHops: Int = 3,
    val sliceIntervalMs: Long = 250,
    /** Demo sender: broadcast a signed alert for ~30 s (DM-2). */
    val senderBroadcastMs: Long = 30_000,
    /** Relay window: a forwarding peer rebroadcasts for the same duration. */
    val relayBroadcastMs: Long = 30_000,
    /** Fragments incomplete after this delay are dropped (anti-stall). */
    val assemblyTimeoutMs: Long = 10_000,
)

/**
 * Epidemic store-and-forward gossip engine (commonMain, transport-agnostic).
 *
 * Pipeline per inbound advertisement:
 *   scan → fragment reassembly (per source, timeout) → envelope parse →
 *   Ed25519 verify against pinned MAALSI key → TTL check → dedup via
 *   `seen_alerts` → inbox insert → local notification → re-relay with
 *   hopCount+1 (only for peers not yet seen for this alertId, hopCount ≤ 3).
 *
 * Relay targeting note: BLE advertising is omnidirectional, so "only to peers
 * not yet seen for this alertId" is enforced per (alertId, sourceId) pair —
 * each forwarding peer relays a given alert at most once, and receivers that
 * already stored it neither notify nor relay again. Combined with hopCount ≤ 3
 * this bounds the epidemic flood. See docs/DEMO-P2.md.
 */
class GossipEngine(
    private val transport: BleTransport,
    private val store: AlertStore,
    private val verifier: AlertVerifier,
    private val nowSeconds: () -> Long,
    private val nowMs: () -> Long,
    private val onAlert: suspend (ReceivedAlert) -> Unit,
    private val onPeerSeen: (String) -> Unit = {},
    private val config: GossipConfig = GossipConfig(),
) {
    private val assembler = FragmentAssembler(config.assemblyTimeoutMs, nowMs)

    /** alertId → peers we already relayed this alert for (single-forward rule). */
    private val relayedBy = mutableMapOf<Long, MutableSet<String>>()

    /** Number of alerts forwarded by this device (debug/stats). */
    var relayCount: Int = 0
        private set

    /** Start scanning + periodic fragment purge on [scope]. */
    fun start(scope: CoroutineScope) {
        scope.launch {
            transport.inbound().collect { raw ->
                onPeerSeen(raw.sourceId)
                val envelope = assembler.offer(raw.sourceId, raw.data) ?: return@collect
                // Handle off the collector so a 30 s relay never blocks scanning.
                scope.launch { handleEnvelope(envelope, raw.sourceId) }
            }
        }
        scope.launch {
            while (isActive) {
                delay(config.assemblyTimeoutMs / 2)
                assembler.purgeExpired()
            }
        }
    }

    /**
     * Demo sender: broadcast an already-signed 85-byte payload (hopCount 0)
     * for [durationMs]. Called from the app's sender section; runs in the
     * caller's scope (MeshService / controller).
     */
    suspend fun publishSigned(signedPayload: ByteArray, durationMs: Long = config.senderBroadcastMs) {
        broadcastEnvelope(Envelope.wrap(hops = 0, signedPayload = signedPayload), durationMs)
    }

    private suspend fun handleEnvelope(envelope: ByteArray, sourceId: String) {
        val (hops, signed) = Envelope.unwrap(envelope) ?: return
        val payload = try {
            AlertPayloadCodec.decode(signed)
        } catch (_: IllegalArgumentException) {
            return // malformed → drop, never display
        }
        if (!verifier.verify(payload)) return // untrusted signature → drop
        if (payload.isExpiredAt(nowSeconds())) return // TTL expired → drop
        if (store.isSeen(payload.alertId)) return // dedup: silent, no notify, no relay

        val received = ReceivedAlert(
            alertId = payload.alertId,
            issuedAt = payload.issuedAt,
            ttlSec = payload.ttlSec,
            severity = payload.severity,
            category = payload.category,
            langId = payload.langId,
            textRef = payload.textRef,
            payload = signed,
            receivedAt = nowSeconds(),
            hops = hops,
        )
        if (!store.insertAlert(received)) return // lost a race → ignore
        store.markSeen(payload.alertId, nowSeconds())
        onAlert(received)

        // Epidemic relay: hopCount+1, peers not yet seen for this alertId, hop ≤ 3.
        if (hops < config.maxHops && shouldRelay(payload.alertId, sourceId)) {
            relayCount++
            broadcastEnvelope(Envelope.wrap(hops + 1, signed), config.relayBroadcastMs)
        }
    }

    private fun shouldRelay(alertId: Long, sourceId: String): Boolean =
        relayedBy.getOrPut(alertId) { mutableSetOf() }.add(sourceId)

    private suspend fun broadcastEnvelope(envelope: ByteArray, durationMs: Long) {
        val chunks = Fragmenter.fragment(envelope)
        val rounds = maxOf(1, (durationMs / config.sliceIntervalMs).toInt())
        repeat(rounds) {
            for (chunk in chunks) transport.sendAdvChunk(chunk)
            delay(config.sliceIntervalMs)
        }
    }
}