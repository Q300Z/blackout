package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.AlertHistoryRecord
import com.maalsi.blackout.p2p.AlertTemplates
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P4a — Alert history (mockup .stitch/designs/alert-history.html): every
 * alert this device created or received (local `alert_history` table), with
 * severity, status (active/resolved), revision, optional duration, sender
 * name and "signed MAALSI" trust hint. Active alerts can be resolved here.
 */
@Composable
fun AlertHistoryScreen(navController: NavHostController) {
    val context = LocalContext.current
    var rows by remember { mutableStateOf<List<AlertHistoryRecord>>(emptyList()) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick) {
        rows = AppStores.alertStore(context).history(limit = 100)
    }

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                P4aHeader("Alert history", onBack = { navController.popBackStack() })
                IconButton(onClick = { refreshTick++ }) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh",
                        tint = BlackoutColors.TextMuted,
                    )
                }
            }

            if (rows.isEmpty()) {
                MaalsiCard(withBorder = false) {
                    Text(
                        text = "No alerts in your local mesh history yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BlackoutColors.TextMuted,
                    )
                }
            } else {
                rows.forEach { row -> HistoryRow(row, onResolve = {
                    MeshService.resolveAlert(row.alertId)
                    refreshTick++
                }) }
            }
        }
    }
}

@Composable
private fun HistoryRow(row: AlertHistoryRecord, onResolve: () -> Unit) {
    val (severityLabel, severityColor) = severityMeta(row.severity)
    val isActive = row.status == AlertHistoryRecord.STATUS_ACTIVE
    // Free text when present, otherwise the local template body.
    val body = row.text ?: AlertTemplates.textFor(row.textRef)

    MaalsiCard(withBorder = isActive && row.severity > 0) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = severityLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = severityColor,
                )
                Text(
                    text = if (isActive) "· Active" else "· Resolved",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActive) BlackoutColors.Success else BlackoutColors.TextDisabled,
                )
                if (row.revision > 0) {
                    Text(
                        text = "rev ${row.revision}",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }
            Text(
                text = formatWhen(row.issuedAt),
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextDisabled,
            )
        }
        SpacerHeight(6.dp)
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = BlackoutColors.Text,
        )
        SpacerHeight(6.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = row.senderName ?: "Unknown device",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextMuted,
                )
                Text(
                    text = "✓ signed MAALSI · ${durationLabel(row.durationMin)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.Success,
                )
            }
            if (isActive) {
                TextButton(onClick = onResolve) {
                    Text(
                        text = "Resolve",
                        color = BlackoutColors.Primary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

private fun formatWhen(epochSeconds: Long): String =
    SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(epochSeconds * 1000))