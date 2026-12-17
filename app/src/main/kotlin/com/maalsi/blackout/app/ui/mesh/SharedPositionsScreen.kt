package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.TracerStore
import com.maalsi.blackout.app.mesh.MeshIdentity
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.AdminOnlyPanel
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.data.SharedPosition
import com.maalsi.blackout.p2p.x25519Fingerprint
import java.util.Locale

/**
 * P4b tracer — Shared positions (mockup .stitch/screens/st_admin_positions.html):
 * admin-only view of every position received through the tracer
 * ([TracerStore.positionsFlow]). The "map" is a stylized Canvas-drawn street
 * grid with projected position dots — deliberately NOT a realistic map.
 *
 * Real gate (not just a hidden entry point): the route is reachable from any
 * back stack / deep link, so the screen itself refuses to render positions
 * unless the local admin flag is set.
 */
@Composable
fun SharedPositionsScreen(navController: NavHostController) {
    val context = LocalContext.current
    val isAdmin by MeshIdentity.adminFlow(context).collectAsState(initial = false)
    val positions by TracerStore.positionsFlow(context).collectAsState(initial = emptyList())
    val registry by MeshUiState.registry.collectAsState()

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
                title = "Shared positions",
                onBack = { navController.popBackStack() },
                subtitle = "Only visible to admins",
                trailing = {
                    Box(
                        modifier = Modifier
                            .background(
                                BlackoutColors.SurfaceRaised,
                                RoundedCornerShape(50),
                            )
                            .border(1.dp, BlackoutColors.Border, RoundedCornerShape(50))
                            .padding(8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = "Admins only",
                            tint = BlackoutColors.Primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                },
            )

            if (!isAdmin) {
                // Hard gate (security fix #2): positions never render for
                // non-admins, whatever route led here (back stack, deep
                // link, direct navigate()) — discreet panel + way home.
                AdminOnlyPanel(navController)
                return@ScreenBackground
            }

            // ---- stylized map header (street grid + projected dots) ----
            MapHeader(positions)

            // ---- people sharing ----
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val now = System.currentTimeMillis()
                val activeCount = positions.count { isFresh(it, now) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "People sharing",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = BlackoutColors.Text,
                    )
                    Text(
                        text = "$activeCount active",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (activeCount > 0) {
                            BlackoutColors.Success
                        } else {
                            BlackoutColors.TextMuted
                        },
                    )
                }

                if (positions.isEmpty()) {
                    Text(
                        text = "No one is sharing their location yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                    )
                } else {
                    MaalsiCard {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            positions.forEach { position ->
                                PositionRow(
                                    position = position,
                                    displayName = displayNameFor(position, registry),
                                )
                            }
                        }
                    }
                }
            }

            // ---- privacy reassurance ----
            MaalsiCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = BlackoutColors.Success,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Positions are shared only with admins. Anyone can " +
                            "turn off tracking in Settings at any time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }
        }
    }
}

/**
 * Street-grid "map": dark panel, orthogonal streets + two diagonal avenues,
 * one orange dot per stored position (pseudo-projected on a padded bounding
 * box — stylized on purpose, no realistic map rendering).
 */
@Composable
private fun MapHeader(positions: List<SharedPosition>) {
    val shape = RoundedCornerShape(16.dp)
    // Colors must be read in composable context (BlackoutColors getters are
    // @ReadOnlyComposable) — hoist them out of the Canvas draw lambda.
    val mapStreet = BlackoutColors.MapStreet
    val mapAccent = BlackoutColors.Accent
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp)
            .background(BlackoutColors.MapBackground, shape)
            .border(1.dp, BlackoutColors.Border, shape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val street = mapStreet
            val step = 34.dp.toPx()
            var x = step / 2
            while (x < size.width) {
                drawLine(street, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
                x += step
            }
            var y = step / 2
            while (y < size.height) {
                drawLine(street, Offset(0f, y), Offset(size.width, y), strokeWidth = 2f)
                y += step
            }
            // Two diagonal avenues for character.
            drawLine(
                street,
                Offset(0f, size.height * 0.82f),
                Offset(size.width, size.height * 0.12f),
                strokeWidth = 5f,
            )
            drawLine(
                street,
                Offset(size.width * 0.18f, 0f),
                Offset(size.width * 0.72f, size.height),
                strokeWidth = 5f,
            )
            // Position dots (pseudo-projection of the stored fixes).
            if (positions.isNotEmpty()) {
                val lats = positions.map { it.lat }
                val lons = positions.map { it.lon }
                val minLat = lats.min()
                val maxLat = lats.max()
                val minLon = lons.min()
                val maxLon = lons.max()
                val padX = size.width * 0.12f
                val padY = size.height * 0.16f
                val w = size.width - 2 * padX
                val h = size.height - 2 * padY
                positions.forEach { position ->
                    val fx = if (maxLon > minLon) {
                        ((position.lon - minLon) / (maxLon - minLon)).toFloat()
                    } else {
                        0.5f
                    }
                    // North up: higher latitude → higher on the canvas.
                    val fy = if (maxLat > minLat) {
                        1f - ((position.lat - minLat) / (maxLat - minLat)).toFloat()
                    } else {
                        0.5f
                    }
                    val center = Offset(padX + fx * w, padY + fy * h)
                    drawCircle(
                        color = mapAccent.copy(alpha = 0.30f),
                        radius = 11.dp.toPx(),
                        center = center,
                    )
                    drawCircle(
                        color = mapAccent,
                        radius = 5.5.dp.toPx(),
                        center = center,
                    )
                }
            }
        }
        // Floating chip (mockup: "Updated every 5 min").
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .background(
                    BlackoutColors.Surface.copy(alpha = 0.92f),
                    RoundedCornerShape(50),
                )
                .border(1.dp, BlackoutColors.Border, RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Schedule,
                contentDescription = null,
                tint = BlackoutColors.TextMuted,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = "Updated every 5 min",
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextMuted,
            )
        }
    }
}

/** One "People sharing" row: avatar, name, "N min ago — lat, lon", freshness dot. */
@Composable
private fun PositionRow(position: SharedPosition, displayName: String) {
    val now = System.currentTimeMillis()
    val fresh = isFresh(position, now)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box {
            Avatar(initialsOf(displayName))
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(12.dp)
                    .background(
                        if (fresh) BlackoutColors.Success else BlackoutColors.TextDisabled,
                        CircleShape,
                    )
                    .border(2.dp, BlackoutColors.Surface, CircleShape),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Text,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (position.typed) {
                    // Security fix #4: legacy comma marker (no v2 version
                    // token) — the report was typed/pasted by hand.
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "typed",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = BlackoutColors.TextDisabled,
                        modifier = Modifier
                            .border(
                                1.dp,
                                BlackoutColors.Border,
                                androidx.compose.foundation.shape.CircleShape,
                            )
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                text = "${agoLabel(now - position.tsEpochSec * 1_000L)} — " +
                    String.format(Locale.US, "%.3f, %.3f", position.lat, position.lon),
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextMuted,
            )
        }
    }
}

/** A position is fresh while its report is less than 15 minutes old. */
private fun isFresh(position: SharedPosition, nowMs: Long): Boolean =
    nowMs - position.tsEpochSec * 1_000L < 15 * 60_000L

/** Live registry name first, then the name stored with the report. */
private fun displayNameFor(
    position: SharedPosition,
    registry: List<com.maalsi.blackout.p2p.PeerRegistry.Entry>,
): String =
    registry.firstOrNull { entry ->
        val pub = entry.x25519Pub
        pub != null && x25519Fingerprint(pub) == position.fingerprint
    }?.name
        ?: position.name
        ?: position.fingerprint.take(8).uppercase()