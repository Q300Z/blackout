package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.p2p.TransmissionItem
import com.maalsi.blackout.p2p.TransmissionKind
import com.maalsi.blackout.p2p.TransmissionState

/**
 * P4a — Transmissions queue (mockup .stitch/designs/transmissions-queue.html):
 * every queued/broadcast/relayed envelope with per-chunk progress (the BLE
 * advertiser is half-duplex, one transmission at a time). FAILED items can
 * be retried.
 */
@Composable
fun TransmissionsScreen(navController: NavHostController) {
    val items by MeshUiState.queueItems.collectAsState()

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
                title = "Transmissions",
                onBack = { navController.popBackStack() },
                subtitle = "One advertiser at a time — items are broadcast in order",
            )

            if (items.isEmpty()) {
                MaalsiCard(withBorder = false) {
                    Text(
                        text = "No transmissions yet. Compose an alert or wait for a " +
                            "relay to appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BlackoutColors.TextMuted,
                    )
                }
            } else {
                items.forEach { item -> TransmissionRow(item) }
            }
        }
    }
}

@Composable
private fun TransmissionRow(item: TransmissionItem) {
    MaalsiCard(withBorder = item.state == TransmissionState.FAILED) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (item.kind == TransmissionKind.ALERT) {
                        Icons.Filled.Bolt
                    } else {
                        Icons.Filled.Refresh
                    },
                    contentDescription = null,
                    tint = BlackoutColors.Text,
                    modifier = Modifier.size(20.dp),
                )
                Column {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Text,
                    )
                    Text(
                        text = stateLabel(item),
                        style = MaterialTheme.typography.labelSmall,
                        color = stateColor(item),
                    )
                }
            }
            if (item.state == TransmissionState.FAILED) {
                TextButton(onClick = { MeshService.retryTransmission(item.id) }) {
                    Text(
                        text = "Retry",
                        color = BlackoutColors.Primary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        if (item.state == TransmissionState.BROADCASTING ||
            item.state == TransmissionState.RELAYING
        ) {
            SpacerHeight(8.dp)
            val progress = if (item.chunkTotal > 0) {
                item.chunkDone.toFloat() / item.chunkTotal
            } else {
                0f
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                color = BlackoutColors.PrimaryActive,
                trackColor = BlackoutColors.Surface,
            )
        }
    }
}

private fun stateLabel(item: TransmissionItem): String = when (item.state) {
    TransmissionState.QUEUED -> "Queued"
    TransmissionState.BROADCASTING ->
        "Broadcasting ${item.chunkDone}/${item.chunkTotal} chunks"
    TransmissionState.RELAYING ->
        "Relaying ${item.chunkDone}/${item.chunkTotal} chunks"
    TransmissionState.DONE -> {
        val duration = item.durationMs
        if (duration != null && duration >= 1000) "Done · ${duration / 1000}s" else "Done"
    }
    TransmissionState.FAILED -> "Failed${if (item.attempts > 0) " · ${item.attempts} attempt(s)" else ""}"
}

@Composable
private fun stateColor(item: TransmissionItem) = when (item.state) {
    TransmissionState.DONE -> BlackoutColors.Success
    TransmissionState.FAILED -> BlackoutColors.Danger
    TransmissionState.BROADCASTING, TransmissionState.RELAYING -> BlackoutColors.Primary
    else -> BlackoutColors.TextMuted
}