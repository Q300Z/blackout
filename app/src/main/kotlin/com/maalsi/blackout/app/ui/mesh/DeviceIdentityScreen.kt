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
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.BuildConfig
import com.maalsi.blackout.app.mesh.MeshIdentity
import com.maalsi.blackout.app.mesh.MeshKeys
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.p2p.DeviceIdentity
import kotlinx.coroutines.launch

/**
 * P4a — Device Identity (mockup .stitch/designs/device-identity.html):
 * rename this device (the name advertised in PRESENCE records), toggle the
 * local admin role, and see how other mesh devices will see us.
 */
@Composable
fun DeviceIdentityScreen(navController: NavHostController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var name by remember { mutableStateOf("") }
    var admin by remember { mutableStateOf(false) }
    var myFingerprint by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var savedFlash by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        name = MeshIdentity.ensureName(context)
        admin = MeshIdentity.isAdmin(context)
        // P4b: X25519 key generated on first run; its fingerprint is the
        // stable identity peers use to encrypt messages to us.
        myFingerprint = MeshKeys.fingerprint(context)
        loaded = true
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
            P4aHeader("Device Identity", onBack = { navController.popBackStack() })

            // ---- name ----
            MaalsiCard {
                Text(
                    text = "Your name",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Text,
                )
                SpacerHeight(8.dp)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(32) },
                    singleLine = true,
                    label = { Text("Device name") },
                    supportingText = { Text("Shown to nearby devices instead of your address") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { name = MeshIdentity.randomName() }) {
                        Text(
                            text = "↻ Random name",
                            color = BlackoutColors.Primary,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                SpacerHeight(8.dp)
                Text(
                    text = "Nearby devices see: $name",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }

            // ---- admin role ----
            MaalsiCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Admin",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = BlackoutColors.Text,
                        )
                        Text(
                            text = "Admins can compose alerts and view the network registry",
                            style = MaterialTheme.typography.bodySmall,
                            color = BlackoutColors.TextMuted,
                        )
                        Text(
                            text = "MAALSI master mode (demo setting)",
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextDisabled,
                        )
                    }
                    Switch(checked = admin, onCheckedChange = { admin = it })
                }
            }

            // ---- preview ----
            MaalsiCard(withBorder = false) {
                Text(
                    text = "How others see you",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextDisabled,
                )
                SpacerHeight(6.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = name.ifBlank { "…" },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Text,
                    )
                    P4aChip(
                        selected = true,
                        onClick = { },
                        label = if (admin) "Admin" else "User",
                    )
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
                SpacerHeight(6.dp)
                Text(
                    text = "✓ signed MAALSI · device key ${DeviceIdentity.get(context).publicKeyHex.take(16)}…",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.Success,
                )
                if (myFingerprint != null) {
                    SpacerHeight(4.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Key,
                            contentDescription = null,
                            tint = BlackoutColors.TextMuted,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "mesh key ${fingerprintLabel(myFingerprint!!)} — " +
                                "peers encrypt private messages to it",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            ),
                            color = BlackoutColors.TextMuted,
                        )
                    }
                }
            }

            if (loaded) {
                OrangeButton(
                    text = "Save identity",
                    onClick = {
                        scope.launch {
                            MeshIdentity.setName(context, name)
                            MeshIdentity.setAdmin(context, admin)
                            savedFlash = true
                        }
                    },
                )
            }
            if (savedFlash) {
                Text(
                    text = "Device identity updated",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.Success,
                )
            }
        }
    }
}