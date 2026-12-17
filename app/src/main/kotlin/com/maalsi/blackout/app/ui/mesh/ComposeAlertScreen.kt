package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cabin
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cyclone
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.AlertPreset
import com.maalsi.blackout.app.data.AlertPresetsStore
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.app.mesh.MeshIdentity
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.AdminOnlyPanel
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.app.ui.common.SpacerWidth
import com.maalsi.blackout.data.AlertHistoryRecord
import kotlinx.coroutines.launch

private const val MAX_TEXT = 200
private const val TTL_SEC = 6 * 3600 // 6 h, per RFC (outage / normalization)

private val CATEGORIES = listOf(
    1 to "Grid outage",
    4 to "Severe weather",
    5 to "Water supply",
    3 to "All clear",
)

private val SEVERITIES = listOf(0 to "Advisory", 1 to "Warning", 2 to "Critical")

private val DURATIONS = listOf(
    null to "No limit",
    30 to "30 min",
    120 to "2 h",
    360 to "6 h",
    720 to "12 h",
)

/** Composer mode: free-form form vs. one-tap saved presets. */
private enum class AlertMode { CUSTOM, PRESET }

/**
 * P4a — admin alert composer, aligned on the validated mockup
 * (.stitch/screens/st_alert_presets.html): a 2-button segmented selector
 * ("Custom alert" / "Preset alert") above the form; custom mode keeps the
 * classic chips form (category, severity, duration, message ≤ 200 chars);
 * preset mode lists the saved presets (four virtual defaults + user ones)
 * and tapping one fills the model. The live preview is shown in both modes.
 * Bottom bar: orange "Queue broadcast" (sends the current model, in either
 * mode) + outline "Save as preset" (custom mode only — only custom states
 * are saveable). When an alert is already active, the composer revises it
 * (same alertId, revision + 1) and offers "Resolve alert".
 *
 * Layout: scrollable content on top (weight 1f), action bar anchored to the
 * bottom of the screen.
 */
@Composable
fun ComposeAlertScreen(navController: NavHostController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var mode by remember { mutableStateOf(AlertMode.CUSTOM) }
    var text by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(1) }
    var severity by remember { mutableStateOf(1) }
    var durationMin by remember { mutableStateOf<Int?>(null) }
    var reviseOf by remember { mutableStateOf<AlertHistoryRecord?>(null) }
    var senderName by remember { mutableStateOf("") }
    var selectedPresetId by remember { mutableStateOf<String?>(null) }
    var saveDialogOpen by remember { mutableStateOf(false) }
    var presetNameDraft by remember { mutableStateOf("") }

    val presets by AlertPresetsStore.presetsFlow(context)
        .collectAsState(initial = AlertPresetsStore.DEFAULT_PRESETS)

    // Real gate: the route is reachable from any back stack / deep link, so
    // the composer itself refuses to run for non-admins (the "(admin)" ToolRow
    // on MeshScreen and the Settings entry are cosmetic on top of this).
    val isAdmin by MeshIdentity.adminFlow(context).collectAsState(initial = false)

    LaunchedEffect(Unit) {
        val store = AppStores.alertStore(context)
        reviseOf = store.history().firstOrNull { it.status == AlertHistoryRecord.STATUS_ACTIVE }
        senderName = MeshIdentity.ensureName(context)
    }

    val (severityLabel, severityColor) = severityMeta(severity)

    /** Preset tap: fill the composer model with the preset's values. */
    fun applyPreset(preset: AlertPreset) {
        selectedPresetId = preset.id
        text = preset.message
        category = preset.category
        severity = preset.severity
        durationMin = preset.durationMin
    }

    fun queueBroadcast() {
        scope.launch {
            MeshService.composeAlert(
                text = text.trim().ifBlank { null },
                durationMin = durationMin,
                ttlSec = TTL_SEC,
                severity = severity,
                category = category,
                reviseOf = reviseOf,
            )
            navController.popBackStack()
        }
    }

    ScreenBackground {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                P4aHeader(
                    title = "Create alert",
                    onBack = { navController.popBackStack() },
                    subtitle = reviseOf?.let {
                        "Editing active alert · revision ${it.revision + 1}"
                    } ?: "Broadcast to everyone on the mesh",
                )

                if (!isAdmin) {
                    // Hard gate (security fix #2): no composer, no broadcast,
                    // no action bar — discreet panel + way home, whatever the
                    // route history was.
                    AdminOnlyPanel(navController)
                    return@ScreenBackground
                }

                if (reviseOf != null) {
                    TextButton(onClick = {
                        MeshService.resolveAlert(reviseOf!!.alertId)
                        navController.popBackStack()
                    }) {
                        Text(
                            text = "✓ Resolve alert",
                            color = BlackoutColors.Success,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                // ---- segmented mode selector (mockup §1) ----
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ModeTab(
                        modifier = Modifier.weight(1f),
                        selected = mode == AlertMode.CUSTOM,
                        icon = Icons.Filled.Tune,
                        label = "Custom alert",
                        onClick = { mode = AlertMode.CUSTOM },
                    )
                    ModeTab(
                        modifier = Modifier.weight(1f),
                        selected = mode == AlertMode.PRESET,
                        icon = Icons.Filled.Bookmark,
                        label = "Preset alert",
                        onClick = { mode = AlertMode.PRESET },
                    )
                }

                if (mode == AlertMode.CUSTOM) {
                    // ---- message ----
                    MaalsiCard {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it.take(MAX_TEXT) },
                            label = { Text("Alert message") },
                            // Counter right-aligned under the field (defect fix).
                            supportingText = {
                                Text(
                                    text = "${text.length}/$MAX_TEXT",
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.End,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // ---- category ----
                    MaalsiCard {
                        Text(
                            text = "Category",
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextDisabled,
                        )
                        SpacerHeight(8.dp)
                        ChipRow(
                            chips = CATEGORIES.map { (value, _) ->
                                (category == value) to { category = value }
                            },
                            labels = CATEGORIES.map { it.second },
                        )
                    }

                    // ---- severity ----
                    MaalsiCard {
                        Text(
                            text = "Severity",
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextDisabled,
                        )
                        SpacerHeight(8.dp)
                        ChipRow(
                            chips = SEVERITIES.map { (value, _) ->
                                (severity == value) to { severity = value }
                            },
                            labels = SEVERITIES.map { it.second },
                        )
                    }

                    // ---- duration ----
                    MaalsiCard {
                        Text(
                            text = "Expected duration (optional)",
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextDisabled,
                        )
                        SpacerHeight(8.dp)
                        ChipRow(
                            chips = DURATIONS.map { (value, _) ->
                                (durationMin == value) to { durationMin = value }
                            },
                            labels = DURATIONS.map { it.second },
                        )
                    }
                } else {
                    // ---- preset list (defaults + user-saved) ----
                    presets.forEach { preset ->
                        PresetCard(
                            preset = preset,
                            selected = preset.id == selectedPresetId,
                            onClick = { applyPreset(preset) },
                            onDelete = if (preset.isDefault) null else ({
                                scope.launch { AlertPresetsStore.delete(context, preset.id) }
                                if (selectedPresetId == preset.id) selectedPresetId = null
                            }),
                        )
                    }
                }

                // ---- device preview (both modes) ----
                MaalsiCard(withBorder = false) {
                    Text(
                        text = "Device preview",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextDisabled,
                    )
                    SpacerHeight(10.dp)
                    // Category line (icon + label), then the signature tokens.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = categoryIcon(category),
                            contentDescription = null,
                            tint = categoryTint(category),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = categoryLabel(category),
                            style = MaterialTheme.typography.labelMedium,
                            color = BlackoutColors.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    SpacerHeight(8.dp)
                    // Signature line: each token on one line, duration truncates.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "✓ signed MAALSI",
                            style = MaterialTheme.typography.labelMedium,
                            color = BlackoutColors.Success,
                            maxLines = 1,
                        )
                        Text(
                            text = severityLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = severityColor,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        Text(
                            text = durationLabel(durationMin),
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    SpacerHeight(12.dp)
                    // Live message preview (shorter placeholder, capped height).
                    Text(
                        text = text.ifBlank { "Start typing to preview…" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (text.isBlank()) BlackoutColors.TextDisabled else BlackoutColors.Text,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SpacerHeight(12.dp)
                    HorizontalDivider(color = BlackoutColors.Border, thickness = 1.dp)
                    SpacerHeight(8.dp)
                    // Discrete sender line (defect fix: was a glued "Sender …").
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Person,
                            contentDescription = null,
                            tint = BlackoutColors.TextMuted,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "From: ${senderName.ifBlank { "unknown" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = BlackoutColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // ---- action bar anchored to the bottom of the screen ----
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OrangeButton(
                        text = "Queue broadcast",
                        icon = Icons.Filled.Campaign,
                        enabled = true,
                        onClick = { queueBroadcast() },
                        modifier = Modifier.weight(1f),
                    )
                    if (mode == AlertMode.CUSTOM) {
                        // Save is custom-only: presets are reused, not re-saved.
                        OutlinedButton(
                            onClick = {
                                presetNameDraft = ""
                                saveDialogOpen = true
                            },
                            enabled = true,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BlackoutColors.Border),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = BlackoutColors.Text,
                            ),
                            modifier = Modifier.height(52.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BookmarkAdd,
                                contentDescription = null,
                                tint = BlackoutColors.TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                            SpacerWidth(8.dp)
                            Text(
                                text = "Save as preset",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (mode == AlertMode.CUSTOM) {
                    Text(
                        text = "Saves this custom alert so it can be reused later",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    // ---- "Save as preset" dialog (custom mode only) ----
    if (saveDialogOpen) {
        AlertDialog(
            onDismissRequest = { saveDialogOpen = false },
            title = { Text("Save as preset") },
            text = {
                OutlinedTextField(
                    value = presetNameDraft,
                    onValueChange = { presetNameDraft = it.take(AlertPresetsStore.MAX_NAME) },
                    label = { Text("Preset name") },
                    singleLine = true,
                    supportingText = {
                        Text(
                            text = "${presetNameDraft.length}/${AlertPresetsStore.MAX_NAME}",
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.End,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = presetNameDraft.isNotBlank(),
                    onClick = {
                        scope.launch {
                            AlertPresetsStore.upsert(
                                context,
                                AlertPreset(
                                    id = AlertPresetsStore.newId(),
                                    name = presetNameDraft.trim(),
                                    category = category,
                                    severity = severity,
                                    durationMin = durationMin,
                                    message = text.trim().take(AlertPresetsStore.MAX_MESSAGE),
                                ),
                            )
                        }
                        saveDialogOpen = false
                    },
                ) {
                    Text("Save", color = BlackoutColors.Primary, fontWeight = FontWeight.Medium)
                }
            },
            dismissButton = {
                TextButton(onClick = { saveDialogOpen = false }) {
                    Text("Cancel", color = BlackoutColors.TextMuted)
                }
            },
        )
    }
}

/** Segmented selector button (mockup §1): tinted + orange border when on. */
@Composable
private fun ModeTab(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .border(
                width = 1.dp,
                color = if (selected) BlackoutColors.Primary else BlackoutColors.Border,
                shape = RoundedCornerShape(12.dp),
            )
            .background(
                color = if (selected) {
                    BlackoutColors.Primary.copy(alpha = 0.12f)
                } else {
                    BlackoutColors.Surface
                },
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(
                    color = if (selected) {
                        BlackoutColors.Primary.copy(alpha = 0.2f)
                    } else {
                        BlackoutColors.SurfaceRaised
                    },
                    shape = RoundedCornerShape(8.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) BlackoutColors.Primary else BlackoutColors.TextMuted,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) BlackoutColors.Text else BlackoutColors.TextMuted,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * One preset row (mockup preset list): category icon, bold name, severity +
 * duration chips, one-line muted message. Tap selects/fills the composer;
 * user presets also expose a discreet delete. Defaults are not deletable.
 */
@Composable
private fun PresetCard(
    preset: AlertPreset,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = BlackoutColors.Surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) BlackoutColors.Primary else BlackoutColors.Border,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            color = BlackoutColors.Primary.copy(alpha = 0.15f),
                            shape = RoundedCornerShape(10.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = categoryIcon(preset.category),
                        contentDescription = null,
                        tint = BlackoutColors.Primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    text = preset.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = BlackoutColors.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Delete preset",
                            tint = BlackoutColors.TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            SpacerHeight(10.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val (label, color) = severityMeta(preset.severity)
                MetaChip(label = label, color = color)
                MetaChip(
                    label = preset.durationMin?.let { durationLabel(it) } ?: "No limit",
                    color = BlackoutColors.TextMuted,
                )
            }
            SpacerHeight(8.dp)
            Text(
                text = preset.message,
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Small tinted pill (severity / duration chips on a preset card). */
@Composable
private fun MetaChip(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
        )
    }
}

/** Category u8 → icon (mirrors AlertsCenterScreen's private mapping). */
private fun categoryIcon(category: Int): ImageVector = when (category) {
    1 -> Icons.Filled.Bolt
    2 -> Icons.Filled.Cabin
    3 -> Icons.Filled.CheckCircle
    4 -> Icons.Filled.Cyclone
    5 -> Icons.Filled.WaterDrop
    else -> Icons.Filled.Campaign
}

/** Category u8 → tint (mirrors AlertsCenterScreen's private mapping). */
@Composable
private fun categoryTint(category: Int): Color = when (category) {
    2, 3 -> BlackoutColors.Success
    5 -> BlackoutColors.TextMuted
    else -> BlackoutColors.Primary
}