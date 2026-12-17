package com.maalsi.blackout.app.ui.mesh

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.delay

/**
 * Compact offline Canvas map embedded inside [LocationBubble]. Deterministic
 * street grid + river offset derived from [lat]/[lon] so each fix has a
 * distinct local look without network tiles.
 */
@Composable
fun LocationMiniMap(
    lat: Double,
    lon: Double,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    val mapBg = BlackoutColors.MapBackground
    val mapStreet = BlackoutColors.MapStreet
    val mapRiver = BlackoutColors.MapRiver
    val accent = BlackoutColors.Accent
    val dotCore = BlackoutColors.OnPrimary

    Box(
        modifier = modifier
            .clip(shape)
            .background(mapBg)
            .border(1.dp, BlackoutColors.Border, shape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawStylizedGrid(
                lat = lat,
                lon = lon,
                streetBase = mapStreet,
                riverColor = mapRiver,
                zoom = 1f,
                pan = Offset.Zero,
            )
            val center = Offset(size.width / 2f, size.height / 2f)
            drawPinMarker(center = center, accent = accent, core = dotCore, scale = 0.85f)
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .size(26.dp)
                .background(BlackoutColors.Surface.copy(alpha = 0.88f), CircleShape)
                .border(1.dp, BlackoutColors.Border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.OpenInFull,
                contentDescription = "Open full map",
                tint = BlackoutColors.Text,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}

/**
 * Full-screen interactive offline map opened when tapping a [LocationBubble].
 * Supports pinch-zoom and drag pan, shows distance/bearing from the local
 * device when GPS is available, and lets the user copy coordinates.
 */
@Composable
fun LocationMapScreen(
    navController: NavHostController,
    lat: Double,
    lon: Double,
    label: String,
    sentAtMs: Long,
) {
    val context = LocalContext.current
    var myLocation by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            myLocation = MeshService.fetchCurrentLocation()
        }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    val title = label.ifBlank { "Shared location" }
    val timeText = if (sentAtMs > 0L) {
        "Shared at ${SimpleDateFormat("HH:mm", Locale.US).format(Date(sentAtMs))}"
    } else {
        "Offline coordinates"
    }
    val coordsFormatted = formatCoords(lat, lon)
    val distanceInfo = myLocation?.let { (myLat, myLon) ->
        formatDistanceAndBearing(myLat, myLon, lat, lon)
    } ?: "Offline coordinates (no internet needed)"

    val mapBg = BlackoutColors.MapBackground
    val mapStreet = BlackoutColors.MapStreet
    val mapRiver = BlackoutColors.MapRiver
    val accent = BlackoutColors.Accent
    val success = BlackoutColors.Success
    val dotCore = BlackoutColors.OnPrimary

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            P4aHeader(
                title = title,
                onBack = { navController.popBackStack() },
                subtitle = timeText,
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(mapBg)
                    .border(1.dp, BlackoutColors.Border, RoundedCornerShape(16.dp))
                    .pointerInput(Unit) {
                        detectTransformGestures { _, panDelta, zoomDelta, _ ->
                            zoom = (zoom * zoomDelta).coerceIn(0.6f, 4f)
                            pan += panDelta
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawStylizedGrid(
                        lat = lat,
                        lon = lon,
                        streetBase = mapStreet,
                        riverColor = mapRiver,
                        zoom = zoom,
                        pan = pan,
                    )

                    val targetCenter = Offset(size.width / 2f, size.height / 2f) + pan
                    val mine = myLocation
                    if (mine != null) {
                        val meters = haversineMeters(mine.first, mine.second, lat, lon)
                        if (meters > 5.0) {
                            // Project relative offset (100 m ≈ 40 dp * zoom, clamped inside canvas margin).
                            val dLat = (mine.first - lat) * 111_320.0
                            val dLon = (mine.second - lon) * 111_320.0 * cos(lat * PI / 180.0)
                            val pxPerMeter = (0.40.dp.toPx() * zoom).coerceAtLeast(0.05f)
                            val maxOffset = minOf(size.width, size.height) * 0.36f
                            val rawDx = (dLon * pxPerMeter).toFloat()
                            val rawDy = (-dLat * pxPerMeter).toFloat()
                            val len = sqrt(rawDx * rawDx + rawDy * rawDy).coerceAtLeast(1f)
                            val scale = if (len > maxOffset) maxOffset / len else 1f
                            val myPoint = Offset(
                                x = targetCenter.x + rawDx * scale,
                                y = targetCenter.y + rawDy * scale,
                            )
                            drawLine(
                                color = success.copy(alpha = 0.7f),
                                start = myPoint,
                                end = targetCenter,
                                strokeWidth = 2.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)),
                            )
                            drawCircle(
                                color = success.copy(alpha = 0.25f),
                                radius = 14.dp.toPx(),
                                center = myPoint,
                            )
                            drawCircle(
                                color = success,
                                radius = 6.dp.toPx(),
                                center = myPoint,
                            )
                            drawCircle(
                                color = dotCore,
                                radius = 2.2.dp.toPx(),
                                center = myPoint,
                            )
                        }
                    }

                    drawPinMarker(center = targetCenter, accent = accent, core = dotCore, scale = 1.1f)
                }

                // Compass + scale badge
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .background(BlackoutColors.Surface.copy(alpha = 0.9f), RoundedCornerShape(10.dp))
                        .border(1.dp, BlackoutColors.Border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "N ↑",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Primary,
                    )
                    Text(
                        text = scaleLabel(zoom),
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }

                // Recenter button
                IconButton(
                    onClick = {
                        zoom = 1f
                        pan = Offset.Zero
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .size(44.dp)
                        .background(BlackoutColors.Surface.copy(alpha = 0.92f), CircleShape)
                        .border(1.dp, BlackoutColors.Border, CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MyLocation,
                        contentDescription = "Recenter map",
                        tint = BlackoutColors.Text,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            MaalsiCard(withBorder = true) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Place,
                            contentDescription = null,
                            tint = BlackoutColors.Accent,
                            modifier = Modifier.size(24.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = coordsFormatted,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = BlackoutColors.Text,
                            )
                            Text(
                                text = distanceInfo,
                                style = MaterialTheme.typography.bodySmall,
                                color = BlackoutColors.TextMuted,
                            )
                        }
                    }

                    OrangeButton(
                        text = if (copied) "Copied ✓" else "Copy coordinates",
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Location", "$lat, $lon"))
                            copied = true
                        },
                        icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawStylizedGrid(
    lat: Double,
    lon: Double,
    streetBase: Color,
    riverColor: Color,
    zoom: Float,
    pan: Offset,
) {
    val w = size.width
    val h = size.height
    val streetColor = streetBase.copy(alpha = 0.45f)
    val spacing = (minOf(w, h) / 3.5f) * zoom
    val seedX = ((abs(lon) * 10_000) % 1.0).toFloat() * spacing
    val seedY = ((abs(lat) * 10_000) % 1.0).toFloat() * spacing
    val shiftX = ((pan.x + seedX) % spacing + spacing) % spacing
    val shiftY = ((pan.y + seedY) % spacing + spacing) % spacing

    rotate(-14f, center) {
        var i = -4
        while (i <= 10) {
            val x = i * spacing + shiftX
            drawLine(
                color = streetColor,
                start = Offset(x, -h),
                end = Offset(x, 2f * h),
                strokeWidth = (2.5.dp.toPx() * zoom).coerceIn(1.5f, 8f),
            )
            i++
        }
    }
    rotate(66f, center) {
        var i = -4
        while (i <= 10) {
            val y = i * spacing + shiftY
            drawLine(
                color = streetColor,
                start = Offset(-w, y),
                end = Offset(2f * w, y),
                strokeWidth = (2.5.dp.toPx() * zoom).coerceIn(1.5f, 8f),
            )
            i++
        }
    }

    val riverOffset = (((abs(lat + lon) * 1_000) % 1.0).toFloat() - 0.5f) * h * 0.25f + pan.y * 0.4f
    val river = Path().apply {
        moveTo(-20f, h * 0.78f + riverOffset)
        cubicTo(
            w * 0.3f,
            h * 0.62f + riverOffset,
            w * 0.6f,
            h * 0.92f + riverOffset,
            w + 20f,
            h * 0.70f + riverOffset,
        )
    }
    drawPath(
        path = river,
        color = riverColor,
        style = Stroke((12.dp.toPx() * zoom).coerceIn(8f, 28f), cap = StrokeCap.Round),
    )
}

private fun DrawScope.drawPinMarker(
    center: Offset,
    accent: Color,
    core: Color,
    scale: Float,
) {
    drawCircle(
        color = accent.copy(alpha = 0.28f),
        radius = 18.dp.toPx() * scale,
        center = center,
    )
    drawCircle(
        color = accent,
        radius = 8.dp.toPx() * scale,
        center = center,
    )
    drawCircle(
        color = core,
        radius = 2.8.dp.toPx() * scale,
        center = center,
    )
}

private fun scaleLabel(zoom: Float): String = when {
    zoom >= 2.5f -> "~50 m"
    zoom >= 1.5f -> "~100 m"
    zoom >= 0.9f -> "~250 m"
    else -> "~500 m"
}

private fun formatCoords(lat: Double, lon: Double): String {
    val ns = if (lat >= 0) "N" else "S"
    val ew = if (lon >= 0) "E" else "W"
    return String.format(Locale.US, "%.5f° %s, %.5f° %s", abs(lat), ns, abs(lon), ew)
}

private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val dLat = (lat2 - lat1) * PI / 180.0
    val dLon = (lon2 - lon1) * PI / 180.0
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(lat1 * PI / 180.0) * cos(lat2 * PI / 180.0) * sin(dLon / 2) * sin(dLon / 2)
    return 2.0 * r * atan2(sqrt(a), sqrt(1.0 - a))
}

private fun formatDistanceAndBearing(myLat: Double, myLon: Double, lat: Double, lon: Double): String {
    val meters = haversineMeters(myLat, myLon, lat, lon)
    if (meters < 10.0) return "< 10 m from you"
    val dLon = (lon - myLon) * PI / 180.0
    val y = sin(dLon) * cos(lat * PI / 180.0)
    val x = cos(myLat * PI / 180.0) * sin(lat * PI / 180.0) -
        sin(myLat * PI / 180.0) * cos(lat * PI / 180.0) * cos(dLon)
    val deg = ((atan2(y, x) * 180.0 / PI) + 360.0) % 360.0
    val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val dir = dirs[((deg + 22.5) / 45.0).toInt() % 8]
    val dist = if (meters < 1000.0) "${meters.roundToInt()} m" else String.format(Locale.US, "%.1f km", meters / 1000.0)
    return "$dist · $dir from you"
}
