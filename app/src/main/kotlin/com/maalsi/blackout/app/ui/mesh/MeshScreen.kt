package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.PeerKeyStore
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ReceivedAlert
import com.maalsi.blackout.p2p.AlertTemplates
import com.maalsi.blackout.p2p.AlertV2Codec
import com.maalsi.blackout.p2p.AlertTemplate

/**
 * S7 — Mesh screen (P4a): live status of the Bluetooth P2P mesh, the DHT-lite
 * peer registry, alerts received in the current service session, and the
 * hidden DM-2 demo emitter (long-press the status card).
 *
 * P4a screens are reachable from the "Mesh tools" card: device identity,
 * admin composer, alert history, network registry, transmissions queue.
 */
@Composable
fun MeshScreen(navController: NavHostController) {
    val status by MeshUiState.status.collectAsState()
    val sessionAlerts by MeshUiState.sessionAlerts.collectAsState()

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // P3 point 3: edge-to-edge — mesh is a child screen without a
                // Scaffold, so pad the system bars (status bar + gesture nav).
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Local mesh",
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
            )
            Text(
                text = "Signed MAALSI alerts, relayed phone to phone.",
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextMuted,
            )

            StatusCard(status)

            PeerSection()

            MeshToolsCard(navController)

            Text(
                text = "Alerts received this session",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
            if (sessionAlerts.isEmpty()) {
                MaalsiCard(withBorder = false) {
                    Text(
                        text = "No alerts received yet. Turn on Bluetooth on a second phone with Blackout! open, then broadcast a demo alert.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BlackoutColors.TextMuted,
                    )
                }
            } else {
                sessionAlerts.forEach { alert -> AlertRow(alert) }
            }
        }
    }
}

@Composable
private fun StatusCard(status: MeshUiState.Status) {
    var demoVisible by remember { mutableStateOf(false) }
    MaalsiCard(
        modifier = Modifier.combinedClickable(
            onClick = { /* no-op */ },
            onLongClick = { demoVisible = !demoVisible },
        ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (status.active) "●" else "○",
                style = MaterialTheme.typography.titleLarge,
                color = if (status.active) BlackoutColors.Success else BlackoutColors.TextDisabled,
            )
            Spacer(modifier = Modifier.padding(horizontal = 8.dp))
            Column {
                Text(
                    text = if (status.active) "Mesh active" else "Mesh inactive",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (status.active) BlackoutColors.Success else BlackoutColors.Text,
                )
                Text(
                    text = status.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
        }
        if (demoVisible) {
            SpacerHeight(12.dp)
            DemoEmitter()
        }
    }
}

/**
 * P4a peer list: the DHT-lite registry (name/role/version via PRESENCE),
 * falling back to a truncated address hint until the handshake arrives.
 */
@Composable
private fun PeerSection() {
    val peers by MeshUiState.registry.collectAsState()
    // Security fix #3: TOFU key-substitution alerts (⚠ "Key changed" badge).
    val keyAlerts by PeerKeyStore.securityAlerts.collectAsState()
    Text(
        text = "Detected devices (${peers.size})",
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
    )
    SpacerHeight(8.dp)
    MaalsiCard(withBorder = false) {
        if (peers.isEmpty()) {
            Text(
                text = "No mesh device heard yet. A device appears here as soon as its signed alerts or PRESENCE handshake reach you over Bluetooth.",
                style = MaterialTheme.typography.bodyMedium,
                color = BlackoutColors.TextMuted,
            )
        } else {
            val now = System.currentTimeMillis()
            peers.forEachIndexed { index, peer ->
                if (index > 0) SpacerHeight(10.dp)
                val fresh = now - peer.lastSeenAt < 5_000
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "● ${peer.name ?: addressHint(peer.deviceId)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (fresh) BlackoutColors.Success else BlackoutColors.Text,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (peer.isAdmin) {
                                Text(
                                    text = "admin",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = BlackoutColors.Accent,
                                )
                            }
                            // Security fix #1: discreet verification state —
                            // "verified" = last v2 PRESENCE signature checked
                            // out; "unverified" = legacy/unsigned record or a
                            // failed signature (never a hard reject).
                            Spacer(Modifier.size(6.dp))
                            Text(
                                text = if (peer.verified) "✓ verified" else "unverified",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (peer.verified) {
                                    BlackoutColors.Success
                                } else {
                                    BlackoutColors.TextDisabled
                                },
                            )
                            val alert = keyAlerts[peer.deviceId]
                            if (alert != null) {
                                Spacer(Modifier.size(6.dp))
                                Text(
                                    text = "⚠ ${alert.keyType} key changed",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = BlackoutColors.Danger,
                                )
                            }
                        }
                    }
                    Text(
                        text = "${peer.rssi} dBm · ${agoLabel(now - peer.lastSeenAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }
        }
    }
}

/** Navigation card to the five P4a mesh screens. */
@Composable
private fun MeshToolsCard(navController: NavHostController) {
    Text(
        text = "Mesh tools",
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
    )
    SpacerHeight(8.dp)
    MaalsiCard(withBorder = false) {
        ToolRow("Device identity", Routes.MESH_IDENTITY, navController)
        ToolRow("Messages (encrypted)", Routes.MESH_MESSAGES, navController)
        ToolRow("Compose alert (admin)", Routes.MESH_COMPOSE, navController)
        ToolRow("Alert history", Routes.MESH_HISTORY, navController)
        ToolRow("Transmissions queue", Routes.MESH_TRANSMISSIONS, navController)
    }
}

@Composable
private fun ToolRow(label: String, route: String, navController: NavHostController) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = { navController.navigate(route) })
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = BlackoutColors.Text,
        )
        Icon(
            imageVector = Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = BlackoutColors.TextMuted,
        )
    }
}

/** DM-2 demo emitter: broadcast the three CONTENT.md templates (v2 bodies). */
@Composable
private fun DemoEmitter() {
    Text(
        text = "Demo emitter (DM-2) — broadcast a signed template alert:",
        style = MaterialTheme.typography.labelSmall,
        color = BlackoutColors.TextDisabled,
    )
    SpacerHeight(8.dp)
    AlertTemplates.ALL.forEach { template ->
        Button(
            onClick = {
                MeshService.composeAlert(
                    text = null,
                    durationMin = null,
                    ttlSec = template.ttlSec,
                    severity = template.severity,
                    category = template.category,
                    textRef = template.textRef,
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .height(44.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = BlackoutColors.SurfaceRaised,
                contentColor = BlackoutColors.Text,
            ),
        ) {
            Text(
                text = "ALERT-${template.textRef} — ${template.title}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun AlertRow(alert: ReceivedAlert) {
    val v2 = remember(alert.alertId) { runCatching { AlertV2Codec.decode(alert.payload) }.getOrNull() }
    val template = AlertTemplates.byTextRef(alert.textRef)
    MaalsiCard(withBorder = alert.severity > 0) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = template?.title ?: "MAALSI alert",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = when (alert.severity) {
                    2 -> BlackoutColors.Danger
                    1 -> BlackoutColors.Primary
                    else -> BlackoutColors.Text
                },
            )
            Text(
                text = formatClock(alert.receivedAt),
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextDisabled,
            )
        }
        SpacerHeight(4.dp)
        Text(
            text = v2?.text ?: template?.text
                ?: "Signed MAALSI alert received over the mesh.",
            style = MaterialTheme.typography.bodyMedium,
        )
        SpacerHeight(4.dp)
        Text(
            text = "id ${alert.alertId} · ${alert.hops} hop(s) · TTL ${alert.ttlSec / 3600} h",
            style = MaterialTheme.typography.labelSmall,
            color = BlackoutColors.TextMuted,
        )
    }
}

private fun formatClock(epochMillis: Long): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
        .format(java.util.Date(epochMillis))