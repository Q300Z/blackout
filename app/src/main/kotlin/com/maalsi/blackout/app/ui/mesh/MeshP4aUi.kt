package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.maalsi.blackout.app.theme.BlackoutColors

/** Shared chrome for the five P4a mesh screens (docs/P4A-PLAN.md §9 mockups). */

@Composable
fun P4aHeader(
    title: String,
    onBack: () -> Unit,
    subtitle: String? = null,
    /** Optional trailing action (e.g. "New conversation" on Messages). */
    trailing: (@Composable () -> Unit)? = null,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = BlackoutColors.Text,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = BlackoutColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (trailing != null) trailing()
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextMuted,
                modifier = Modifier.padding(start = 48.dp),
            )
        }
    }
}

/** Selectable pill chip (categories, severity, duration…). */
@Composable
fun P4aChip(selected: Boolean, onClick: () -> Unit, label: String) {
    Row(
        modifier = Modifier
            .border(
                width = 1.dp,
                color = if (selected) BlackoutColors.PrimaryActive else BlackoutColors.Border,
                shape = RoundedCornerShape(50),
            )
            .background(
                color = if (selected) BlackoutColors.PrimaryActive else Color.Transparent,
                shape = RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) BlackoutColors.OnPrimary else BlackoutColors.TextMuted,
        )
    }
}

/** Flowing chip grid: chips wrap onto new lines instead of being squeezed. */
@Composable
fun ChipRow(chips: List<Pair<Boolean, () -> Unit>>, labels: List<String>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            P4aChip(selected = chips[index].first, onClick = chips[index].second, label = label)
        }
    }
}

/** Severity → (label, colour): 0 Advisory, 1 Warning, 2 Critical. */
@Composable
fun severityMeta(severity: Int): Pair<String, Color> = when (severity) {
    2 -> "Critical" to BlackoutColors.Danger
    1 -> "Warning" to BlackoutColors.Accent
    else -> "Advisory" to BlackoutColors.Primary
}

/** Category u8 → display label (composer chips + history rows). */
fun categoryLabel(category: Int): String = when (category) {
    1 -> "Grid outage"
    2 -> "Shelter"
    3 -> "All clear"
    4 -> "Severe weather"
    5 -> "Water supply"
    else -> "Alert"
}

/** Optional duration (minutes) → "≈ 2 h" / "not specified". */
fun durationLabel(durationMin: Int?): String {
    val minutes = durationMin ?: return "duration not specified"
    return when {
        minutes < 60 -> "≈ $minutes min"
        minutes % 60 == 0 -> "≈ ${minutes / 60} h"
        else -> "≈ ${minutes / 60} h ${minutes % 60}"
    }
}

/** "just now" / "12 s ago" / "5 min ago" / "2 h ago". */
fun agoLabel(deltaMillis: Long): String {
    val seconds = deltaMillis / 1000
    return when {
        seconds < 2 -> "just now"
        seconds < 60 -> "${seconds}s ago"
        seconds < 3600 -> "${seconds / 60} min ago"
        else -> "${seconds / 3600} h ago"
    }
}

/** Small status dot + label (registry rows, transmission states). */
@Composable
fun StatusDot(color: Color, label: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text = "●", color = color, style = MaterialTheme.typography.labelSmall)
        Text(
            text = " $label",
            color = BlackoutColors.TextMuted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** Truncated BLE address hint: "…3C71" style tail (RPA-unsafe, display only). */
fun addressHint(deviceId: String): String =
    if (deviceId.length <= 6) deviceId else "…${deviceId.takeLast(6)}"