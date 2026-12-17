package com.maalsi.blackout.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backpack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cabin
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContactEmergency
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.alerts.rememberActiveAlerts
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.data.AlertHistoryRecord
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.p2p.AlertTemplates

@Composable
fun HomeScreen(navController: NavHostController) {
    val peers by MeshUiState.registry.collectAsState()
    val sessionAlerts by MeshUiState.sessionAlerts.collectAsState()

    // Real grid state: ACTIVE alerts in the SQLDelight history — same source
    // AlertsCenterScreen renders its banner from. Re-queried on every inbound
    // alert (trigger) and every resume; resolutions are not pushed so the
    // resume re-query keeps the list honest.
    val activeAlerts = rememberActiveAlerts(sessionAlerts.size)

    // "Get ready step by step" progression: kit checklist + quiz best score +
    // guide sections read, from the local ProgressStore (re-read on resume).
    val readiness = rememberReadiness()

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            HomeHeader(
                activeAlerts = activeAlerts.size,
                onScheduleClick = { navController.navigate(Routes.ALERTS_CENTER) },
            )

            GridStatusBanner(
                latest = activeAlerts.firstOrNull(),
                onClick = { navController.navigate(Routes.ALERTS_CENTER) },
            )

            ReadinessCard(readiness, navController)

            BePreparedSection(navController, readiness)

            EmergencyCardShortcut(navController)

            SettingsDevicesCard(
                peers = peers.size,
                onClick = { navController.navigate(Routes.SETTINGS) },
            )
        }
    }
}

@Composable
private fun HomeHeader(activeAlerts: Int, onScheduleClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.Bolt,
                contentDescription = null,
                tint = BlackoutColors.Primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Blackout!",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp,
                ),
                color = BlackoutColors.Text,
            )
        }
        Box {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BlackoutColors.Surface,
                modifier = Modifier
                    .size(44.dp)
                    .clickable(onClick = onScheduleClick),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = "Alerts",
                        tint = BlackoutColors.Text,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (activeAlerts > 0) {
                // Simple dot (no counter): at least one active alert exists.
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 2.dp, y = (-2).dp)
                        .size(10.dp)
                        .background(BlackoutColors.Primary, CircleShape),
                )
            }
        }
    }
}

/**
 * Grid-status banner: colored dot + "Grid status" + the most recent ACTIVE
 * alert (type — short message, truncated) or the normal state. Tapping it
 * opens the Alerts centre. [latest] is the newest active history row (null =
 * no active alert); the text comes from the row itself (free text or the
 * textRef template), so no payload decoding is needed here.
 */
@Composable
private fun GridStatusBanner(latest: AlertHistoryRecord?, onClick: () -> Unit) {
    val alerting = latest != null
    val message = if (latest == null) {
        null
    } else {
        val text = latest.text ?: AlertTemplates.textFor(latest.textRef)
        if (text.length > BANNER_MESSAGE_MAX) text.take(BANNER_MESSAGE_MAX).trimEnd() + "…"
        else text
    }
    MaalsiCard(
        modifier = Modifier.clickable(onClick = onClick),
        withBorder = true,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(
                        if (alerting) BlackoutColors.Primary else BlackoutColors.Success,
                        CircleShape,
                    ),
            )
            Row(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Grid status: ",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BlackoutColors.Text,
                )
                Text(
                    text = if (latest == null) "Normal" else categoryLabel(latest.category),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = if (alerting) BlackoutColors.Primary else BlackoutColors.Success,
                )
                Text(
                    text = if (message == null) " — no active alerts" else " — $message",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BlackoutColors.TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Open alerts",
                tint = BlackoutColors.TextMuted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Short human label for an alert category (see AlertTemplates: 1..3). */
private fun categoryLabel(category: Int): String = when (category) {
    1 -> "Outage"
    2 -> "Shelter"
    3 -> "Normalization"
    else -> "Alert"
}

private const val BANNER_MESSAGE_MAX = 60

/**
 * "Get ready step by step" — the interactive progression card: global bar
 * (mean of the three steps) + one tappable row per step (kit, quiz, guide)
 * with live counters from the ProgressStore.
 */
@Composable
private fun ReadinessCard(readiness: Readiness, navController: NavHostController) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = BlackoutColors.SurfaceRaised,
        border = BorderStroke(1.dp, BlackoutColors.Border),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Get ready step by step",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Text,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${(readiness.overall * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Primary,
                )
            }
            LinearProgressIndicator(
                progress = { readiness.overall.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = BlackoutColors.Primary,
                trackColor = BlackoutColors.Border,
                strokeCap = StrokeCap.Round,
            )
            Text(
                text = readiness.encouragement(),
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextMuted,
            )

            StepRow(
                icon = Icons.Filled.Backpack,
                label = "Emergency Kit",
                status = "${readiness.kitPacked} of ${readiness.kitTotal} items packed",
                statusColor = if (readiness.kitDone) BlackoutColors.Success else BlackoutColors.TextMuted,
                done = readiness.kitDone,
                onClick = { navController.navigate(Routes.KIT) },
            )
            StepRow(
                icon = Icons.Filled.Psychology,
                label = "Reflex Quiz",
                status = when {
                    readiness.quizBest == null -> "Not taken yet"
                    readiness.quizDone -> "Best: ${readiness.quizBest}/${readiness.quizTotal} · Completed ✓"
                    else -> "Best: ${readiness.quizBest}/${readiness.quizTotal}"
                },
                statusColor = when {
                    readiness.quizBest == null -> BlackoutColors.Primary
                    readiness.quizDone -> BlackoutColors.Success
                    else -> BlackoutColors.TextMuted
                },
                done = readiness.quizDone,
                onClick = { navController.navigate(Routes.QUIZ) },
            )
            StepRow(
                icon = Icons.AutoMirrored.Filled.MenuBook,
                label = "Guide",
                status = "${readiness.guidesRead} of ${readiness.guidesTotal} guides read",
                statusColor = if (readiness.guidesDone) BlackoutColors.Success else BlackoutColors.TextMuted,
                done = readiness.guidesDone,
                onClick = { navController.navigate(Routes.SECTIONS) },
            )
        }
    }
}

/** One tappable progression row inside [ReadinessCard]. */
@Composable
private fun StepRow(
    icon: ImageVector,
    label: String,
    status: String,
    statusColor: androidx.compose.ui.graphics.Color,
    done: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (done) BlackoutColors.Success else BlackoutColors.Primary,
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = BlackoutColors.Text,
            )
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
            )
        }
        Icon(
            imageVector = if (done) Icons.Filled.CheckCircle else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = if (done) BlackoutColors.Success else BlackoutColors.TextMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun BePreparedSection(navController: NavHostController, readiness: Readiness) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Be prepared",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = BlackoutColors.Text,
        )
        // Three EQUAL tiles on one row (same width via weight, same height
        // via PREP_TILE_HEIGHT) so nothing looks odd-sized.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrepTile(
                icon = Icons.Filled.Backpack,
                label = "Emergency Kit",
                subtitle = "${readiness.kitPacked}/${readiness.kitTotal} packed",
                subtitleColor = if (readiness.kitDone) BlackoutColors.Success else BlackoutColors.TextMuted,
                modifier = Modifier.weight(1f),
            ) {
                navController.navigate(Routes.KIT)
            }
            PrepTile(
                icon = Icons.Filled.Cabin,
                label = "Shelters",
                subtitle = "${ContentRepository.shelters.size} nearby",
                modifier = Modifier.weight(1f),
            ) {
                navController.navigate(Routes.SHELTERS)
            }
            PrepTile(
                icon = Icons.Filled.Psychology,
                label = "Reflex Quiz",
                subtitle = "${ContentRepository.quizQuestions.size} questions",
                modifier = Modifier.weight(1f),
            ) {
                navController.navigate(Routes.QUIZ)
            }
        }
    }
}

/** Fixed tile height so all three "Be prepared" tiles are identical. */
private val PREP_TILE_HEIGHT = 148.dp

@Composable
private fun PrepTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier,
    subtitle: String? = null,
    subtitleColor: androidx.compose.ui.graphics.Color = BlackoutColors.TextMuted,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .height(PREP_TILE_HEIGHT)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = BlackoutColors.SurfaceRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, BlackoutColors.Border),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BlackoutColors.Surface,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = BlackoutColors.Primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = BlackoutColors.Text,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmergencyCardShortcut(navController: NavHostController) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { navController.navigate(Routes.EMERGENCY) },
        shape = RoundedCornerShape(16.dp),
        color = BlackoutColors.SurfaceRaised,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            BlackoutColors.Primary.copy(alpha = 0.5f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BlackoutColors.Primary,
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.ContactEmergency,
                        contentDescription = null,
                        tint = BlackoutColors.OnPrimary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Emergency Card",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Text,
                )
                Text(
                    text = "112 · contacts · key actions",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = BlackoutColors.Primary,
            )
        }
    }
}

@Composable
private fun SettingsDevicesCard(peers: Int, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = BlackoutColors.Surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, BlackoutColors.Border),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BlackoutColors.SurfaceRaised,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = null,
                        tint = BlackoutColors.TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = BlackoutColors.Text,
                )
                Text(
                    text = "$peers peer${if (peers == 1) "" else "s"} connected",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = BlackoutColors.TextMuted,
            )
        }
    }
}