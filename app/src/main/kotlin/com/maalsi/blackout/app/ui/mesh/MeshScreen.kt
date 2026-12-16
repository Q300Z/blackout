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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ReceivedAlert
import com.maalsi.blackout.p2p.AlertCrypto
import com.maalsi.blackout.p2p.AlertPayload
import com.maalsi.blackout.p2p.AlertPayloadCodec
import com.maalsi.blackout.p2p.AlertTemplate
import com.maalsi.blackout.p2p.AlertTemplates
import com.maalsi.blackout.p2p.DemoSigningKeys
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * S7 — Mesh screen: live status of the Bluetooth P2P mesh, alerts received in
 * the current service session, and the hidden DM-2 demo emitter.
 *
 * The demo emitter is intentionally hidden: long-press the status card to
 * reveal the ALERT-1..3 broadcast buttons (demo-only, no server involved —
 * payloads are signed with the embedded MAALSI demo key and gossiped over BLE
 * for ~30 s). See docs/DEMO-P2.md.
 */
@Composable
fun MeshScreen() {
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
                text = "Maillage local",
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
            )
            Text(
                text = "Alertes signées MAALSI, relayées téléphone à téléphone — sans réseau, sans serveur.",
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextMuted,
            )

            StatusCard(status)

            Text(
                text = "Alertes reçues cette session",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
            if (sessionAlerts.isEmpty()) {
                MaalsiCard(withBorder = false) {
                    Text(
                        text = "Aucune alerte reçue pour l'instant. Allumez le Bluetooth d'un second téléphone avec Blackout! ouvert, puis diffusez une alerte démo.",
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
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                text = if (status.active) "●" else "○",
                style = MaterialTheme.typography.titleLarge,
                color = if (status.active) BlackoutColors.Success else BlackoutColors.TextDisabled,
            )
            Spacer(modifier = Modifier.padding(horizontal = 8.dp))
            Column {
                Text(
                    text = if (status.active) "Mesh actif" else "Mesh inactif",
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

/** DM-2 demo emitter: broadcast the three CONTENT.md templates, signed, ~30 s. */
@Composable
private fun DemoEmitter() {
    val scope = rememberCoroutineScope()
    var broadcasting by remember { mutableStateOf<AlertTemplate?>(null) }

    Text(
        text = "Émetteur démo (DM-2) — diffuser une alerte signée pendant ~30 s :",
        style = MaterialTheme.typography.labelSmall,
        color = BlackoutColors.TextDisabled,
    )
    SpacerHeight(8.dp)
    AlertTemplates.ALL.forEach { template ->
        Button(
            onClick = {
                broadcasting = template
                scope.launch {
                    MeshService.sendSigned(encodeDemoAlert(template))
                    broadcasting = null
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .height(44.dp),
            enabled = broadcasting == null,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = BlackoutColors.SurfaceRaised,
                contentColor = BlackoutColors.Text,
                disabledContainerColor = BlackoutColors.Surface,
                disabledContentColor = BlackoutColors.TextDisabled,
            ),
        ) {
            Text(
                text = if (broadcasting == template) {
                    "Diffusion en cours…"
                } else {
                    "ALERT-${template.textRef} — ${template.title}"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun AlertRow(alert: ReceivedAlert) {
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
            text = template?.text
                ?: "Signed MAALSI alert received over the offline mesh.",
            style = MaterialTheme.typography.bodyMedium,
        )
        SpacerHeight(4.dp)
        Text(
            text = "id ${alert.alertId} · ${alert.hops} saut(s) · TTL ${alert.ttlSec / 3600} h",
            style = MaterialTheme.typography.labelSmall,
            color = BlackoutColors.TextMuted,
        )
    }
}

/** Builds + signs one 85-byte demo payload (MAALSI demo key, langId EN). */
private fun encodeDemoAlert(template: AlertTemplate): ByteArray {
    val payload = AlertPayload(
        alertId = Random.nextLong(1, Long.MAX_VALUE),
        issuedAt = System.currentTimeMillis() / 1_000L,
        ttlSec = template.ttlSec,
        severity = template.severity,
        category = template.category,
        langId = 1,
        textRef = template.textRef,
        signature = ByteArray(AlertPayload.SIGNATURE_SIZE),
    )
    val signed = AlertCrypto.sign(DemoSigningKeys.MAALSI_DEMO_SEED, payload)
    return AlertPayloadCodec.encode(signed)
}

private fun formatClock(epochMillis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMillis))