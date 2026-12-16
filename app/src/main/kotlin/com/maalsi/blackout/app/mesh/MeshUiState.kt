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

    private val _status = MutableStateFlow(
        Status(active = false, detail = "Mesh service not started"),
    )
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Alerts received during the current service session (live inbox feed). */
    private val _sessionAlerts = MutableStateFlow<List<ReceivedAlert>>(emptyList())
    val sessionAlerts: StateFlow<List<ReceivedAlert>> = _sessionAlerts.asStateFlow()

    fun publishStatus(status: Status) {
        _status.value = status
    }

    fun publishAlert(alert: ReceivedAlert) {
        _sessionAlerts.value = (listOf(alert) + _sessionAlerts.value).take(20)
    }
}