package com.maalsi.blackout.app.mesh

import com.maalsi.blackout.data.ReceivedAlert
import com.maalsi.blackout.p2p.PeerRegistry
import com.maalsi.blackout.p2p.TransmissionItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI-facing mesh state (P4a). [MeshService] (single instance per process)
 * publishes its status, every inbound alert, the transmission queue and the
 * DHT-lite registry snapshot; MeshScreen and the P4a screens observe via
 * collectAsState. Kept next to the service because the UI must reflect the
 * running foreground service, not a ViewModel-owned snapshot.
 */
object MeshUiState {

    data class Status(val active: Boolean, val detail: String)

    private val _status = MutableStateFlow(
        Status(active = false, detail = "Mesh service not started"),
    )
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Alerts received during the current service session (live inbox feed). */
    private val _sessionAlerts = MutableStateFlow<List<ReceivedAlert>>(emptyList())
    val sessionAlerts: StateFlow<List<ReceivedAlert>> = _sessionAlerts.asStateFlow()

    /** Transmission queue (newest first), pumped from the engine's queue. */
    private val _queueItems = MutableStateFlow<List<TransmissionItem>>(emptyList())
    val queueItems: StateFlow<List<TransmissionItem>> = _queueItems.asStateFlow()

    /**
     * DHT-lite registry snapshot (name/role/version per device), pumped from
     * the engine's [PeerRegistry] every ~2 s — the registry is pull-based,
     * not reactive, so the service samples it for the Network screen.
     */
    private val _registry = MutableStateFlow<List<PeerRegistry.Entry>>(emptyList())
    val registry: StateFlow<List<PeerRegistry.Entry>> = _registry.asStateFlow()

    /** Wall-clock of the last registry pump, for "updated Xs ago" labels. */
    private val _registryUpdatedAt = MutableStateFlow(0L)
    val registryUpdatedAt: StateFlow<Long> = _registryUpdatedAt.asStateFlow()

    /**
     * P4b: bumped every time a private message arrives (engine callback) or
     * is sent ([MeshService.sendMessage]) — the Messages/Thread screens
     * re-query the SQLDelight store when it changes (the store itself has no
     * reactive flow, same pull-based pattern as the registry).
     */
    private val _messagesChanged = MutableStateFlow(0L)
    val messagesChanged: StateFlow<Long> = _messagesChanged.asStateFlow()

    /** Bumped on any alert publish/receive/resolve so Home & AlertsCenter refresh immediately. */
    private val _alertsChanged = MutableStateFlow(0L)
    val alertsChanged: StateFlow<Long> = _alertsChanged.asStateFlow()

    /**
     * P4b: transient send error ("Peer key unknown…"), consumed by the
     * Thread screen as a banner; the service clears it after a few seconds.
     */
    private val _messageError = MutableStateFlow<String?>(null)
    val messageError: StateFlow<String?> = _messageError.asStateFlow()

    /**
     * Whether the mesh radio (BLE transport + gossip engine) is currently
     * running — driven by the Settings "Mesh radio" toggle. False while the
     * service is up but the engine is stopped (toggle off, Bluetooth off,
     * permissions missing…).
     */
    private val _meshRunning = MutableStateFlow(false)
    val meshRunning: StateFlow<Boolean> = _meshRunning.asStateFlow()

    /**
     * Whether the tracer loop is currently running (shares this device's
     * location with admin peers every 5 minutes). Only ever true while the
     * mesh is running.
     */
    private val _tracerRunning = MutableStateFlow(false)
    val tracerRunning: StateFlow<Boolean> = _tracerRunning.asStateFlow()

    /** État de santé observable du transport Wi-Fi Direct hybride. */
    data class SmallWifiHealth(
        val enabled: Boolean = false,
        val available: Boolean = false,
        val role: String = "Idle",
        val state: String = "Inactive",
        val connectedPeers: Int = 0,
        val envelopesReceived: Long = 0L,
        val envelopesSent: Long = 0L,
        val lastError: String? = null,
    )

    /**
     * Audit fix 1/4 — live radio health snapshot, mirrored from the engine's
     * `EngineHealth` by [MeshService] (single collector per engine session).
     * Consumed by the "Mesh diagnostics" screen (Settings → Mesh technical).
     */
    data class SmallMeshHealth(
        val scanRunning: Boolean = false,
        val lastScanError: String? = null,
        val lastErrorAtMs: Long = 0,
        val advertisingActive: Boolean = false,
        val txPowerLevel: Int? = null,
        val chunksReceived: Long = 0,
        val relayCount: Int = 0,
        val lastTransmissionError: String? = null,
        val wifi: SmallWifiHealth = SmallWifiHealth(),
    )

    private val _health = MutableStateFlow(SmallMeshHealth())
    val health: StateFlow<SmallMeshHealth> = _health.asStateFlow()

    fun publishStatus(status: Status) {
        _status.value = status
    }

    fun publishAlert(alert: ReceivedAlert) {
        _sessionAlerts.value = (listOf(alert) + _sessionAlerts.value).take(20)
        bumpAlerts()
    }

    fun publishQueue(items: List<TransmissionItem>) {
        _queueItems.value = items
    }

    fun publishRegistry(entries: List<PeerRegistry.Entry>, nowMs: Long) {
        _registry.value = entries
        _registryUpdatedAt.value = nowMs
    }

    fun bumpMessages() {
        _messagesChanged.value += 1
    }

    fun bumpAlerts() {
        _alertsChanged.value += 1
    }

    fun publishMessageError(message: String?) {
        _messageError.value = message
    }

    fun publishMeshRunning(running: Boolean) {
        _meshRunning.value = running
    }

    fun publishTracerRunning(running: Boolean) {
        _tracerRunning.value = running
    }

    fun publishHealth(health: SmallMeshHealth) {
        _health.value = health
    }
}