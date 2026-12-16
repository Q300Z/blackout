package com.maalsi.blackout.app.ui.sections

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.domain.Phase
import com.maalsi.blackout.domain.Section

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SectionsScreen(navController: NavHostController) {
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
                phaseGroup("Before — prepare", Phase.PREPARE, navController)
                phaseGroup("During — respond", Phase.RESPOND, navController)
                phaseGroup("After — recover", Phase.RECOVER, navController)
                SpacerHeight(16.dp)
            }
        }
    }
}

@Composable
private fun phaseGroup(title: String, phase: Phase, navController: NavHostController) {
    SpacerHeight(8.dp)
    PhaseLabel(title)
    ContentRepository.sections.filter { it.phase == phase }.forEach { section ->
        SectionRow(navController, section)
    }
}

@Composable
private fun SectionRow(navController: NavHostController, section: Section) {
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
        }
    }
}