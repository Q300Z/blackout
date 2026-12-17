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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.ui.common.blinking
import kotlinx.coroutines.delay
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
    val waitingCount = items.count { it.state == TransmissionState.WAITING }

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

            // P4d — "waiting" banner: parked transmissions are alive and will
            // be retried automatically (immediately when Wi-Fi Direct returns).
            if (waitingCount > 0) {
                MaalsiCard(withBorder = false) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            tint = BlackoutColors.Primary,
                            modifier = Modifier.size(20.dp).blinking(),
                        )
                        Text(
                            text = "$waitingCount transmission" +
                                (if (waitingCount > 1) "s" else "") +
                                " waiting for the mesh link — auto-retry is on, " +
                                "nothing is lost.",
                            style = MaterialTheme.typography.bodySmall,
                            color = BlackoutColors.TextMuted,
                        )
                    }
                }
            }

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
                val waiting = item.state == TransmissionState.WAITING
                Icon(
                    imageVector = if (item.kind == TransmissionKind.ALERT) {
                        Icons.Filled.Bolt
                    } else {
                        Icons.Filled.Refresh
                    },
                    contentDescription = null,
                    tint = if (waiting) BlackoutColors.Primary else BlackoutColors.Text,
                    modifier = Modifier
                        .size(20.dp)
                        // P4d: slow blink = "alive and waiting for the link",
                        // deliberately not a spinner (nothing is being sent).
                        .then(if (waiting) Modifier.blinking() else Modifier),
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
                    if (waiting && item.retryAtMs > 0) {
                        val remainingMs = remember(item.id, item.retryAtMs) {
                            mutableStateOf(item.retryAtMs - System.currentTimeMillis())
                        }
                        LaunchedEffect(item.id, item.retryAtMs) {
                            while (true) {
                                remainingMs.value =
                                    (item.retryAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
                                if (remainingMs.value <= 0L) break
                                delay(500L)
                            }
                        }
                        Text(
                            text = retryCountdownLabel(remainingMs.value),
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.Primary,
                            modifier = Modifier.blinking(),
                        )
                    }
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
    TransmissionState.WAITING ->
        "Waiting for mesh link" +
            (if (item.attempts > 0) " · ${item.attempts} attempt(s) made" else "")
    TransmissionState.DONE -> {
        val duration = item.durationMs
        if (duration != null && duration >= 1000) "Done · ${duration / 1000}s" else "Done"
    }
    TransmissionState.FAILED -> "Failed${if (item.attempts > 0) " · ${item.attempts} attempt(s)" else ""}"
}

/** P4d — human countdown to the next automatic retry of a WAITING job. */
private fun retryCountdownLabel(remainingMs: Long): String = when {
    remainingMs <= 0L -> "Retrying now…"
    remainingMs < 60_000L -> "Next attempt in ${remainingMs / 1_000}s"
    else -> "Next attempt in ${remainingMs / 60_000} min"
}

@Composable
private fun stateColor(item: TransmissionItem) = when (item.state) {
    TransmissionState.DONE -> BlackoutColors.Success
    TransmissionState.FAILED -> BlackoutColors.Danger
    TransmissionState.WAITING -> BlackoutColors.Primary
    TransmissionState.BROADCASTING, TransmissionState.RELAYING -> BlackoutColors.Primary
    else -> BlackoutColors.TextMuted
}