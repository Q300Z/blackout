package com.maalsi.blackout.app.ui.mesh

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.data.TracerMarker
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.theme.BlackoutColors
import androidx.compose.ui.graphics.Color
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.data.MessageRecord
import com.maalsi.blackout.p2p.x25519Fingerprint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * P4b — Encrypted Mesh Chat (mockup .stitch/designs/mesh-chat-thread.html):
 * one 1-à-1 conversation. Outgoing bubbles right (primary tint), incoming
 * left (surface-raised). Sending resolves the peer fingerprint → registry
 * X25519 key via [MeshService.sendMessage]; failures surface as a banner
 * ("Peer key unknown…"), never as a crash.
 */
@Composable
fun ThreadScreen(navController: NavHostController, peerFingerprint: String) {
    val context = LocalContext.current
    val store = remember { AppStores.messageStore(context) }
    val version by MeshUiState.messagesChanged.collectAsState()
    val registryEntries by MeshUiState.registry.collectAsState()
    val errorMessage by MeshUiState.messageError.collectAsState()
    val listState = rememberLazyListState()

    var messages by remember { mutableStateOf<List<MessageRecord>>(emptyList()) }
    var input by remember { mutableStateOf("") }

    // ---- "Share current location" (composer pin button) ----
    val scope = rememberCoroutineScope()
    var sharingLocation by remember { mutableStateOf(false) }

    /** Fetch a best-effort fix and send it as an encrypted "[LOC]" marker. */
    suspend fun sendCurrentLocation() {
        sharingLocation = true
        val fix = MeshService.fetchCurrentLocation()
        sharingLocation = false
        if (fix == null) {
            MeshUiState.publishMessageError("No location fix yet — enable GPS and try again")
        } else {
            MeshService.sendMessage(
                peerFingerprint,
                TracerMarker.build(fix.first, fix.second, System.currentTimeMillis() / 1_000L),
            )
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            scope.launch { sendCurrentLocation() }
        } else {
            MeshUiState.publishMessageError("Location permission denied — sharing cancelled")
        }
    }

    fun requestShareLocation() {
        if (sharingLocation) return
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            scope.launch { sendCurrentLocation() }
        } else {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // Peer display name: live registry first, else the name stored with the
    // last message, else the fingerprint itself.
    val peerEntry = registryEntries.firstOrNull { entry ->
        val pub = entry.x25519Pub
        pub != null && x25519Fingerprint(pub) == peerFingerprint
    }
    val peerName = peerEntry?.name
        ?: messages.lastOrNull { it.peerFingerprint == peerFingerprint }?.peerName
        ?: "Unknown device"

    // Opening a thread marks everything read + clears any stale error.
    LaunchedEffect(peerFingerprint) {
        store.markRead(peerFingerprint, System.currentTimeMillis())
        // Bump so the Messages-tab unread badge (BlackoutApp) refreshes.
        MeshUiState.bumpMessages()
        MeshUiState.publishMessageError(null)
    }
    LaunchedEffect(version) {
        messages = store.thread(peerFingerprint)
    }
    // Follow the conversation as it grows.
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }
    // Auto-dismiss the error banner.
    LaunchedEffect(errorMessage) {
        if (errorMessage != null) {
            delay(4_000)
            MeshUiState.publishMessageError(null)
        }
    }

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding(),
        ) {
            // ---- header ----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BlackoutColors.Surface)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { navController.popBackStack() }) {
                    Icon(
                        imageVector = Icons.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = BlackoutColors.TextMuted,
                    )
                }
                Box {
                    Avatar(initialsOf(peerName))
                    // Mesh-reachable dot (mockup: green when the peer is heard).
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(12.dp)
                            .background(
                                if (peerEntry != null) BlackoutColors.Success else BlackoutColors.TextDisabled,
                                CircleShape,
                            )
                            .border(2.dp, BlackoutColors.Surface, CircleShape),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp),
                ) {
                    Text(
                        text = peerName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Text,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = fingerprintLabel(peerFingerprint),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            ),
                            color = BlackoutColors.TextMuted,
                        )
                        if (peerEntry != null) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = "Key seen (trust on first use)",
                                tint = BlackoutColors.Success,
                                modifier = Modifier
                                    .padding(start = 6.dp)
                                    .size(14.dp),
                            )
                        }
                    }
                }
                // E2E chip
                Row(
                    modifier = Modifier
                        .background(BlackoutColors.SurfaceRaised, CircleShape)
                        .border(1.dp, BlackoutColors.Border, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = BlackoutColors.Primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = " E2E",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }

            // ---- info banner ----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BlackoutColors.SurfaceRaised.copy(alpha = 0.6f))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "Encrypted messages relay through nearby phones — no internet needed.",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextMuted,
                )
            }

            // ---- send error banner ----
            if (errorMessage != null) {
                Text(
                    text = errorMessage!!,
                    style = MaterialTheme.typography.labelMedium,
                    color = BlackoutColors.Danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BlackoutColors.Surface)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            // ---- chat ----
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 16.dp,
                    vertical = 16.dp,
                ),
            ) {
                if (messages.isEmpty()) {
                    item {
                        Text(
                            text = "No messages yet — say hello. The message is encrypted " +
                                "for this device's X25519 key and relayed over the mesh.",
                            style = MaterialTheme.typography.bodySmall,
                            color = BlackoutColors.TextMuted,
                        )
                    }
                }
                messages.forEach { record ->
                    item(key = record.id) {
                        MessageBubble(record)
                    }
                }
            }

            // ---- composer ----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BlackoutColors.BgBottom)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Pin button: shares this device's current position as an
                // encrypted "[LOC]" marker (no attachment menu — the only
                // attachment is the location itself).
                IconButton(
                    onClick = { requestShareLocation() },
                    enabled = !sharingLocation,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Place,
                        contentDescription = "Share current location",
                        tint = if (sharingLocation) {
                            BlackoutColors.TextDisabled
                        } else {
                            BlackoutColors.TextMuted
                        },
                        modifier = Modifier.size(22.dp),
                    )
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(500) },
                    placeholder = {
                        Text(
                            text = "Type a message…",
                            color = BlackoutColors.TextMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(BlackoutColors.Primary, CircleShape)
                        .clickable {
                            val text = input.trim()
                            if (text.isNotEmpty()) {
                                input = ""
                                MeshService.sendMessage(peerFingerprint, text)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send message",
                        tint = BlackoutColors.OnPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** One chat bubble: outgoing right (primary tint), incoming left (raised). */
@Composable
private fun MessageBubble(record: MessageRecord) {
    val outgoing = record.direction == MessageRecord.DIR_OUT
    // "[LOC]lat,lon,ts" markers render as a stylized location card, never
    // as raw text (mockup st_conversation_location.html).
    val loc = TracerMarker.parse(record.text)
    if (loc != null) {
        LocationBubble(record = record, lat = loc.lat, lon = loc.lon, outgoing = outgoing)
        return
    }
    val shape = if (outgoing) {
        RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
    } else {
        RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .background(
                    if (outgoing) BlackoutColors.Primary.copy(alpha = 0.18f) else BlackoutColors.SurfaceRaised,
                    shape,
                )
                .then(
                    if (outgoing) {
                        Modifier.border(1.dp, BlackoutColors.Primary.copy(alpha = 0.35f), shape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = record.text,
                style = MaterialTheme.typography.bodyMedium,
                color = BlackoutColors.Text,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = clockLabel(record.sentAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextMuted,
                )
                if (outgoing) {
                    val (mark, color) = statusMark(record.status)
                    Text(
                        text = mark,
                        style = MaterialTheme.typography.labelSmall,
                        color = color,
                    )
                }
            }
        }
    }
}

/**
 * F6 — truthful delivery mark for outgoing bubbles, driven by the stored
 * transmission [status]: queued shows "⏳ sending", broadcast done shows
 * "✓✓ sent" (NO wire ACK exists — this means "handed to the mesh", never
 * "received by the peer"), failure shows "⚠ failed" in danger red.
 */
@Composable
private fun statusMark(status: Int): Pair<String, Color> = when (status) {
    MessageRecord.STATUS_PENDING -> " ⏳ sending" to BlackoutColors.TextMuted
    MessageRecord.STATUS_FAILED -> " ⚠ failed" to BlackoutColors.Danger
    else -> " ✓✓ sent" to BlackoutColors.Primary
}

/**
 * "[LOC]" marker rendered as a stylized location card (no real map):
 * orange pin + bold label + "HH:mm" time. Outgoing reads "Location";
 * incoming shows the received coordinates ("48.858, 2.347").
 */
@Composable
private fun LocationBubble(
    record: MessageRecord,
    lat: Double,
    lon: Double,
    outgoing: Boolean,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .background(
                    if (outgoing) BlackoutColors.Primary.copy(alpha = 0.18f) else BlackoutColors.SurfaceRaised,
                    shape,
                )
                .then(
                    if (outgoing) {
                        Modifier.border(1.dp, BlackoutColors.Primary.copy(alpha = 0.35f), shape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Place,
                contentDescription = null,
                tint = BlackoutColors.Accent,
                modifier = Modifier.size(26.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (outgoing) {
                        "Location"
                    } else {
                        String.format(Locale.US, "%.3f, %.3f", lat, lon)
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Text,
                )
                Text(
                    text = clockLabel(record.sentAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextMuted,
                )
            }
            if (outgoing) {
                val (mark, color) = statusMark(record.status)
                Text(
                    text = mark,
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                )
            }
        }
    }
}

/** "14:28" — 24h clock (mockup convention). */
private fun clockLabel(sentAtMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date(sentAtMs))