package com.maalsi.blackout.app.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.ProgressKeys
import com.maalsi.blackout.app.data.progressDataStore
import com.maalsi.blackout.app.data.setKitItem
import kotlinx.coroutines.flow.map
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.domain.KitGroup
import com.maalsi.blackout.domain.KitItem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KitScreen(navController: NavHostController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val checkedIds by context.progressDataStore.data
        .map { it[ProgressKeys.KIT_CHECKED] ?: emptySet() }
        .collectAsState(initial = emptySet())

    val items = com.maalsi.blackout.data.ContentRepository.kitItems
    val doneCount = items.count { it.id in checkedIds }
    val total = items.size

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Emergency kit  $doneCount/$total",
                        fontWeight = FontWeight.Bold,
                    )
                },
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
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LinearProgressIndicator(
                    progress = { if (total == 0) 0f else doneCount.toFloat() / total },
                    modifier = Modifier.fillMaxWidth().height(6.dp).padding(bottom = 8.dp),
                    color = BlackoutColors.Primary,
                    trackColor = BlackoutColors.Border,
                    strokeCap = StrokeCap.Round,
                )

                KitGroup.entries.forEach { group ->
                    val groupItems = items.filter { it.group == group }
                    if (groupItems.isEmpty()) return@forEach
                    SpacerHeight(8.dp)
                    PhaseLabel(group.title)
                    groupItems.forEach { item ->
                        KitRow(
                            item = item,
                            checked = item.id in checkedIds,
                            onCheckedChange = { checked ->
                                setKitItem(context, scope, item.id, checked)
                            },
                        )
                    }
                }

                SpacerHeight(8.dp)
                MaalsiCard {
                    Text(
                        text = "Refresh your kit every 6 months: check dates, charge power " +
                            "banks, replace batteries.",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
                SpacerHeight(8.dp)
                OrangeButton(
                    text = "Test your reflexes →",
                    onClick = { navController.navigate(Routes.QUIZ) },
                )
                SpacerHeight(24.dp)
            }
        }
    }
}

@Composable
private fun KitRow(item: KitItem, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    MaalsiCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            androidx.compose.material3.Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = androidx.compose.material3.CheckboxDefaults.colors(
                    checkedColor = BlackoutColors.Success,
                    uncheckedColor = BlackoutColors.TextDisabled,
                    checkmarkColor = BlackoutColors.Text,
                ),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (checked) BlackoutColors.Text else BlackoutColors.Text,
                )
                Text(
                    text = item.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
        }
    }
}