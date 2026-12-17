package com.maalsi.blackout.app.ui.sections

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backpack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.ProgressKeys
import com.maalsi.blackout.app.data.progressDataStore
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.domain.Phase
import com.maalsi.blackout.domain.Section
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SectionsScreen(navController: NavHostController) {
    val context = LocalContext.current
    // P3 point 5: the kit checklist now lives under the guide; the card below
    // mirrors the same DataStore progression as the kit screen.
    val kitChecked by context.progressDataStore.data
        .map { it[ProgressKeys.KIT_CHECKED] ?: emptySet() }
        .collectAsState(initial = emptySet())
    // Sections the user already opened (marked read by SectionReaderScreen).
    val readSections by context.progressDataStore.data
        .map { it[ProgressKeys.READ_SECTIONS] ?: emptySet() }
        .collectAsState(initial = emptySet())
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Guided path", fontWeight = FontWeight.Bold) },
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
                phaseGroup("Before — prepare", Phase.PREPARE, navController, readSections)
                phaseGroup("During — respond", Phase.RESPOND, navController, readSections)
                phaseGroup("After — recover", Phase.RECOVER, navController, readSections)

                // P3 point 5: entry point to the Emergency Kit checklist.
                KitEntryCard(
                    navController = navController,
                    checked = kitChecked.size,
                    total = ContentRepository.kitItems.size,
                )
                SpacerHeight(16.dp)
            }
        }
    }
}

@Composable
private fun phaseGroup(
    title: String,
    phase: Phase,
    navController: NavHostController,
    readSections: Set<String>,
) {
    SpacerHeight(8.dp)
    PhaseLabel(title)
    ContentRepository.sections.filter { it.phase == phase }.forEach { section ->
        SectionRow(navController, section, read = section.id.toString() in readSections)
    }
}

@Composable
private fun KitEntryCard(navController: NavHostController, checked: Int, total: Int) {
    MaalsiCard(
        modifier = Modifier.clickable { navController.navigate(Routes.KIT) },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.Backpack,
                contentDescription = null,
                tint = BlackoutColors.Primary,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(28.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Emergency kit",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                SpacerHeight(2.dp)
                Text(
                    text = "Your packed checklist — water, light, information.",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "$checked/$total",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = if (checked == total) BlackoutColors.Success else BlackoutColors.Primary,
            )
        }
    }
}

@Composable
private fun SectionRow(navController: NavHostController, section: Section, read: Boolean) {
    MaalsiCard(
        modifier = Modifier.clickable {
            navController.navigate(Routes.section(section.id))
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${section.id}",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = BlackoutColors.Primary,
                modifier = Modifier.padding(end = 12.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = section.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                SpacerHeight(2.dp)
                Text(
                    text = section.takeaway,
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
            if (read) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Read",
                    tint = BlackoutColors.Success,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}