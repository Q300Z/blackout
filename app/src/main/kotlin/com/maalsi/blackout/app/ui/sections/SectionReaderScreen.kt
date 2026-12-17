package com.maalsi.blackout.app.ui.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.markSectionRead
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.domain.CtaTarget
import com.maalsi.blackout.domain.SectionBlock

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SectionReaderScreen(navController: NavHostController, sectionId: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val section = ContentRepository.sections.firstOrNull { it.id == sectionId }
        ?: ContentRepository.sections.first()

    // Progression: opening a section counts as "read" (Home readiness card).
    LaunchedEffect(sectionId) {
        markSectionRead(context, scope, sectionId)
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("${section.id} · ${section.title}", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = BlackoutColors.Text,
                    navigationIconContentColor = BlackoutColors.Text,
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PhaseLabel(section.phase.name.lowercase().replaceFirstChar { it.uppercase() })

                var numberedIndex = 0
                section.blocks.forEach { block ->
                    when (block) {
                        is SectionBlock.Paragraph -> Text(
                            text = block.text,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        is SectionBlock.Bullet -> Text(
                            text = "•  ${block.text}",
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        is SectionBlock.Numbered -> {
                            numberedIndex += 1
                            Text(
                                text = "$numberedIndex.  ${block.text}",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }

                // Takeaway + sources
                MaalsiCard {
                    Row {
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = BlackoutColors.Success,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = section.takeaway,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
                Text(
                    text = section.sources,
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextMuted,
                )

                // CTA (one orange button)
                section.ctaLabel?.let { label ->
                    OrangeButton(
                        text = label,
                        onClick = {
                            when (section.ctaTarget) {
                                CtaTarget.KIT -> navController.navigate(Routes.KIT) {
                                    popUpTo(Routes.SECTIONS) { inclusive = false }
                                }
                                CtaTarget.EMERGENCY -> navController.navigate(Routes.EMERGENCY) {
                                    popUpTo(Routes.SECTIONS) { inclusive = false }
                                }
                                CtaTarget.QUIZ -> navController.navigate(Routes.QUIZ) {
                                    popUpTo(Routes.SECTIONS) { inclusive = false }
                                }
                                CtaTarget.NONE -> navController.popBackStack()
                            }
                        },
                    )
                }
                SpacerHeight(24.dp)
            }
        }
    }
}