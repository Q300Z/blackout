package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.PeerKeyStore
import com.maalsi.blackout.app.mesh.MeshKeys
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.p2p.PeerRegistry
import com.maalsi.blackout.p2p.x25519Fingerprint

/**
 * P4b — New conversation (mockup .stitch/screens/st_new_conversation.html):
 * pick a nearby person from the DHT-lite registry (peers heard with an
 * X25519 PRESENCE key — the only ones we can encrypt for), type the first
 * message, then start the conversation. Conversations are implicit: the
 * first sent message creates the thread ([MeshService.sendMessage] inserts
 * the OUT row), so "Start conversation" only sends + navigates to the
 * [ThreadScreen] of the selected fingerprint.
 */
@Composable
fun NewConversationScreen(navController: NavHostController) {
    val context = LocalContext.current
    val registry by MeshUiState.registry.collectAsState()
    val meshRunning by MeshUiState.meshRunning.collectAsState()
    val myFingerprint by MeshKeys.fingerprintFlow(context).collectAsState(initial = null)

    // Peers we can actually encrypt for: PRESENCE heard with an X25519 key,
    // never ourselves.
    val peers = remember(registry, myFingerprint) {
        registry.mapNotNull { entry ->
            val pub = entry.x25519Pub ?: return@mapNotNull null
            val fp = x25519Fingerprint(pub)
            if (myFingerprint != null && fp == myFingerprint) return@mapNotNull null
            entry to fp
        }.distinctBy { it.second }
    }

    var selectedFingerprint by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }

    // Drop the selection if the peer leaves the registry (90 s TTL).
    LaunchedEffect(peers) {
        if (selectedFingerprint != null && peers.none { it.second == selectedFingerprint }) {
            selectedFingerprint = null
        }
    }

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            P4aHeader(
                title = "New conversation",
                onBack = { navController.popBackStack() },
                subtitle = "Pick a nearby person on the mesh",
            )

            // ---- nearby people ----
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Nearby people",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = BlackoutColors.Text,
                    )
                    StatusDot(
                        color = if (meshRunning) BlackoutColors.Success else BlackoutColors.TextDisabled,
                        label = if (meshRunning) "Mesh active" else "Mesh off",
                    )
                }

                if (peers.isEmpty()) {
                    Text(
                        text = "No one detected yet — keep Bluetooth or Wi-Fi on " +
                            "and wait for mesh discovery.",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                    )
                } else {
                    peers.forEach { (entry, fingerprint) ->
                        PeerRow(
                            entry = entry,
                            fingerprint = fingerprint,
                            selected = selectedFingerprint == fingerprint,
                            onClick = { selectedFingerprint = fingerprint },
                        )
                    }
                }
            }

            // ---- first message ----
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "First message",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = BlackoutColors.Text,
                    )
                    Text(
                        text = "${draft.length}/200",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(200) },
                    placeholder = {
                        Text(
                            text = "Type a message…",
                            color = BlackoutColors.TextMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        tint = BlackoutColors.TextMuted,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Conversations are encrypted and stored only on your " +
                            "device. No account needed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }

            OrangeButton(
                text = "Start conversation",
                onClick = {
                    val fingerprint = selectedFingerprint ?: return@OrangeButton
                    val text = draft.trim()
                    if (text.isNotEmpty()) {
                        MeshService.sendMessage(fingerprint, text)
                    }
                    navController.navigate(Routes.thread(fingerprint))
                },
                enabled = selectedFingerprint != null && draft.isNotBlank(),
                icon = Icons.AutoMirrored.Filled.Chat,
            )
        }
    }
}

/** Selectable peer row: avatar + name + 4-char fingerprint + radio state. */
@Composable
private fun PeerRow(
    entry: PeerRegistry.Entry,
    fingerprint: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    // Security fix #3: TOFU key-substitution alert for this peer's deviceId.
    val keyAlerts by PeerKeyStore.securityAlerts.collectAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BlackoutColors.Surface, shape)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) BlackoutColors.Primary else BlackoutColors.Border,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(initialsOf(entry.name ?: "?"))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.name ?: "Unknown device",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = BlackoutColors.Text,
                maxLines = 1,
            )
            val alert = keyAlerts[entry.deviceId]
            Text(
                text = buildString {
                    append("ID ")
                    append(fingerprint.take(4).uppercase())
                    if (alert != null) {
                        append("  ·  ")
                        append("Key ")
                        append(alert.keyType)
                        append(" changed")
                    }
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                ),
                color = if (alert != null) BlackoutColors.Danger else BlackoutColors.TextMuted,
            )
        }
        // Radio indicator (single selection).
        Box(
            modifier = Modifier
                .size(22.dp)
                .border(
                    width = 2.dp,
                    color = if (selected) BlackoutColors.Primary else BlackoutColors.TextDisabled,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .background(BlackoutColors.Primary, CircleShape),
                )
            }
        }
    }
}