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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.data.TracerMarker
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.blinking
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
    val peerConnected = peerEntry != null
    val canSend = input.isNotBlank()
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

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
    // Follow the conversation as it grows or when the keyboard opens.
    LaunchedEffect(messages.size, imeVisible) {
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
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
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
                    textAlign = TextAlign.Center,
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
                        MessageBubble(
                            record = record,
                            peerName = peerName,
                            onOpenMap = { lat, lon, label, ts ->
                                navController.navigate(Routes.locationMap(lat, lon, label, ts))
                            },
                        )
                    }
                }
            }

            // ---- offline peer banner ----
            if (!peerConnected) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BlackoutColors.SurfaceRaised)
                        .border(1.dp, BlackoutColors.Border)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.BluetoothDisabled,
                        contentDescription = null,
                        tint = BlackoutColors.TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "$peerName is offline — messages will be sent automatically when reconnected.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BlackoutColors.TextMuted,
                    )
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
                    if (sharingLocation) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = BlackoutColors.Primary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Place,
                            contentDescription = "Share current location",
                            tint = BlackoutColors.TextMuted,
                            modifier = Modifier.size(22.dp),
                        )
                    }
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
                    singleLine = false,
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(
                            if (canSend) BlackoutColors.Primary else BlackoutColors.SurfaceRaised,
                            CircleShape,
                        )
                        .clickable(enabled = canSend) {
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
                        tint = if (canSend) BlackoutColors.OnPrimary else BlackoutColors.TextDisabled,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** One chat bubble: outgoing right (primary tint), incoming left (surface + border). */
@Composable
private fun MessageBubble(
    record: MessageRecord,
    peerName: String,
    onOpenMap: (lat: Double, lon: Double, label: String, sentAtMs: Long) -> Unit,
) {
    val outgoing = record.direction == MessageRecord.DIR_OUT
    // "[LOC]lat,lon,ts" markers render as a stylized location card with mini-map.
    val loc = TracerMarker.parse(record.text)
    if (loc != null) {
        LocationBubble(
            record = record,
            lat = loc.lat,
            lon = loc.lon,
            outgoing = outgoing,
            peerName = peerName,
            onOpenMap = onOpenMap,
        )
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
                .widthIn(min = 96.dp, max = 300.dp)
                .background(
                    if (outgoing) BlackoutColors.Primary.copy(alpha = 0.16f) else BlackoutColors.Surface,
                    shape,
                )
                .border(
                    1.dp,
                    if (outgoing) BlackoutColors.Primary.copy(alpha = 0.35f) else BlackoutColors.Border,
                    shape,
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
                    .align(if (outgoing) Alignment.End else Alignment.Start)
                    .padding(top = 4.dp),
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
                        // P4d: slow blink while the transmission is parked
                        // waiting for a mesh link (auto-retry is on).
                        modifier = if (record.status == MessageRecord.STATUS_WAITING_LINK) {
                            Modifier.blinking()
                        } else {
                            Modifier
                        },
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
    MessageRecord.STATUS_WAITING_PEER -> " ⏳ queued" to BlackoutColors.TextMuted
    MessageRecord.STATUS_PENDING -> " ↑ sending" to BlackoutColors.TextMuted
    MessageRecord.STATUS_SENT -> " ✓ sent" to BlackoutColors.Primary
    MessageRecord.STATUS_DELIVERED -> " ✓✓ delivered" to BlackoutColors.Success
    MessageRecord.STATUS_FAILED -> " ⚠ failed" to BlackoutColors.Danger
    // P4d: every link is down — the transmission is parked and will be retried
    // automatically (rendered with a slow blink: waiting, not blocked).
    MessageRecord.STATUS_WAITING_LINK -> " ⏳ waiting" to BlackoutColors.Primary
    else -> " ✓ sent" to BlackoutColors.Primary
}

/**
 * "[LOC]" marker rendered as a location card with an embedded offline mini-map:
 * tapping opens [LocationMapScreen] with the full interactive map.
 */
@Composable
private fun LocationBubble(
    record: MessageRecord,
    lat: Double,
    lon: Double,
    outgoing: Boolean,
    peerName: String,
    onOpenMap: (lat: Double, lon: Double, label: String, sentAtMs: Long) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val mapLabel = if (outgoing) "Your location" else "$peerName's location"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.78f)
                .clip(shape)
                .background(
                    if (outgoing) BlackoutColors.Primary.copy(alpha = 0.16f) else BlackoutColors.Surface,
                    shape,
                )
                .border(
                    1.dp,
                    if (outgoing) BlackoutColors.Primary.copy(alpha = 0.35f) else BlackoutColors.Border,
                    shape,
                )
                .clickable { onOpenMap(lat, lon, mapLabel, record.sentAtMs) }
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LocationMiniMap(
                lat = lat,
                lon = lon,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Place,
                    contentDescription = null,
                    tint = BlackoutColors.Accent,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mapLabel,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Text,
                    )
                    Text(
                        text = String.format(Locale.US, "%.4f, %.4f", lat, lon),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = BlackoutColors.TextMuted,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = clockLabel(record.sentAtMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                    if (outgoing) {
                        val (mark, color) = statusMark(record.status)
                        Text(
                            text = mark.trim(),
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                            modifier = if (record.status == MessageRecord.STATUS_WAITING_LINK) {
                                Modifier.blinking()
                            } else {
                                Modifier
                            },
                        )
                    }
                }
            }
        }
    }
}

/** "14:28" — 24h clock (mockup convention). */
private fun clockLabel(sentAtMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date(sentAtMs))