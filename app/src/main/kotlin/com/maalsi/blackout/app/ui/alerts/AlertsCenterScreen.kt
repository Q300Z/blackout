package com.maalsi.blackout.app.ui.alerts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cabin
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cyclone
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.app.mesh.MeshIdentity
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.app.ui.mesh.agoLabel
import com.maalsi.blackout.data.AlertHistoryRecord
import com.maalsi.blackout.p2p.AlertTemplates

/** Alerts centre (mockup .stitch/screens/st_alerts_center.html): active alert
 * banner + local alert history. The compose button only shows for admins. */
@Composable
fun AlertsCenterScreen(navController: NavHostController) {
    val context = LocalContext.current
    val alertsVersion by MeshUiState.alertsChanged.collectAsState()
    var history by remember { mutableStateOf<List<AlertHistoryRecord>>(emptyList()) }
    var hopsById by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var admin by remember { mutableStateOf(false) }

    LaunchedEffect(alertsVersion) {
        val store = AppStores.alertStore(context)
        history = store.history(limit = 100)
        hopsById = store.inbox(limit = 200).associate { it.alertId to it.hops }
    }
    LaunchedEffect(Unit) {
        MeshIdentity.adminFlow(context).collect { admin = it }
    }

    val active = history.firstOrNull { it.status == AlertHistoryRecord.STATUS_ACTIVE }
    val now = System.currentTimeMillis()

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { navController.popBackStack() }) {
                    Icon(
                        imageVector = Icons.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = BlackoutColors.Text,
                    )
                }
                Text(
                    text = "Alerts",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Text,
                    modifier = Modifier.padding(start = 8.dp).weight(1f),
                )
                if (admin) {
                    Surface(
                        shape = CircleShape,
                        color = BlackoutColors.Primary,
                        modifier = Modifier
                            .size(40.dp)
                            .clickable { navController.navigate(Routes.MESH_COMPOSE) },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "+",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = BlackoutColors.OnPrimary,
                            )
                        }
                    }
                }
            }

            if (active != null) {
                ActiveAlertBanner(active, hopsById[active.alertId], now)
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhaseLabel("Recent alerts")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (admin && active != null) {
                            TextButton(onClick = { MeshService.resolveAllAlerts() }) {
                                Text(
                                    text = "Clear all",
                                    color = BlackoutColors.Primary,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                        Text(
                            text = "${history.size} updates",
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextDisabled,
                        )
                    }
                }
                if (history.isEmpty()) {
                    MaalsiCard(withBorder = false) {
                        Text(
                            text = "No alerts yet — you are all set.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = BlackoutColors.TextMuted,
                        )
                    }
                } else {
                    history.forEach { row -> AlertCard(row, hopsById[row.alertId], now) }
                }
            }
        }
    }
}

@Composable
private fun ActiveAlertBanner(record: AlertHistoryRecord, hops: Int?, now: Long) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = BlackoutColors.SurfaceRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, BlackoutColors.Border),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(BlackoutColors.Primary),
            )
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 5.dp)
                        .size(12.dp)
                        .background(BlackoutColors.Primary, CircleShape),
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "ACTIVE — ${recordTitle(record)}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = BlackoutColors.Text,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = agoLabel(now - record.issuedAt * 1000),
                            style = MaterialTheme.typography.bodySmall,
                            color = BlackoutColors.TextMuted,
                        )
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.bodySmall,
                            color = BlackoutColors.TextDisabled,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SettingsInputAntenna,
                                contentDescription = null,
                                tint = BlackoutColors.TextMuted,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Via mesh" + (hops?.let { " · $it hops" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = BlackoutColors.TextMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertCard(record: AlertHistoryRecord, hops: Int?, now: Long) {
    val isActive = record.status == AlertHistoryRecord.STATUS_ACTIVE
    val tint = categoryColor(record.category)
    MaalsiCard {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tint.copy(alpha = 0.15f),
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = categoryIcon(record.category),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = recordTitle(record),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = BlackoutColors.Text,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = agoLabel(now - record.issuedAt * 1000),
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
                Text(
                    text = recordBody(record),
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .height(1.dp)
                        .background(BlackoutColors.Border.copy(alpha = 0.6f)),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SettingsInputAntenna,
                            contentDescription = null,
                            tint = BlackoutColors.TextMuted,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "Mesh" + (hops?.let { " · $it hops" } ?: ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextMuted,
                        )
                    }
                    if (isActive) {
                        Text(
                            text = "● Active",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = BlackoutColors.Primary,
                        )
                    } else {
                        Text(
                            text = "✓ signed MAALSI",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = BlackoutColors.Success,
                        )
                    }
                }
            }
        }
    }
}

private fun recordTitle(record: AlertHistoryRecord): String {
    val text = record.text?.takeIf { it.isNotBlank() }
        ?: AlertTemplates.textFor(record.textRef)
        ?: "Alert"
    return text.lineSequence().first().take(80)
}

private fun recordBody(record: AlertHistoryRecord): String =
    record.text?.takeIf { it.isNotBlank() }
        ?: AlertTemplates.textFor(record.textRef)
        ?: "Alert received over the mesh."

private fun categoryIcon(category: Int): ImageVector = when (category) {
    1 -> Icons.Filled.Bolt
    2 -> Icons.Filled.Cabin
    3 -> Icons.Filled.CheckCircle
    4 -> Icons.Filled.Cyclone
    5 -> Icons.Filled.WaterDrop
    else -> Icons.Filled.Campaign
}

@Composable
private fun categoryColor(category: Int) = when (category) {
    2, 3 -> BlackoutColors.Success
    5 -> BlackoutColors.TextMuted
    else -> BlackoutColors.Primary
}