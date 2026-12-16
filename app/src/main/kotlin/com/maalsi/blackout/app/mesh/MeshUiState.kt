package com.maalsi.blackout.app.mesh

import com.maalsi.blackout.data.ReceivedAlert
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI-facing mesh state. [MeshService] (single instance per process) publishes
 * its status and every inbound alert; MeshScreen observes via collectAsState.
 * Kept next to the service because the UI must reflect the running foreground
 * service, not a ViewModel-owned snapshot.
 */
object MeshUiState {

    data class Status(val active: Boolean, val detail: String)

    /** A mesh device whose advertisements this device is receiving. */
    data class Peer(val id: String, val lastSeenAt: Long, val rssi: Int)

    private val _status = MutableStateFlow(
        Status(active = false, detail = "Mesh service not started"),
    )
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Alerts received during the current service session (live inbox feed). */
    private val _sessionAlerts = MutableStateFlow<List<ReceivedAlert>>(emptyList())
    val sessionAlerts: StateFlow<List<ReceivedAlert>> = _sessionAlerts.asStateFlow()

    /** Mesh peers seen during the current service session, most recent first. */
    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    fun publishStatus(status: Status) {
        _status.value = status
    }

    fun publishAlert(alert: ReceivedAlert) {
        _sessionAlerts.value = (listOf(alert) + _sessionAlerts.value).take(20)
    }

    fun publishPeerSeen(sourceId: String, rssi: Int) {
        val now = System.currentTimeMillis()
        val peer = Peer(sourceId, now, rssi)
        // Prune peers silent for over PEER_TTL_MS: presence beacons arrive
        // every ~5 s, so anything older is a stale identifier (e.g. an RPA
        // left behind by a restarted app instance) that would otherwise
        // inflate the detected-devices count.
        val others = _peers.value.filter { it.id != sourceId && now - it.lastSeenAt < PEER_TTL_MS }
        _peers.value = (listOf(peer) + others).take(MAX_PEERS)
    }

    fun clearPeers() {
        _peers.value = emptyList()
    }

    private const val MAX_PEERS = 12

    /** Be idle-prune threshold: beacons every ~5 s, so 90 s = long gone. */
    private const val PEER_TTL_MS = 90_000L
}