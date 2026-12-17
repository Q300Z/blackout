package com.maalsi.blackout.app.ui.mesh

import android.bluetooth.le.AdvertisingSetParameters
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.mesh.MeshIdentity
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.AdminOnlyPanel
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.SpacerHeight

/**
 * Audit fix 4 — "Mesh diagnostics": raw radio/mesh telemetry for troubleshooting
 * a multi-device demo, without touching logcat. Everything shown here is a
 * plain re-collection of [MeshUiState] Flows (no polling, no new data source):
 * the engine publishes its health snapshot, the service mirrors it here.
 *
 * Reached from Settings → Mesh technical (admin-only section — the numbers
 * are useful to the demo operator, noise to end users).
 */
@Composable
fun MeshDiagnosticsScreen(navController: NavHostController) {
    val context = LocalContext.current
    val isAdmin by MeshIdentity.adminFlow(context)
        .collectAsState(initial = null)
    val health by MeshUiState.health.collectAsState()
    val status by MeshUiState.status.collectAsState()
    val peers by MeshUiState.registry.collectAsState()

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            P4aHeader(
                title = "Mesh diagnostics",
                onBack = { navController.popBackStack() },
                subtitle = "Live radio and relay telemetry for troubleshooting",
            )

            // Évite le flash d'un frame de AdminOnlyPanel tant que adminFlow n'a pas émis.
            when (isAdmin) {
                null -> return@ScreenBackground
                false -> {
                    // Security fix #2: hard gate — telemetry is admin-only, even
                    // when reached via back stack or deep link.
                    AdminOnlyPanel(navController)
                    return@ScreenBackground
                }
                true -> Unit
            }

            MaalsiCard(withBorder = false) {
                SectionTitle("Radio")
                DiagRow(
                    label = "Scan",
                    value = if (health.scanRunning) "Running" else "Stopped",
                    ok = health.scanRunning,
                )
                DiagRow(
                    label = "Advertising",
                    value = if (health.advertisingActive) "Active" else "Idle",
                    ok = null,
                )
                DiagRow(
                    label = "TX power",
                    value = txPowerLabel(health.txPowerLevel),
                    ok = null,
                )
                DiagRow(
                    label = "Advertisement chunks received",
                    value = health.chunksReceived.toString(),
                    ok = null,
                )
            }

            MaalsiCard(withBorder = false) {
                SectionTitle("Mesh")
                DiagRow(
                    label = "Status",
                    value = if (status.active) "Active" else "Inactive",
                    ok = status.active,
                )
                if (!status.detail.isNullOrBlank()) {
                    DetailText(status.detail)
                }
                DiagRow(
                    label = "Known peers",
                    value = peers.size.toString(),
                    ok = null,
                )
                DiagRow(
                    label = "Relayed envelopes (this device)",
                    value = health.relayCount.toString(),
                    ok = null,
                )
            }

            // Carte de télémétrie Wi-Fi Direct (état, rôle, pairs TCP, compteurs et dernière erreur).
            MaalsiCard(withBorder = health.wifi.lastError != null) {
                SectionTitle("Wi-Fi Direct")
                DiagRow(
                    label = "Enabled",
                    value = if (health.wifi.enabled) "On" else "Off",
                    ok = if (health.wifi.enabled) true else null,
                )
                DiagRow(
                    label = "Available",
                    value = if (health.wifi.available) "Ready" else "Unavailable",
                    ok = if (!health.wifi.enabled) null else health.wifi.available,
                )
                DiagRow(
                    label = "Role",
                    value = health.wifi.role,
                    ok = null,
                )
                DiagRow(
                    label = "State",
                    value = health.wifi.state,
                    ok = null,
                )
                DiagRow(
                    label = "Connected TCP peers",
                    value = health.wifi.connectedPeers.toString(),
                    ok = null,
                )
                DiagRow(
                    label = "Envelopes RX / TX",
                    value = "${health.wifi.envelopesReceived} / ${health.wifi.envelopesSent}",
                    ok = null,
                )
                if (health.wifi.lastError != null) {
                    DiagRow(
                        label = "Last error",
                        value = health.wifi.lastError.orEmpty(),
                        ok = false,
                        wrapValue = true,
                    )
                }
            }

            MaalsiCard(withBorder = health.lastScanError != null || health.lastTransmissionError != null) {
                SectionTitle("Errors")
                if (health.lastScanError == null && health.lastTransmissionError == null) {
                    Text(
                        text = "No errors recorded since the mesh started.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BlackoutColors.TextMuted,
                    )
                } else {
                    if (health.lastScanError != null) {
                        DiagRow(
                            label = "Last scan error" +
                                (if (health.lastErrorAtMs > 0) {
                                    " · ${agoLabel((System.currentTimeMillis() - health.lastErrorAtMs).coerceAtLeast(0L))} ago"
                                } else ""),
                            value = health.lastScanError.orEmpty(),
                            ok = false,
                            wrapValue = true,
                        )
                    }
                    if (health.lastTransmissionError != null) {
                        SpacerHeight(8.dp)
                        DiagRow(
                            label = "Last transmission error",
                            value = health.lastTransmissionError.orEmpty(),
                            ok = false,
                            wrapValue = true,
                        )
                    }
                }
            }

            Text(
                text = "Counters reset when the mesh restarts. Scan errors are retried " +
                    "automatically with backoff (1 s → 30 s max).",
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextMuted,
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
        color = BlackoutColors.Text,
    )
    SpacerHeight(8.dp)
}

/** One label/value telemetry row; [ok] drives the value tint (null = neutral). */
@Composable
private fun DiagRow(
    label: String,
    value: String,
    ok: Boolean?,
    wrapValue: Boolean = false,
) {
    val tint = when (ok) {
        true -> BlackoutColors.Success
        false -> BlackoutColors.Danger
        null -> BlackoutColors.Text
    }
    if (wrapValue) {
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextMuted,
            )
            SpacerHeight(2.dp)
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = tint,
            )
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextMuted,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = tint,
            )
        }
    }
    SpacerHeight(6.dp)
}

@Composable
private fun DetailText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = BlackoutColors.TextMuted,
    )
    SpacerHeight(6.dp)
}

/** Libellé lisible pour les constantes `AdvertisingSetParameters.TX_POWER_*`. */
private fun txPowerLabel(level: Int?): String = when (level) {
    null -> "—"
    AdvertisingSetParameters.TX_POWER_HIGH -> "High (1 dBm)"
    AdvertisingSetParameters.TX_POWER_MEDIUM -> "Medium (-7 dBm)"
    AdvertisingSetParameters.TX_POWER_LOW -> "Low (-15 dBm)"
    AdvertisingSetParameters.TX_POWER_ULTRA_LOW -> "Ultra low (-21 dBm)"
    else -> "$level dBm"
}