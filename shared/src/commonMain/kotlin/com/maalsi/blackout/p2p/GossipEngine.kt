package com.maalsi.blackout.p2p

import com.maalsi.blackout.data.AlertHistoryRecord
import com.maalsi.blackout.data.AlertStore
import com.maalsi.blackout.data.InMemoryMessageStore
import com.maalsi.blackout.data.MessageRecord
import com.maalsi.blackout.data.MessageStore
import com.maalsi.blackout.data.ReceivedAlert
import com.maalsi.blackout.data.TracerMarker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** This device's identity as broadcast in PRESENCE records (docs/P4A-PLAN.md §4). */
data class LocalDevice(
    val name: String,
    val role: Int = PresenceRecord.ROLE_USER,
    val versionMajor: Int = 0,
    val versionMinor: Int = 0,
    val versionPatch: Int = 0,
    /** P4b: X25519 public key advertised for private messaging (null = legacy). */
    val x25519Pub: ByteArray? = null,
    /**
     * Security fix #1: Ed25519 public key advertised in v2 signed PRESENCE
     * records (null = advertise unsigned/legacy).
     */
    val pubKeyEd25519: ByteArray? = null,
    /**
     * Security fix #1: Ed25519 private seed (32 bytes) used by [GossipEngine]
     * to sign PRESENCE records; required together with [pubKeyEd25519].
     */
    val ed25519Priv: ByteArray? = null,
)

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
    /**
     * P4a: PRESENCE interval — replaces the v1 one-byte idle beacon. Every
     * [presenceIntervalMs] this device advertises its identity record (name,
     * role, app version) so peers' DHT-lite registry stays fresh; ~4 chunks at
     * most, emitted only while the advertiser is idle.
     */
    val presenceIntervalMs: Long = 15_000,
    /** Delay before the first PRESENCE burst (null = same as [presenceIntervalMs]). */
    val initialPresenceDelayMs: Long? = null,
    /** Whether hearing an unknown BLE source triggers an early PRESENCE reply. */
    val replyToUnknownSource: Boolean = false,
    /** How long each PRESENCE burst lasts (a record is ≤ 2 slices). */
    val presenceBroadcastMs: Long = 600,
    /**
     * P4b: hop bound for private messages — stricter than alerts (≤ 2 vs ≤ 3):
     * DMs do not need to travel far, and every observed relay is metadata.
     */
    val maxMessageHops: Int = 2,
    /** Délais successifs (ms) pour les rafales PRESENCE au démarrage (vide = désactivé). */
    val startupPresenceDelaysMs: List<Long> = emptyList(),
)

/**
 * Audit fix 1/4 — live engine/transport health snapshot, sampled for the
 * "Mesh diagnostics" screen via [GossipEngine.health]. Single source of
 * truth for the radio's observable state; [MeshUiState] mirrors it.
 */
data class EngineHealth(
    /** True while the inbound scan collector is armed (not in a retry delay). */
    val scanRunning: Boolean = false,
    /** Last scan/transmission failure reason, null when none seen. */
    val lastScanError: String? = null,
    /** Wall-clock (ms) of [lastScanError]; 0 = never. */
    val lastErrorAtMs: Long = 0,
    /** True while an alert/relay/presence broadcast owns the advertiser. */
    val advertisingActive: Boolean = false,
    /** TX power level of the active advertising set (null = idle). */
    val txPowerLevel: Int? = null,
    /** Inbound advertisement chunks received since [GossipEngine.start]. */
    val chunksReceived: Long = 0,
    /** Alerts/messages forwarded by this device (epidemic relay count). */
    val relayCount: Int = 0,
    /** Error of the most recent FAILED transmission, null when none. */
    val lastTransmissionError: String? = null,
    /** État de santé du transport Wi-Fi Direct hybride. */
    val wifi: WifiDirectHealth = WifiDirectHealth(),
)

/**
 * Epidemic store-and-forward gossip engine, version 2 (P4a — docs/P4A-PLAN.md).
 *
 * Pipeline per inbound advertisement:
 *   scan → fragment reassembly (per source, timeout) → [EnvelopeV2] parse →
 *   type dispatch:
 *     PRESENCE → [PeerRegistry.applyPresence] (DHT-lite: name/role/version),
 *     ALERT    → Ed25519 verify (pinned MAALSI key) → TTL check → dedup via
 *                `seen_alerts` / revision check vs `alert_history` → inbox
 *                upsert → local notification → re-relay with hopCount+1
 *                (single-forward per source, hop ≤ 3),
 *     MESSAGE  → P4b private message: dedup by msgId (in-memory set),
 *                epidemic relay (single-forward per source, hop ≤ 2 —
 *                relayed even when undecryptable: the recipient may be
 *                further away), decrypt via [MessageDecryptor] → store →
 *                notify; AEAD failure = silent discard.
 *
 * Transmissions go through the asynchronous [TransmissionQueue]: a single
 * worker coroutine owns the advertiser (BLE is half-duplex), so publishing an
 * alert never blocks the caller and the UI can show per-chunk progress.
 *
 * Relay targeting note: BLE advertising is omnidirectional, so "only to peers
 * not yet seen for this alertId" is enforced per (alertId, sourceId) pair —
 * each forwarding peer relays a given alert (or revision) at most once.
 * Combined with hopCount ≤ 3 this bounds the epidemic flood.
 */
class GossipEngine(
    private val transport: BleTransport,
    private val store: AlertStore,
    private val verifier: AlertV2Verifier,
    private val nowSeconds: () -> Long,
    private val nowMs: () -> Long,
    private val onAlert: suspend (ReceivedAlert) -> Unit,
    private val onPeerSeen: (sourceId: String, rssi: Int) -> Unit = { _, _ -> },
    /** Current identity (name/role/version) — read live so renames apply immediately. */
    private val localDevice: () -> LocalDevice,
    private val config: GossipConfig = GossipConfig(),
    /**
     * P4b: decryption seam for TYPE_MESSAGE bodies (X25519 + AES-GCM, wired
     * app-side). The default rejects everything — alerts-only engines are
     * unaffected.
     */
    private val messageDecryptor: MessageDecryptor = MessageDecryptor { _, _, _ -> null },
    /** P4b: persistence for decrypted inbound messages. */
    private val messageStore: MessageStore = InMemoryMessageStore(),
    /** P4b: notification hook for decrypted inbound messages. */
    private val onMessage: suspend (fingerprint: String, text: String, sentAtMs: Long) -> Unit =
        { _, _, _ -> },
    /**
     * F7b: durability for in-flight transmissions — non-terminal queue jobs
     * are saved here and resumed by [start] (paired with the app's
     * BOOT_COMPLETED receiver). Null = no persistence (tests).
     */
    private val queuePersistence: QueuePersistence? = null,
    /**
     * Security fix #1: Ed25519 signing seam for v2 PRESENCE records —
     * `(seed, canonicalPayload) -> signature`, wired app-side (BC lives in
     * androidMain). Null = advertise unsigned (legacy behaviour); a null
     * RESULT also falls back to the unsigned format, never a half-signed v2.
     */
    private val ed25519Sign: ((seed: ByteArray, payload: ByteArray) -> ByteArray?)? = null,
    /**
     * Security fix #1: Ed25519 verification seam for inbound v2 PRESENCE
     * records — `(publicKey, canonicalPayload, signature) -> Boolean`.
     * Null/false = the record is accepted as unverified (legacy fallback).
     */
    private val ed25519Verify: ((publicKey: ByteArray, payload: ByteArray, signature: ByteArray) -> Boolean)? = null,
    /** Callback invoked when a delivery ACK (TYPE_ACK) arrives for an outbound msgId. */
    private val onMessageAck: suspend (msgId: Long) -> Unit = {},
    /** Transport Wi-Fi Direct optionnel pour le mode hybride BLE + Wi-Fi P2P. */
    private val wifiTransport: EnvelopeTransport? = null,
) {
    private val assembler = FragmentAssembler(config.assemblyTimeoutMs, nowMs)
    private val assemblerMutex = Mutex()
    private val broadcastMutex = Mutex()
    private val envelopeMutex = Mutex()
    private val schedulerMutex = Mutex()
    private val replyJobsMutex = Mutex()

    /**
     * Audit cause #8 — advertising duty cycle: idle backoff 100 ms → 2.5 s,
     * reset on any traffic. Applied to the transport's advertising set by the
     * purge tick and around every broadcast.
     */
    private val advertiseScheduler = AdvertiseScheduler()

    /** DHT-lite peer table (docs/P4A-PLAN.md §7), fed by scan + PRESENCE. */
    val registry = PeerRegistry(nowMs)

    /** Asynchronous transmission queue (docs/P4A-PLAN.md §8). */
    val queue = TransmissionQueue(nowMs, queuePersistence)

    /**
     * Audit fix 1 — live health snapshot (diagnostics screen). Updated on
     * scan events, transmission results and refreshed every purge tick so
     * transport-level fields (tx power, advertising) stay near-live.
     */
    private val _health = MutableStateFlow(EngineHealth())
    val health: StateFlow<EngineHealth> = _health.asStateFlow()

    /**
     * Audit fix 1 — inbound advertisement chunks seen since [start]
     * (diagnostics "received pubs" counter). Single writer (the scan
     * collector); racy reads only ever lag a diagnostic counter by one.
     */
    private var chunksReceived = 0L

    /** Audit fix 1 — error of the most recent failed transmission (diagnostics). */
    var lastTransmissionError: String? = null
        private set

    /** alertId → peers we already relayed this alert for (single-forward rule). */
    private val relayedBy = mutableMapOf<Long, MutableSet<String>>()

    /**
     * P4b dedup: msgIds already processed (volatile set — an app restart may
     * cause one isolated re-relay, harmless for ephemeral demo messages).
     * relayedMessages keeps the single-forward rule per (msgId, sourceId).
     */
    private val seenMessages = mutableSetOf<Long>()
    private val relayedMessages = mutableMapOf<Long, MutableSet<String>>()
    private val seenAcks = mutableSetOf<Long>()
    private val relayedAcks = mutableMapOf<Long, MutableSet<String>>()

    private var cachedPresenceEnvelope: ByteArray? = null
    private var cachedPresenceKey: String? = null
    private var cachedPresenceAtMs: Long = 0L

    @Volatile
    private var lastPresenceSentAtMs: Long = 0L

    /** Number of alerts forwarded by this device (debug/stats). */
    var relayCount: Int = 0
        private set

    /** True while an alert/relay/presence broadcast owns the advertiser. */
    @Volatile
    private var broadcastActive = false

    /** Indique qu'une annonce PRESENCE a été différée car le canal BLE était occupé. */
    @Volatile
    private var presenceDeferred = false

    /** Indique qu'une invitation Wi-Fi Direct a été différée car le canal BLE était occupé. */
    @Volatile
    private var inviteDeferred = false

    /** Dernière invitation Wi-Fi Direct à diffuser lors du rattrapage après vidage de la file. */
    @Volatile
    private var lastWifiInvite: WifiInvite? = null

    /** Cache de déduplication des annonces PRESENCE récentes (clé → (hash, horodatage ms)). */
    private val recentPresenceHashes = LinkedHashMap<String, Pair<Int, Long>>()

    /** Clé composite de déduplication des invitations Wi-Fi Direct reçues. */
    private data class WifiInviteKey(val goFingerprint: String, val port: Int, val ssid: String)

    /** Cache de déduplication des invitations Wi-Fi Direct récentes (clé → horodatage ms). */
    private val recentWifiInvites = LinkedHashMap<WifiInviteKey, Long>()

    /** Tâches de debounce anti-collision pour `replyToUnknownSource`, indexées par `sourceId`. */
    private val pendingReplyJobs = mutableMapOf<String, Job>()

    /** Start scan supervision, queue worker, PRESENCE loop and fragment purge on [scope]. */
    fun start(scope: CoroutineScope) {
        // Audit cause #8: the idle clock starts at engine start (a fresh boot
        // is not "busy" — the ladder must be able to back off from tick one).
        advertiseScheduler.onTraffic(nowMs())
        scope.launch {
            superviseScan(scope)
        }
        scope.launch {
            while (isActive) {
                delay(config.assemblyTimeoutMs / 2)
                assemblerMutex.withLock { assembler.purgeExpired() }
                // Purge TTL indépendante du Wi-Fi Direct pour éviter toute rétention de pairs expirés.
                registry.pruneExpired()
                if (wifiTransport != null) {
                    notifyWifiPresenceHint()
                }
                // Audit cause #8: advertising duty cycle — own transmissions
                // count as traffic (fast interval), otherwise the ladder
                // backs off while the mesh is idle.
                if (broadcastActive || queue.busy) {
                    schedulerMutex.withLock { advertiseScheduler.onTraffic(nowMs()) }
                } else {
                    applyAdvertiseInterval()
                }
                // Audit fix 1: refresh transport-level health fields (tx
                // power, advertising state) on the same slow tick.
                publishHealth()
            }
        }
        // Queue worker: one advertiser at a time (BLE half-duplex).
        scope.launch {
            // F7b: resume jobs that were in flight when the process died
            // (crash / LMK / reboot) BEFORE the worker loop drains the channel.
            queue.restore()
            while (isActive) {
                val job = queue.take()
                try {
                    queue.start(job)
                    val sentOverWifi = wifiTransport?.let {
                        try {
                            it.send(job.envelope, excludeSourceId = job.excludeSourceId)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Exception) {
                            false
                        }
                    } ?: false
                    try {
                        broadcastMutex.withLock {
                            broadcastEnvelope(job.envelope, job.durationMs, jobId = job.id)
                        }
                        queue.complete(job.id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (bleError: Exception) {
                        if (sentOverWifi) {
                            queue.complete(job.id)
                        } else {
                            throw bleError
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Audit fix 1: keep the failure reason for diagnostics
                    // (was: silently discarded) instead of losing it.
                    lastTransmissionError =
                        "${job.kind.name.lowercase()}: ${error::class.simpleName}: ${error.message}"
                    publishHealth()
                    // P4d: user-visible transmissions (message/alert) that failed
                    // because every link was down (phone asleep: Wi-Fi Direct
                    // group gone, BLE throttled by Doze) are parked in WAITING
                    // — non-terminal, persisted — and auto-retried with backoff
                    // by the retry supervisor instead of dying as FAILED.
                    // RELAY self-heals through the epidemic; everything else
                    // still fails for good (manual retry stays available).
                    val nextDelayMs = if (job.kind in TransmissionRetryPolicy.retryableKinds) {
                        TransmissionRetryPolicy.nextDelayMs(job.attempts + 1)
                    } else {
                        null
                    }
                    if (nextDelayMs != null) {
                        queue.scheduleRetry(job.id, nowMs() + nextDelayMs)
                    } else {
                        queue.fail(job.id)
                    }
                }
                if (presenceDeferred &&
                    !broadcastActive &&
                    !queue.busy &&
                    queue.items.value.none { !it.isFinished }
                ) {
                    presenceDeferred = false
                    try {
                        sendPresence()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                    }
                }
                val deferredInvite = lastWifiInvite
                if (inviteDeferred &&
                    deferredInvite != null &&
                    !broadcastActive &&
                    !queue.busy &&
                    queue.items.value.none { !it.isFinished }
                ) {
                    inviteDeferred = false
                    try {
                        sendWifiInvite(deferredInvite)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                    }
                }
            }
        }
        // P4d retry supervisor: re-enqueue WAITING transmissions when their
        // backoff elapsed, and IMMEDIATELY when the Wi-Fi Direct link comes
        // back up (connected peers 0 → ≥1) so a message queued while the
        // group was down goes out seconds after reconnection instead of
        // waiting for the backoff.
        scope.launch {
            var lastWifiPeers = 0
            while (isActive) {
                val wifiPeers = wifiTransport?.health?.value?.connectedPeers ?: 0
                val linkJustUp = wifiPeers > 0 && lastWifiPeers == 0
                queue.retryDueWaiting(force = linkJustUp)
                lastWifiPeers = wifiPeers
                delay(RETRY_SUPERVISOR_INTERVAL_MS)
            }
        }
        // PRESENCE loop (replaces the v1 idle beacon): keeps this device in
        // peers' registries. Skipped while a real transmission owns the
        // advertiser; a missed beat is deferred until the queue drains.
        scope.launch {
            delay(config.initialPresenceDelayMs ?: config.presenceIntervalMs)
            if (config.startupPresenceDelaysMs.isNotEmpty()) {
                triggerOrDeferPresence()
                for (startupDelayMs in config.startupPresenceDelaysMs) {
                    if (!isActive) return@launch
                    delay(startupDelayMs)
                    triggerOrDeferPresence()
                }
                delay(config.presenceIntervalMs)
            }
            while (isActive) {
                triggerOrDeferPresence()
                delay(config.presenceIntervalMs)
            }
        }
        if (wifiTransport != null) {
            scope.launch {
                wifiTransport.inbound().collect { item ->
                    scope.launch { handleEnvelope(item.envelope, item.sourceId) }
                }
            }
            scope.launch {
                wifiTransport.health.collect { wifiHealth ->
                    publishHealth { it.copy(wifi = wifiHealth) }
                }
            }
        }
    }

    /** Arrête les tâches de réponse différée et ferme le transport Wi-Fi Direct éventuel. */
    fun stop() {
        if (replyJobsMutex.tryLock()) {
            try {
                for (job in pendingReplyJobs.values) {
                    job.cancel()
                }
                pendingReplyJobs.clear()
            } finally {
                replyJobsMutex.unlock()
            }
        } else {
            pendingReplyJobs.values.toList().forEach { it.cancel() }
        }
        wifiTransport?.close()
    }

    /**
     * Audit fix 1 — scan supervision: wraps `transport.inbound()` in a
     * restart loop so a scan that ends (platform silently stops it, flow
     * completes, transient error) is re-armed instead of killing the engine
     * (the "Galaxy emits but never receives" failure mode). Backoff
     * 1 s → 2 → 4 … capped at 30 s, reset after 60 s of healthy traffic
     * ([ScanBackoff]); [ScanUnavailableException] retries on a fixed calm
     * 10 s interval with a visible "scan unavailable: <reason>" status.
     */
    private suspend fun superviseScan(scope: CoroutineScope) {
        var failures = 0
        var lastActivityMs = nowMs()
        while (scope.isActive) {
            publishHealth { it.copy(scanRunning = true) }
            try {
                transport.inbound().collect { raw ->
                    lastActivityMs = nowMs()
                    chunksReceived++
                    // Audit cause #8: inbound traffic snaps the advertising
                    // duty cycle back to the fast interval right away (the
                    // transport no-ops while the interval is unchanged).
                    schedulerMutex.withLock { advertiseScheduler.onTraffic(nowMs()) }
                    applyAdvertiseInterval()
                    // Audit fix 4: publish immediately so the diagnostics
                    // screen shows live receive counts (the slow purge tick
                    // alone would lag by assemblyTimeoutMs/2).
                    publishHealth()
                    val unknownSource = config.replyToUnknownSource && registry.nameFor(raw.sourceId) == null
                    onPeerSeen(raw.sourceId, raw.rssi)
                    registryTouch(raw.sourceId, raw.rssi)
                    val envelope = assemblerMutex.withLock { assembler.offer(raw.sourceId, raw.data) }
                    if (envelope == null) {
                        // Anti-collision : différer la réponse PRESENCE de 600 ms pour ne pas
                        // brouiller les fragments 1..7 entrants de la même source.
                        if (unknownSource) {
                            replyJobsMutex.withLock {
                                pendingReplyJobs.remove(raw.sourceId)?.cancel()
                                val job = scope.launch {
                                    try {
                                        delay(600L)
                                        if (config.replyToUnknownSource &&
                                            registry.nameFor(raw.sourceId) == null &&
                                            !broadcastActive &&
                                            !queue.busy &&
                                            nowMs() - lastPresenceSentAtMs >= 4_000L
                                        ) {
                                            sendPresence()
                                        }
                                    } finally {
                                        val self = coroutineContext[Job]
                                        withContext(NonCancellable) {
                                            replyJobsMutex.withLock {
                                                if (pendingReplyJobs[raw.sourceId] === self) {
                                                    pendingReplyJobs.remove(raw.sourceId)
                                                }
                                            }
                                        }
                                    }
                                }
                                pendingReplyJobs[raw.sourceId] = job
                            }
                        }
                        return@collect
                    }
                    replyJobsMutex.withLock {
                        pendingReplyJobs.remove(raw.sourceId)?.cancel()
                    }
                    // Handle off the collector so a long relay never blocks scanning.
                    scope.launch { handleEnvelope(envelope, raw.sourceId) }
                }
                // Flow completed without an error: plain re-arm.
                failures = ScanBackoff.failuresAfterScanEnd(failures, lastActivityMs, nowMs())
            } catch (cancelled: CancellationException) {
                throw cancelled // engine stop — never retry a cancellation
            } catch (error: ScanUnavailableException) {
                // Platform state reason (permissions / BT off / location):
                // fixed calm interval, visible reason, no log loop.
                recordScanError("scan unavailable: ${error.message}")
                publishHealth { it.copy(scanRunning = false) }
                delay(ScanBackoff.SCAN_UNAVAILABLE_RETRY_MS)
                continue
            } catch (error: Exception) {
                failures = ScanBackoff.failuresAfterScanEnd(failures, lastActivityMs, nowMs())
                recordScanError("${error::class.simpleName}: ${error.message}")
                val msg = error.message.orEmpty()
                if (msg.contains("SCAN_FAILED_SCANNING_TOO_FREQUENTLY", ignoreCase = true) ||
                    msg.contains("too frequently", ignoreCase = true) ||
                    msg.contains("status 6", ignoreCase = true)
                ) {
                    publishHealth { it.copy(scanRunning = false) }
                    delay(31_000L)
                    continue
                }
            }
            publishHealth { it.copy(scanRunning = false) }
            delay(ScanBackoff.delayMs(failures))
        }
    }

    private fun recordScanError(message: String) {
        publishHealth { it.copy(lastScanError = message, lastErrorAtMs = nowMs()) }
    }

    /**
     * Publish the health snapshot: merges the live fields (advertising, tx
     * power, counters) into the stored value, then applies [transform].
     */
    private fun publishHealth(transform: (EngineHealth) -> EngineHealth = { it }) {
        _health.update { current ->
            transform(
                current.copy(
                    advertisingActive = broadcastActive,
                    txPowerLevel = transport.advertisingTxPowerLevel,
                    chunksReceived = chunksReceived,
                    relayCount = relayCount,
                    lastTransmissionError = lastTransmissionError,
                    wifi = wifiTransport?.health?.value ?: current.wifi,
                ),
            )
        }
    }

    private suspend fun registryTouch(sourceId: String, rssi: Int) {
        try {
            registry.touchFromScan(sourceId, rssi)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
        }
    }

    /**
     * Queue a locally composed signed alert (v2 wire body, hopCount 0) for
     * broadcast. Non-blocking: the queue worker owns the advertiser. Also
     * records the alert in the local history (sender = this device).
     */
    suspend fun publishSignedAlert(
        body: ByteArray,
        label: String,
        durationMs: Long = config.senderBroadcastMs,
    ): Long {
        val payload = try {
            AlertV2Codec.decode(body)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("not a valid AlertV2 body")
        }
        val isNormalization = payload.category == AlertV2.CATEGORY_NORMALIZATION
        val now = nowSeconds()
        if (isNormalization) {
            store.resolveAllActive(now)
        }
        store.upsertHistory(
            AlertHistoryRecord(
                alertId = payload.alertId,
                issuedAt = payload.issuedAt,
                revision = payload.revision,
                severity = payload.severity,
                category = payload.category,
                textRef = payload.textRef,
                text = payload.text,
                senderName = localDevice().name,
                durationMin = payload.durationMin,
                status = if (isNormalization) AlertHistoryRecord.STATUS_RESOLVED else AlertHistoryRecord.STATUS_ACTIVE,
                updatedAt = now,
            ),
        )
        return queue.enqueue(
            TransmissionKind.ALERT,
            label,
            EnvelopeV2.wrap(EnvelopeV2.TYPE_ALERT, hops = 0, body),
            durationMs,
        )
    }

    /**
     * P4b: queue an already-encrypted private message ([MessageBody] wire
     * form, hopCount 0) for broadcast. Encryption happens app-side (like
     * [publishSignedAlert] receives an already-signed body): the caller
     * resolves the peer fingerprint → registry X25519 key, encrypts via
     * MessageCrypto, and hands the body over here. Non-blocking: the queue
     * worker owns the advertiser.
     */
    suspend fun sendMessage(
        body: ByteArray,
        label: String,
        durationMs: Long = config.senderBroadcastMs,
    ): Long {
        try {
            MessageBody.decode(body) // sanity check only — never decrypted here
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("not a valid encrypted MessageBody")
        }
        return queue.enqueue(
            TransmissionKind.MESSAGE,
            label,
            EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, hops = 0, body),
            durationMs,
        )
    }

    /** Diffuse une invitation Wi-Fi Direct via le canal de signalisation BLE. */
    suspend fun sendWifiInvite(invite: WifiInvite) {
        lastWifiInvite = invite
        if (queue.busy || !broadcastMutex.tryLock()) {
            inviteDeferred = true
            return
        }
        try {
            inviteDeferred = false
            val envelope = EnvelopeV2.wrap(
                EnvelopeV2.TYPE_WIFI_INVITE,
                hops = 0,
                WifiInvite.encode(invite),
            )
            broadcastEnvelope(envelope, durationMs = 1_500L, minRounds = 2)
        } finally {
            broadcastMutex.unlock()
        }
    }

    private suspend fun handleEnvelope(envelope: ByteArray, sourceId: String) {
        val shouldReplyPresence = envelopeMutex.withLock {
            val parsed = EnvelopeV2.unwrap(envelope) ?: return@withLock false // bad version/type → drop
            when (parsed.type) {
                EnvelopeV2.TYPE_PRESENCE -> handlePresence(parsed.body, sourceId)
                EnvelopeV2.TYPE_ALERT -> handleAlert(parsed.body, parsed.hops, sourceId)
                EnvelopeV2.TYPE_MESSAGE -> handleMessage(parsed.body, parsed.hops, sourceId)
                EnvelopeV2.TYPE_ACK -> handleAck(parsed.body, parsed.hops, sourceId)
                EnvelopeV2.TYPE_WIFI_INVITE -> {
                    val invite = WifiInvite.decode(parsed.body) ?: return@withLock false
                    val key = WifiInviteKey(invite.goFingerprint, invite.port, invite.ssid)
                    val now = nowMs()
                    val lastSeen = recentWifiInvites[key]
                    if (lastSeen == null || now - lastSeen >= DEDUP_WINDOW_MS) {
                        if (recentWifiInvites.size >= 64) {
                            val it = recentWifiInvites.entries.iterator()
                            while (it.hasNext()) {
                                if (now - it.next().value >= DEDUP_WINDOW_MS) it.remove()
                            }
                        }
                        recentWifiInvites[key] = now
                        wifiTransport?.onWifiInviteReceived(invite)
                    }
                }
            }
            config.replyToUnknownSource &&
                registry.nameFor(sourceId) == null &&
                !broadcastActive &&
                !queue.busy &&
                nowMs() - lastPresenceSentAtMs >= 4_000L
        }
        if (shouldReplyPresence) {
            sendPresence()
        }
    }

    /**
     * PRESENCE: identity handshake. Security fix #1: v2 signed records are
     * verified through the injected [ed25519Verify] seam — the verdict feeds
     * [PeerRegistry.applyPresence] so the UI can show "verified" vs
     * "unverified". Legacy (unsigned) records stay ACCEPTED as unverified:
     * presence is a display hint, never an authentication anchor (alerts
     * still verify against the pinned MAALSI key).
     */
    private suspend fun handlePresence(body: ByteArray, sourceId: String) {
        val record = try {
            PresenceRecord.decode(body)
        } catch (_: IllegalArgumentException) {
            return // malformed → drop
        }
        val myPub = localDevice().x25519Pub
        if (myPub != null && record.x25519Pub != null && myPub.contentEquals(record.x25519Pub)) {
            registry.removeScanEntry(sourceId)
            return
        }
        // Déduplication par source/empreinte sur 5 s pour éviter de relancer Ed25519 et Wi-Fi hint en boucle.
        val dedupKey = record.x25519Pub?.let { x25519Fingerprint(it) } ?: sourceId
        val bodyHash = body.contentHashCode()
        val now = nowMs()
        val cached = recentPresenceHashes[dedupKey]
        if (cached != null && cached.first == bodyHash && now - cached.second < DEDUP_WINDOW_MS) {
            return
        }
        if (recentPresenceHashes.size >= 128) {
            val it = recentPresenceHashes.entries.iterator()
            while (it.hasNext()) {
                if (now - it.next().value.second >= DEDUP_WINDOW_MS) it.remove()
            }
        }
        recentPresenceHashes[dedupKey] = bodyHash to now

        val verified = record.pubKeyEd25519 != null &&
            record.signature != null &&
            ed25519Verify?.invoke(record.pubKeyEd25519, PresenceRecord.signaturePayload(record), record.signature) == true
        registry.applyPresence(sourceId, record, verified)
        notifyWifiPresenceHint()
    }

    private suspend fun notifyWifiPresenceHint() {
        val wifi = wifiTransport ?: return
        val device = localDevice()
        val selfFingerprint = device.x25519Pub?.let { x25519Fingerprint(it) }
        wifi.onPeerPresenceHint(
            peers = registry.peers(),
            selfFingerprint = selfFingerprint,
            selfIsAdmin = device.role == PresenceRecord.ROLE_ADMIN,
        )
    }

    private suspend fun handleAlert(body: ByteArray, hops: Int, sourceId: String) {
        val payload = try {
            AlertV2Codec.decode(body)
        } catch (_: IllegalArgumentException) {
            return // malformed → drop, never display
        }
        if (!verifier.verify(payload)) return // untrusted signature → drop
        if (payload.isExpiredAt(nowSeconds())) return // TTL expired → drop

        val known = store.isSeen(payload.alertId)
        val revision = if (known) {
            val row = store.historyByAlertId(payload.alertId)
            // Same alertId with a higher revision = admin edit → replace.
            if (row != null && payload.revision > row.revision) payload.revision else null
        } else {
            0
        }
        if (known && revision == null) return // duplicate → silent, no notify, no relay

        val received = ReceivedAlert(
            alertId = payload.alertId,
            issuedAt = payload.issuedAt,
            ttlSec = payload.ttlSec,
            severity = payload.severity,
            category = payload.category,
            langId = payload.langId,
            textRef = payload.textRef,
            payload = body,
            receivedAt = nowSeconds(),
            hops = hops,
        )
        val isNormalization = payload.category == AlertV2.CATEGORY_NORMALIZATION
        val now = nowSeconds()
        if (isNormalization) {
            store.resolveAllActive(now)
        }
        // INSERT OR REPLACE: a revision overwrites the stored payload.
        store.insertAlert(received)
        if (!known) store.markSeen(payload.alertId, now)
        store.upsertHistory(
            AlertHistoryRecord(
                alertId = payload.alertId,
                issuedAt = payload.issuedAt,
                revision = payload.revision,
                severity = payload.severity,
                category = payload.category,
                textRef = payload.textRef,
                text = payload.text,
                senderName = registry.nameFor(sourceId),
                durationMin = payload.durationMin,
                status = if (isNormalization) AlertHistoryRecord.STATUS_RESOLVED else AlertHistoryRecord.STATUS_ACTIVE,
                updatedAt = now,
            ),
        )
        onAlert(received)

        // Epidemic relay: hopCount+1, single-forward per source, hop ≤ 3.
        // Revisions re-open the relay gate (a fresh revision deserves a
        // fresh round; loops stay bounded because revisions are monotonic).
        if (hops < config.maxHops && shouldRelay(payload.alertId, sourceId, revision != null)) {
            relayCount++
            queue.enqueue(
                TransmissionKind.RELAY,
                "relay ${payload.alertId} (rev ${payload.revision}, hop ${hops + 1})",
                EnvelopeV2.wrap(EnvelopeV2.TYPE_ALERT, hops + 1, body),
                config.relayBroadcastMs,
                excludeSourceId = sourceId,
            )
        }
    }

    private fun shouldRelay(alertId: Long, sourceId: String, isRevision: Boolean): Boolean {
        if (isRevision) relayedBy.remove(alertId)
        return relayedBy.getOrPut(alertId) { mutableSetOf() }.add(sourceId)
    }

    /**
     * P4b: inbound private message — dedup, epidemic relay, then decrypt.
     *
     * Relay happens **before** decryption and does not require it: the
     * intended recipient may be several hops away, so a non-recipient still
     * forwards. Decryption failure (AEAD tag mismatch = not our message) is
     * a silent discard, never an error surfaced to the sender.
     */
    private suspend fun handleMessage(body: ByteArray, hops: Int, sourceId: String) {
        val msg = try {
            MessageBody.decode(body)
        } catch (_: IllegalArgumentException) {
            return // malformed → drop
        }
        if (msg.msgId in seenMessages) return // duplicate → silent
        seenMessages += msg.msgId

        // Epidemic relay: hop+1, single-forward per (msgId, sourceId), hop ≤ 2.
        if (hops < config.maxMessageHops && shouldRelayMessage(msg.msgId, sourceId)) {
            relayCount++
            queue.enqueue(
                TransmissionKind.RELAY,
                "relay msg ${msg.msgId.toString(16)} (hop ${hops + 1})",
                EnvelopeV2.wrap(EnvelopeV2.TYPE_MESSAGE, hops + 1, body),
                config.relayBroadcastMs,
                excludeSourceId = sourceId,
            )
        }

        val text = messageDecryptor.decrypt(msg.msgId, msg.senderPub, body)
            ?: return // not addressed to us (or bad key) → discard silently
        val fingerprint = x25519Fingerprint(msg.senderPub)
        val sentAtMs = nowMs()
        val isTracerTelemetry = TracerMarker.isTracerTelemetry(text)
        if (!isTracerTelemetry) {
            messageStore.insertMessage(
                MessageRecord(
                    id = 0, // SQL assigns; ignored by the in-memory store too
                    peerFingerprint = fingerprint,
                    peerName = registry.nameForFingerprint(fingerprint)
                        ?: registry.nameFor(sourceId)
                        ?: fingerprint,
                    direction = MessageRecord.DIR_IN,
                    text = text,
                    sentAtMs = sentAtMs,
                    readAtMs = null,
                ),
            )
        }
        onMessage(fingerprint, text, sentAtMs)

        if (!isTracerTelemetry) {
            // Emit a lightweight delivery ACK so the sender can upgrade status to DELIVERED.
            val ackEnvelope = EnvelopeV2.wrap(EnvelopeV2.TYPE_ACK, hops = 0, encodeAck(msg.msgId))
            seenAcks += msg.msgId
            queue.enqueue(
                TransmissionKind.RELAY,
                "ack ${msg.msgId.toString(16).take(6)}",
                ackEnvelope,
                durationMs = 3_000,
            )
        }
    }

    private suspend fun handleAck(body: ByteArray, hops: Int, sourceId: String) {
        val msgId = decodeAck(body) ?: return
        if (msgId in seenAcks) return
        seenAcks += msgId
        if (hops < config.maxMessageHops && relayedAcks.getOrPut(msgId) { mutableSetOf() }.add(sourceId)) {
            queue.enqueue(
                TransmissionKind.RELAY,
                "ack ${msgId.toString(16).take(6)}",
                EnvelopeV2.wrap(EnvelopeV2.TYPE_ACK, hops + 1, body),
                durationMs = 2_500,
                excludeSourceId = sourceId,
            )
        }
        onMessageAck(msgId)
    }

    private fun encodeAck(msgId: Long): ByteArray = ByteArray(8).also { out ->
        var v = msgId
        for (i in 0 until 8) {
            out[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
    }

    private fun decodeAck(bytes: ByteArray): Long? {
        if (bytes.size != 8) return null
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((bytes[i].toLong() and 0xFF) shl (8 * i))
        }
        return v
    }

    private fun shouldRelayMessage(msgId: Long, sourceId: String): Boolean =
        relayedMessages.getOrPut(msgId) { mutableSetOf() }.add(sourceId)

    /** Broadcast one envelope over [durationMs], reporting chunk progress. */
    private suspend fun broadcastEnvelope(
        envelope: ByteArray,
        durationMs: Long,
        jobId: Long? = null,
        minRounds: Int = 1,
    ) {
        broadcastActive = true
        // Audit cause #8: a broadcast is traffic — restore the fast interval
        // BEFORE the first chunk (at an idle interval the controller would
        // collapse consecutive chunks into one transmission and break the
        // receiver's fragment assembly), and restart the idle clock after.
        schedulerMutex.withLock { advertiseScheduler.onTraffic(nowMs()) }
        applyAdvertiseInterval()
        try {
            if (transport.supportsExtendedPayload && envelope.size <= 220) {
                transport.sendExtendedEnvelope(envelope)
            }
            val chunks = Fragmenter.fragment(envelope)
            // One full slice per chunk: the controller samples advertising
            // data once per interval (~100 ms), so back-to-back updates
            // collapse into a single transmitted chunk and the receiver
            // could never reassemble the envelope (verified on hardware).
            val rounds = maxOf(minRounds, (durationMs / (chunks.size * config.sliceIntervalMs)).toInt())
            val totalSlices = rounds * chunks.size
            var sent = 0
            repeat(rounds) {
                for (chunk in chunks) {
                    transport.sendAdvChunk(chunk)
                    sent++
                    jobId?.let { queue.progress(it, sent, totalSlices) }
                    delay(config.sliceIntervalMs)
                }
            }
        } finally {
            broadcastActive = false
            try {
                transport.stopExtendedAdvertising()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
            } finally {
                withContext(NonCancellable) {
                    schedulerMutex.withLock { advertiseScheduler.onTraffic(nowMs()) } // idle clock restarts post-broadcast
                    publishHealth() // audit fix 1: advertising state is near-live
                }
            }
        }
    }

    /** Audit cause #8 — push the scheduler's interval to the transport. */
    private suspend fun applyAdvertiseInterval() {
        val intervalMs = schedulerMutex.withLock { advertiseScheduler.intervalMs(nowMs()) }
        transport.applyAdvertisingIntervalMs(intervalMs)
    }

    /**
     * PRESENCE handshake: advertise this device's identity record (name, role,
     * app version) so peers' registries stay fresh. Replaces the v1 one-byte
     * beacon — receivers reassemble it into a real [PresenceRecord].
     *
     * Security fix #1: when the local device carries an Ed25519 key AND an
     * [ed25519Sign] seam is wired, the record is emitted in v2 SIGNED format
     * (X25519 + timestamp + Ed25519 key + signature). Any failure (no seam,
     * no key, signer returned garbage) falls back to the unsigned format —
     * peers simply see an unverified peer, nothing is dropped.
     */
    private suspend fun triggerOrDeferPresence() {
        if (!broadcastActive && !queue.busy) {
            presenceDeferred = false
            sendPresence()
        } else {
            presenceDeferred = true
        }
    }

    /**
     * Construit (ou récupère depuis le cache) l'enveloppe PRESENCE courante signée
     * pour la diffusion BLE ou l'échange initial à l'ouverture d'un socket TCP.
     */
    suspend fun buildSignedPresenceEnvelope(): ByteArray? = schedulerMutex.withLock {
        val now = nowMs()
        val device = localDevice()
        val cacheKey = buildString {
            append(device.name).append('|')
            append(device.role).append('|')
            append(device.versionMajor).append('.').append(device.versionMinor).append('.').append(device.versionPatch).append('|')
            append(device.x25519Pub?.contentHashCode() ?: 0).append('|')
            append(device.pubKeyEd25519?.contentHashCode() ?: 0)
        }
        val cached = cachedPresenceEnvelope
        if (cached != null && cachedPresenceKey == cacheKey && now - cachedPresenceAtMs < 60_000L) {
            return@withLock cached
        }
        var record = PresenceRecord(
            name = device.name,
            role = device.role,
            versionMajor = device.versionMajor,
            versionMinor = device.versionMinor,
            versionPatch = device.versionPatch,
            x25519Pub = device.x25519Pub, // P4b: +32 o when available
        )
        val seed = device.ed25519Priv
        if (device.pubKeyEd25519 != null && seed != null && ed25519Sign != null) {
            val timestampSec = nowSeconds() and 0xFFFF_FFFFL
            val signed = record.copy(
                pubKeyEd25519 = device.pubKeyEd25519,
                timestampSec = timestampSec,
            )
            val signature = try {
                ed25519Sign(seed, PresenceRecord.signaturePayload(signed))
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
            if (signature != null && signature.size == PresenceRecord.SIGNATURE_SIZE) {
                record = signed.copy(signature = signature)
            }
        }
        return@withLock EnvelopeV2.wrap(
            EnvelopeV2.TYPE_PRESENCE,
            hops = 0,
            PresenceRecord.encode(record),
        ).also {
            cachedPresenceEnvelope = it
            cachedPresenceKey = cacheKey
            cachedPresenceAtMs = now
        }
    }

    private suspend fun sendPresence() {
        val envelope = buildSignedPresenceEnvelope() ?: return
        if (!broadcastMutex.tryLock()) {
            presenceDeferred = true
            return
        }
        try {
            presenceDeferred = false
            val minRounds = if (transport.supportsExtendedPayload) 2 else 3
            broadcastEnvelope(envelope, config.presenceBroadcastMs, minRounds = minRounds)
        } finally {
            lastPresenceSentAtMs = nowMs()
            broadcastMutex.unlock()
        }
    }

    companion object {
        /** Fenêtre (ms) de déduplication des paquets PRESENCE et TYPE_WIFI_INVITE identiques. */
        private const val DEDUP_WINDOW_MS = 5_000L

        /** P4d: tick of the WAITING-job retry supervisor (cheap: scans the queue only). */
        private const val RETRY_SUPERVISOR_INTERVAL_MS = 5_000L
    }
}