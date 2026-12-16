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
    val sliceIntervalMs: Long = 180,
    /** Demo sender: broadcast a signed alert for ~30 s (DM-2). */
    val senderBroadcastMs: Long = 30_000,
    /**
     * Relay window: a forwarding peer rebroadcasts for ~12 s. Bounded on
     * purpose: with 11 slices per round that is ~6 full passes — enough
     * redundancy for phones in the same room, while shortening the half-duplex
     * blind windows each device suffers while transmitting.
     */
    val relayBroadcastMs: Long = 12_000,
    /** Fragments incomplete after this delay are dropped (anti-stall). */
    val assemblyTimeoutMs: Long = 10_000,
    /** Idle presence beacon: keeps the peer list alive (DM hardware tests). */
    val beaconIntervalMs: Long = 5_000,
    /** How long each beacon burst lasts (one slice is enough: the set keeps
     *  advertising the beacon chunk until the next sendAdvChunk replaces it). */
    val beaconBroadcastMs: Long = 250,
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
    private val onPeerSeen: (sourceId: String, rssi: Int) -> Unit = { _, _ -> },
    private val config: GossipConfig = GossipConfig(),
) {
    private val assembler = FragmentAssembler(config.assemblyTimeoutMs, nowMs)

    /** alertId → peers we already relayed this alert for (single-forward rule). */
    private val relayedBy = mutableMapOf<Long, MutableSet<String>>()

    /** Number of alerts forwarded by this device (debug/stats). */
    var relayCount: Int = 0
        private set

    /** True while an alert/relay broadcast owns the advertiser (beacon guard). */
    private var broadcastActive = false

    /** Start scanning + periodic fragment purge on [scope]. */
    fun start(scope: CoroutineScope) {
        scope.launch {
            transport.inbound().collect { raw ->
                onPeerSeen(raw.sourceId, raw.rssi)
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
        // Idle presence beacon: lets peers appear in "Detected devices" before
        // any alert is sent. Best-effort guard: a beacon that overlaps a real
        // broadcast is simply dropped by the receiver's reassembler (chunk
        // restart), and alerts repeat for ~12 s, so delivery is unaffected.
        scope.launch {
            while (isActive) {
                delay(config.beaconIntervalMs)
                if (!broadcastActive) sendBeacon()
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
        broadcastActive = true
        try {
            val chunks = Fragmenter.fragment(envelope)
            // One full slice per chunk: the controller samples advertising
            // data once per interval (~100 ms), so back-to-back updates
            // collapse into a single transmitted chunk and the receiver
            // could never reassemble the envelope (verified on hardware).
            val rounds = maxOf(1, (durationMs / (chunks.size * config.sliceIntervalMs)).toInt())
            repeat(rounds) {
                for (chunk in chunks) {
                    transport.sendAdvChunk(chunk)
                    delay(config.sliceIntervalMs)
                }
            }
        } finally {
            broadcastActive = false
        }
    }

    /**
     * Idle presence beacon: a single-byte envelope that no receiver can
     * assemble into a valid alert (Envelope.unwrap rejects any size != 86),
     * so it exists purely to make this device visible in peers' scan feeds
     * (onPeerSeen fires before reassembly completes).
     */
    private suspend fun sendBeacon() {
        broadcastEnvelope(byteArrayOf(BEACON_MARKER), config.beaconBroadcastMs)
    }

    private companion object {
        /** Not a valid envelope marker; receivers silently drop it. */
        const val BEACON_MARKER: Byte = 0x00
    }
}