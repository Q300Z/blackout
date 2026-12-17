package com.maalsi.blackout.app.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.mesh.MeshIdentity
import com.maalsi.blackout.app.mesh.MeshKeys
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.mesh.isIgnoringBatteryOptimizations
import com.maalsi.blackout.app.mesh.meshEnabledFlow
import com.maalsi.blackout.app.mesh.tracerEnabledFlow
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.app.ui.mesh.P4aHeader
import com.maalsi.blackout.app.ui.mesh.addressHint
import com.maalsi.blackout.app.ui.mesh.agoLabel
import com.maalsi.blackout.p2p.TransmissionItem
import com.maalsi.blackout.p2p.TransmissionKind
import com.maalsi.blackout.p2p.TransmissionState
import kotlinx.coroutines.launch

/** Settings & devices hub (mockup .stitch/screens/st_settings.html). */
@Composable
fun SettingsScreen(navController: NavHostController) {
    val context = LocalContext.current
    val deviceName by MeshIdentity.nameFlow(context).collectAsState(initial = null)
    var admin by remember { mutableStateOf(false) }
    val fingerprint by MeshKeys.fingerprintFlow(context).collectAsState(initial = null)
    val peers by MeshUiState.registry.collectAsState()
    val queue by MeshUiState.queueItems.collectAsState()
    val now = System.currentTimeMillis()

    LaunchedEffect(Unit) {
        MeshIdentity.adminFlow(context).collect { admin = it }
    }

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            P4aHeader("Settings & devices", onBack = { navController.popBackStack() })

            DeviceIdentitySection(
                name = deviceName ?: "This device",
                fingerprintLabel = fingerprint,
                onEdit = { navController.navigate(Routes.MESH_IDENTITY) },
            )

            NearbyDevicesSection(peers, now)

            // Visible to every device (not admin-gated): the radio kill-switch
            // and the opt-in tracer.
            MeshRadioSection(context)
            TracerSection(context)

            // Audit fix 3 — demo reliability: always visible (not admin-
            // gated), shows the battery-optimization exemption status and
            // re-opens the system dialog when needed.
            DemoBatterySection(context)

            // Admin-only sections: rendered ONLY for admins (same
            // MeshIdentity.adminFlow gate as AlertsCenter). Non-admins see
            // nothing here — no "Admin only" placeholder for regular users;
            // the "Admin mode (demo)" toggle above is the single door, and
            // direct deep links to the admin screens still hit their own
            // AdminGuard refusal panel.
            if (admin) {
                SharedPositionsEntry(navController)
                MeshTechnicalSection(peers, queue, navController)
            }
        }
    }
}

@Composable
private fun DeviceIdentitySection(
    name: String,
    fingerprintLabel: String?,
    onEdit: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isAdmin by MeshIdentity.adminFlow(context).collectAsState(initial = false)
    Column {
        PhaseLabel("Device identity")
        SpacerHeight(8.dp)
        MaalsiCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BlackoutColors.Primary.copy(alpha = 0.10f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        BlackoutColors.Primary.copy(alpha = 0.25f),
                    ),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Key,
                            contentDescription = null,
                            tint = BlackoutColors.Primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier.padding(start = 14.dp).weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = BlackoutColors.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        SpacerHeight(4.dp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "ID " + (fingerprintLabel?.uppercase() ?: "···· ····"),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = BlackoutColors.TextMuted,
                            )
                            Tag("Your device", BlackoutColors.Primary)
                        }
                    }
                    IconButton(onClick = onEdit) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Edit device name",
                            tint = BlackoutColors.TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // Security fix #3: one-tap admin toggle (demo) — reuses the exact
        // MeshIdentity.setAdmin flag the whole app already gates on, so no
        // separate "Device identity" detour is needed to become admin.
        SpacerHeight(8.dp)
        MaalsiCard(withBorder = true) {
            SettingSwitchRow(
                title = "Admin mode (demo)",
                subtitle = "Create alerts and view shared positions",
                checked = isAdmin,
                onCheckedChange = { on ->
                    scope.launch { MeshIdentity.setAdmin(context, on) }
                },
            )
        }
    }
}

@Composable
private fun NearbyDevicesSection(
    peers: List<com.maalsi.blackout.p2p.PeerRegistry.Entry>,
    now: Long,
) {
    Column {
        PhaseLabel("Nearby devices")
        SpacerHeight(8.dp)
        MaalsiCard(withBorder = true) {
            if (peers.isEmpty()) {
                Text(
                    text = "No mesh device heard yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextDisabled,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            peers.forEach { peer ->
                val age = now - peer.lastSeenAt
                val offline = age > 90_000
                DeviceRow(
                    name = peer.name ?: addressHint(peer.deviceId),
                    dotColor = when {
                        offline -> BlackoutColors.TextDisabled
                        age < 5_000 -> BlackoutColors.Success
                        else -> BlackoutColors.TextMuted
                    },
                    tags = buildList {
                        if (!peer.isAdmin) add("peer" to BlackoutColors.TextMuted)
                        if (peer.isAdmin) add("ADMIN" to BlackoutColors.Primary)
                    },
                    lastSeen = if (offline) "offline" else agoLabel(age),
                    lastSeenMuted = offline,
                )
            }
        }
    }
}

@Composable
private fun DeviceRow(
    name: String,
    dotColor: Color,
    tags: List<Pair<String, Color>>,
    lastSeen: String,
    lastSeenMuted: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .background(dotColor, CircleShape),
        )
        Row(
            modifier = Modifier.padding(start = 12.dp).weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                color = BlackoutColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            tags.forEach { (label, color) -> Tag(label, color) }
        }
        Text(
            text = lastSeen,
            style = MaterialTheme.typography.bodySmall,
            color = if (lastSeenMuted) BlackoutColors.TextDisabled else BlackoutColors.TextMuted,
        )
    }
}

/**
 * "Mesh radio" kill-switch — visible to every device (not admin-gated).
 * Off stops the BLE transport, the gossip engine and the tracer loop
 * ([MeshService.setMeshEnabled]); on restarts them through the normal boot
 * path. Persisted in the mesh_settings DataStore, so it survives restarts.
 *
 * Inclut également le toggle "Wi-Fi Direct boost" avec demande de permission
 * runtime (`NEARBY_WIFI_DEVICES` sur API 33+, sinon `ACCESS_FINE_LOCATION`).
 */
@Composable
private fun MeshRadioSection(context: Context) {
    val meshEnabled by meshEnabledFlow(context).collectAsState(initial = true)
    val wifiDirectEnabled by MeshService.wifiDirectEnabledFlow(context).collectAsState(initial = true)
    var wifiPermissionDenied by remember { mutableStateOf(false) }

    val wifiPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.NEARBY_WIFI_DEVICES
    } else {
        Manifest.permission.ACCESS_FINE_LOCATION
    }
    val wifiSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    // Vérifie dynamiquement la permission Wi-Fi à chaque reprise d'écran.
    var hasWifiPermission by remember {
        mutableStateOf(
            context.checkSelfPermission(wifiPermission) == PackageManager.PERMISSION_GRANTED,
        )
    }
    LifecycleResumeEffect(wifiPermission) {
        hasWifiPermission =
            context.checkSelfPermission(wifiPermission) == PackageManager.PERMISSION_GRANTED
        if (hasWifiPermission) {
            wifiPermissionDenied = false
        }
        onPauseOrDispose { }
    }

    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasWifiPermission = granted
        if (granted) {
            wifiPermissionDenied = false
            MeshService.setWifiDirectEnabled(context, true)
        } else {
            wifiPermissionDenied = true
            MeshService.setWifiDirectEnabled(context, false)
        }
    }

    Column {
        PhaseLabel("Mesh")
        SpacerHeight(8.dp)
        MaalsiCard(withBorder = true) {
            SettingSwitchRow(
                title = "Mesh radio",
                subtitle = "Bluetooth mesh for alerts and encrypted messages",
                checked = meshEnabled,
                onCheckedChange = { MeshService.setMeshEnabled(context, it) },
            )
            SpacerHeight(12.dp)
            SettingSwitchRow(
                title = "Wi-Fi Direct boost",
                subtitle = if (!wifiSupported) {
                    "Requires Android 10+"
                } else {
                    "High-speed P2P relay with automatic Bluetooth fallback"
                },
                checked = wifiDirectEnabled && hasWifiPermission,
                enabled = wifiSupported && meshEnabled,
                onCheckedChange = { checked ->
                    if (checked) {
                        wifiPermissionDenied = false
                        val granted = context.checkSelfPermission(wifiPermission) ==
                            PackageManager.PERMISSION_GRANTED
                        hasWifiPermission = granted
                        if (granted) {
                            MeshService.setWifiDirectEnabled(context, true)
                        } else {
                            wifiPermissionLauncher.launch(wifiPermission)
                        }
                    } else {
                        wifiPermissionDenied = false
                        MeshService.setWifiDirectEnabled(context, false)
                    }
                },
            )
            if (wifiPermissionDenied) {
                SpacerHeight(6.dp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Wi-Fi Direct permission denied",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.Danger,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                        .setData(Uri.fromParts("package", context.packageName, null))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            } catch (_: ActivityNotFoundException) {
                                // Certains OEM masquent l'écran des paramètres de l'application.
                            }
                        },
                    ) {
                        Text(
                            text = "Open settings",
                            color = BlackoutColors.Primary,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

/**
 * "Tracer mode" — opt-in location sharing with admin peers. Visible to every
 * device; turning it on asks for ACCESS_FINE_LOCATION at runtime (a denied
 * permission switches the toggle back off and shows a discreet note). While
 * the mesh radio is off the sharing loop does not run (and [MeshService.
 * setMeshEnabled] stops it explicitly).
 */
@Composable
private fun TracerSection(context: Context) {
    val enabled by tracerEnabledFlow(context).collectAsState(initial = false)
    var permissionDenied by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            permissionDenied = false
            MeshService.setTracerEnabled(context, true)
        } else {
            permissionDenied = true
            MeshService.setTracerEnabled(context, false)
        }
    }

    Column {
        PhaseLabel("Tracer mode")
        SpacerHeight(8.dp)
        MaalsiCard(withBorder = true) {
            SettingSwitchRow(
                title = "Share my location with admins",
                subtitle = "Sends your position to admin devices every 5 minutes while the mesh is on",
                checked = enabled && !permissionDenied,
                onCheckedChange = { on ->
                    if (on) {
                        permissionDenied = false
                        val granted = context
                            .checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            MeshService.setTracerEnabled(context, true)
                        } else {
                            permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                        }
                    } else {
                        permissionDenied = false
                        MeshService.setTracerEnabled(context, false)
                    }
                },
            )
            if (permissionDenied) {
                SpacerHeight(6.dp)
                Text(
                    text = "Location permission denied",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextDisabled,
                )
            }
        }
    }
}

/**
 * Audit fix 3 — "Demo & battery": permanent, non-admin entry showing the
 * battery-optimization exemption status and a button to re-open the system
 * dialog. Calm tone: informational card, no alarm.
 */
@Composable
private fun DemoBatterySection(context: Context) {
    var exempted by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    // Refresh whenever the user comes back from the system dialog.
    LifecycleResumeEffect(Unit) {
        exempted = isIgnoringBatteryOptimizations(context)
        onPauseOrDispose { }
    }

    Column {
        PhaseLabel("Demo & battery")
        SpacerHeight(8.dp)
        MaalsiCard(withBorder = true) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BlackoutColors.Primary.copy(alpha = 0.10f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        BlackoutColors.Primary.copy(alpha = 0.25f),
                    ),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.BatteryChargingFull,
                            contentDescription = null,
                            tint = BlackoutColors.Primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                ) {
                    Text(
                        text = "Background activity",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Text,
                    )
                    SpacerHeight(2.dp)
                    Text(
                        text = if (exempted) {
                            "Exempted — the mesh keeps running in the background."
                        } else {
                            "Not exempted — Android may stop the mesh to save battery. " +
                                "Exempting keeps alert delivery reliable during a demo."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (exempted) BlackoutColors.Success else BlackoutColors.TextMuted,
                    )
                }
                if (!exempted) {
                    TextButton(
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                        .setData(Uri.parse("package:${context.packageName}"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            } catch (_: ActivityNotFoundException) {
                                // Some OEMs strip the dialog; nothing else to do here.
                            }
                        },
                    ) {
                        Text(
                            text = "Exempt",
                            color = BlackoutColors.Primary,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

/** One label + subtitle + trailing [Switch] settings row. */
@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { onCheckedChange(it) },
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (enabled) BlackoutColors.Text else BlackoutColors.TextDisabled,
            )
            SpacerHeight(2.dp)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) BlackoutColors.TextMuted else BlackoutColors.TextDisabled,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = BlackoutColors.Surface,
                checkedTrackColor = BlackoutColors.Primary,
                uncheckedThumbColor = BlackoutColors.TextDisabled,
                uncheckedTrackColor = BlackoutColors.SurfaceRaised,
            ),
        )
    }
}

/**
 * Admin-only entry point to the tracer "Shared positions" view
 * (Routes.MESH_POSITIONS) — same MeshIdentity.adminFlow gate as the rest of
 * the admin block.
 */
@Composable
private fun SharedPositionsEntry(navController: NavHostController) {
    MaalsiCard(
        modifier = Modifier.clickable { navController.navigate(Routes.MESH_POSITIONS) },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BlackoutColors.Primary.copy(alpha = 0.10f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    BlackoutColors.Primary.copy(alpha = 0.25f),
                ),
                modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = BlackoutColors.Primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = "Shared positions",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Text,
                )
                Text(
                    text = "Only visible to admins",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = BlackoutColors.TextMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun MeshTechnicalSection(
    peers: List<com.maalsi.blackout.p2p.PeerRegistry.Entry>,
    queue: List<TransmissionItem>,
    navController: NavHostController,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = BlackoutColors.TextMuted,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "Mesh technical",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.2.sp,
                    ),
                    color = BlackoutColors.TextMuted,
                )
            }
            Text(
                text = "admin view",
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextDisabled,
            )
        }

        DhtTableCard(peers)

        QueueCard(queue, navController)

        // Audit fix 4: raw radio/relay telemetry — admin-gated like the rest
        // of this section (useful to the demo operator, noise to end users).
        MaalsiCard(
            modifier = Modifier.clickable { navController.navigate(Routes.MESH_DIAGNOSTICS) },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BlackoutColors.Primary.copy(alpha = 0.10f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        BlackoutColors.Primary.copy(alpha = 0.25f),
                    ),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.BugReport,
                            contentDescription = null,
                            tint = BlackoutColors.Primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                ) {
                    Text(
                        text = "Mesh diagnostics",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Text,
                    )
                    Text(
                        text = "Scan, advertising, relays and error telemetry",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = BlackoutColors.TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun DhtTableCard(peers: List<com.maalsi.blackout.p2p.PeerRegistry.Entry>) {
    MaalsiCard(withBorder = true) {
        Text(
            text = "DHT table",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = BlackoutColors.Text,
        )
        SpacerHeight(12.dp)
        DhtHeader()
        if (peers.isEmpty()) {
            Text(
                text = "Registry empty — no PRESENCE record yet.",
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextDisabled,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        peers.forEach { peer ->
            DhtRow(
                nodeId = addressHint(peer.deviceId),
                role = if (peer.isAdmin) "admin" else "peer",
                roleColor = if (peer.isAdmin) BlackoutColors.Primary else BlackoutColors.TextMuted,
            )
        }
    }
}

@Composable
private fun DhtHeader() {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "node id",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = BlackoutColors.TextMuted,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "role",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = BlackoutColors.TextMuted,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "hops",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = BlackoutColors.TextMuted,
        )
    }
}

@Composable
private fun DhtRow(nodeId: String, role: String, roleColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = nodeId,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = BlackoutColors.Text,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = role,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = roleColor,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "1",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = BlackoutColors.TextMuted,
        )
    }
}

@Composable
private fun QueueCard(
    queue: List<TransmissionItem>,
    navController: NavHostController,
) {
    MaalsiCard(
        modifier = Modifier.clickable { navController.navigate(Routes.MESH_TRANSMISSIONS) },
    ) {
        Text(
            text = "Transmissions queue",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = BlackoutColors.Text,
        )
        SpacerHeight(8.dp)
        if (queue.isEmpty()) {
            Text(
                text = "Queue empty.",
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextDisabled,
            )
        }
        queue.forEach { item -> QueueRow(item) }
    }
}

@Composable
private fun QueueRow(item: TransmissionItem) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = BlackoutColors.SurfaceRaised,
            border = androidx.compose.foundation.BorderStroke(1.dp, BlackoutColors.Border),
        ) {
            Text(
                text = item.kind.name,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = BlackoutColors.Text,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Column(
            modifier = Modifier.padding(start = 10.dp).weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = BlackoutColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${item.attempts} ${if (item.attempts == 1) "retry" else "retries"}",
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextMuted,
            )
        }
        val (statusLabel, statusColor) = when (item.state) {
            TransmissionState.DONE -> "sent" to BlackoutColors.Success
            TransmissionState.FAILED -> "failed" to BlackoutColors.Primary
            else -> "pending" to BlackoutColors.Primary
        }
        Tag(statusLabel, statusColor)
    }
}

@Composable
private fun Tag(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.12f),
        border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.30f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}