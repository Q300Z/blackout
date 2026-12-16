package com.maalsi.blackout.app.ui.shelters

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.domain.Shelter
import com.maalsi.blackout.domain.ShelterStatus
import kotlin.math.roundToInt

/**
 * S6 — Shelters. P3 point 4: a lightweight Canvas demo map (fake coordinates,
 * consistent with OQ-2) sits above the list; tapping a dot scrolls to — and
 * highlights — the matching shelter card, and tapping a card selects its dot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheltersScreen(navController: NavHostController) {
    val scrollState = rememberScrollState()
    var selectedId by remember { mutableStateOf<Int?>(null) }
    // Content-space Y offset of every shelter card, for scroll-to-selected.
    val cardOffsets = remember { mutableStateMapOf<Int, Int>() }
    val shelters = ContentRepository.shelters

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Nearby shelters", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = BlackoutColors.Text,
                ),
            )
        },
    ) { innerPadding ->
        ScreenBackground {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Demo-data disclaimer, per product decision: fictional data in P1.
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BlackoutColors.SurfaceRaised,
                    border = BorderStroke(1.dp, BlackoutColors.Border),
                ) {
                    Text(
                        text = "Demo data — these shelters are fictional. Real geolocated " +
                            "shelters arrive in a later release.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BlackoutColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }

                ShelterMap(
                    shelters = shelters,
                    selectedId = selectedId,
                    onSelect = { selectedId = it },
                )

                Text(
                    text = "Tap a marker to jump to the shelter.",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextDisabled,
                )

                shelters.forEach { shelter ->
                    ShelterCard(
                        shelter = shelter,
                        selected = shelter.id == selectedId,
                        onClick = { selectedId = shelter.id },
                        onPosition = { offset -> cardOffsets[shelter.id] = offset },
                    )
                }

                Text(
                    text = "Sorted by distance. In a real outage, follow official shelter " +
                        "announcements before moving.",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextDisabled,
                )
                SpacerHeight(24.dp)
            }
        }
    }

    // Scroll the list to the card of the shelter tapped on the map.
    LaunchedEffect(selectedId) {
        val offset = selectedId?.let { cardOffsets[it] } ?: return@LaunchedEffect
        scrollState.animateScrollTo((offset - 16).coerceAtLeast(0))
    }
}

/**
 * Stylized offline demo map: padded lat/lng projection, rotated street grid,
 * a river band, and one dot per shelter. No tiles, no network — pure Canvas.
 */
@Composable
private fun ShelterMap(
    shelters: List<Shelter>,
    selectedId: Int?,
    onSelect: (Int) -> Unit,
) {
    val lats = shelters.map { it.lat }
    val lngs = shelters.map { it.lng }
    // Pad the bounds so edge dots never clip; guard against a degenerate span.
    val latPad = maxOf((lats.maxOrNull()!! - lats.minOrNull()!!) * 0.3, 0.004)
    val lngPad = maxOf((lngs.maxOrNull()!! - lngs.minOrNull()!!) * 0.3, 0.004)
    val minLat = lats.minOrNull()!! - latPad
    val maxLat = lats.maxOrNull()!! + latPad
    val minLng = lngs.minOrNull()!! - lngPad
    val maxLng = lngs.maxOrNull()!! + lngPad
    val latSpan = maxLat - minLat
    val lngSpan = maxLng - minLng

    fun project(shelter: Shelter, w: Float, h: Float): Offset = Offset(
        x = ((shelter.lng - minLng) / lngSpan * w).toFloat(),
        // North up: latitude grows upwards on screen.
        y = (h - ((shelter.lat - minLat) / latSpan * h)).toFloat(),
    )

    // Palette values captured in composition: the DrawScope lambda below is
    // not a composable context, so BlackoutColors getters cannot run inside.
    val mapBackground = BlackoutColors.MapBackground
    val streetBase = BlackoutColors.MapStreet
    val riverColor = BlackoutColors.MapRiver
    val accentColor = BlackoutColors.Accent
    val dotOpen = BlackoutColors.Success
    val dotLater = BlackoutColors.Primary
    val dotClosed = BlackoutColors.TextDisabled

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1.45f)
            .clip(RoundedCornerShape(16.dp))
            .background(mapBackground)
            .pointerInput(shelters) {
                detectTapGestures { tap ->
                    // Nearest dot within a comfortable finger radius wins.
                    val threshold = 40.dp.toPx()
                    var bestId: Int? = null
                    var bestDistance = threshold
                    shelters.forEach { shelter ->
                        val distance =
                            (project(shelter, size.width.toFloat(), size.height.toFloat()) - tap)
                                .getDistance()
                        if (distance <= bestDistance) {
                            bestDistance = distance
                            bestId = shelter.id
                        }
                    }
                    bestId?.let(onSelect)
                }
            },
    ) {
        val w = size.width
        val h = size.height

        // Rotated street grid (two families, low alpha — background texture).
        val streetColor = streetBase.copy(alpha = 0.45f)
        val spacing = w / 4f
        rotate(-16f, center) {
            for (i in -3..7) {
                val x = i * spacing
                drawLine(
                    color = streetColor,
                    start = Offset(x, -h),
                    end = Offset(x, 2f * h),
                    strokeWidth = 4.dp.toPx(),
                )
            }
        }
        rotate(64f, center) {
            for (i in -3..7) {
                val y = i * spacing
                drawLine(
                    color = streetColor,
                    start = Offset(-w, y),
                    end = Offset(2f * w, y),
                    strokeWidth = 4.dp.toPx(),
                )
            }
        }

        // The river band, bottom third of the map.
        val river = Path().apply {
            moveTo(-20f, h * 0.78f)
            cubicTo(w * 0.3f, h * 0.64f, w * 0.55f, h * 0.94f, w + 20f, h * 0.70f)
        }
        drawPath(
            path = river,
            color = riverColor,
            style = Stroke(16.dp.toPx(), cap = StrokeCap.Round),
        )

        // Shelter dots: unselected first, selected last so it stays on top.
        val dotRadius = 7.dp.toPx()
        val ringWidth = 2.5.dp.toPx()
        val ringColor = Color.White.copy(alpha = 0.85f)
        val ordered = shelters.filter { it.id != selectedId } +
            shelters.filter { it.id == selectedId }
        ordered.forEach { shelter ->
            val center2 = project(shelter, w, h)
            val isSelected = shelter.id == selectedId
            if (isSelected) {
                drawCircle(
                    color = accentColor.copy(alpha = 0.3f),
                    radius = dotRadius + 10.dp.toPx(),
                    center = center2,
                )
            }
            drawCircle(
                color = ringColor,
                radius = dotRadius + ringWidth + (if (isSelected) 2.dp.toPx() else 0f),
                center = center2,
            )
            val fill = when (shelter.status) {
                ShelterStatus.OPEN -> dotOpen
                ShelterStatus.OPENING_LATER -> dotLater
                ShelterStatus.CLOSED -> dotClosed
            }
            drawCircle(
                color = fill,
                radius = dotRadius + (if (isSelected) 2.dp.toPx() else 0f),
                center = center2,
            )
        }
    }
}

@Composable
private fun ShelterCard(
    shelter: Shelter,
    selected: Boolean,
    onClick: () -> Unit,
    onPosition: (Int) -> Unit,
) {
    Surface(
        modifier = Modifier
            .onGloballyPositioned { onPosition(it.positionInParent().y.roundToInt()) }
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = Color.Transparent,
        border = if (selected) BorderStroke(2.dp, BlackoutColors.Accent) else null,
    ) {
        MaalsiCard {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = shelter.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    SpacerHeight(2.dp)
                    Text(
                        text = shelter.address,
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                    )
                    SpacerHeight(6.dp)
                    Text(
                        text = shelter.amenities.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                    )
                    SpacerHeight(6.dp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusChip(shelter.status)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Capacity ${shelter.capacity}",
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextMuted,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = formatDistance(shelter.distanceMeters),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Primary,
                )
            }
        }
    }
}

@Composable
private fun StatusChip(status: ShelterStatus) {
    val (label, color) = when (status) {
        ShelterStatus.OPEN -> "Open" to BlackoutColors.Success
        ShelterStatus.OPENING_LATER -> "Opens later" to BlackoutColors.Primary
        ShelterStatus.CLOSED -> "Closed" to BlackoutColors.TextDisabled
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = Color.Transparent,
        border = BorderStroke(1.dp, color),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

private fun formatDistance(meters: Int): String =
    if (meters < 1000) "$meters m" else String.format("%.1f km", meters / 1000.0)