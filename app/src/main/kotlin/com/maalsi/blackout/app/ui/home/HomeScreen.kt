package com.maalsi.blackout.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.ProgressKeys
import com.maalsi.blackout.app.data.progressDataStore
import com.maalsi.blackout.app.navigation.Routes
import kotlinx.coroutines.flow.map
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.data.ContentRepository

@Composable
fun HomeScreen(navController: NavHostController) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val kitChecked by context.progressDataStore.data
        .map { it[ProgressKeys.KIT_CHECKED] ?: emptySet() }
        .collectAsState(initial = emptySet())
    val kitCount = kitChecked.size
    val kitTotal = ContentRepository.kitItems.size

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // P3 point 3: edge-to-edge — keep the header clear of the
                // status bar / display cutout.
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "⚡",
                    style = MaterialTheme.typography.displaySmall,
                )
                SpacerHeight(8.dp)
                Column {
                    Text(
                        text = "Blackout!",
                        style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                    )
                    Text(
                        text = "MAALSI Corp · Inform. Anticipate. Withstand.",
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }

            // "You come first" reassurance banner
            MaalsiCard(withBorder = false) {
                Text(
                    text = "You come first.",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = BlackoutColors.Primary,
                )
                SpacerHeight(4.dp)
                Text(
                    text = ContentRepository.homeHeadline,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            // Primary CTA: emergency card (one tap from home, works offline)
            OrangeButton(
                text = "Emergency card — 112 · contacts · gestures",
                onClick = { navController.navigate(Routes.EMERGENCY) },
            )

            // Guided path card
            MaalsiCard(modifier = Modifier.clickable {
                navController.navigate(Routes.SECTIONS)
            }) {
                PhaseLabel("Prepare — Respond — Recover")
                SpacerHeight(6.dp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Guided path",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    )
                    Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null)
                }
                SpacerHeight(4.dp)
                Text(
                    text = "7 sections, from context to reassurance. Everything stays on your phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BlackoutColors.TextMuted,
                )
            }

            // Kit progress card
            MaalsiCard(modifier = Modifier.clickable {
                navController.navigate(Routes.KIT)
            }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "My emergency kit",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    )
                    Text(
                        text = "$kitCount/$kitTotal",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (kitCount == kitTotal) BlackoutColors.Success else BlackoutColors.Primary,
                    )
                }
                SpacerHeight(8.dp)
                LinearProgressIndicator(
                    progress = { if (kitTotal == 0) 0f else kitCount.toFloat() / kitTotal },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = BlackoutColors.Primary,
                    trackColor = BlackoutColors.Border,
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                SpacerHeight(6.dp)
                Text(
                    text = "Water, light, information — three boxes cover 90 % of it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }

            // Shelters + quiz shortcuts
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MaalsiCard(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { navController.navigate(Routes.SHELTERS) },
                ) {
                    Text("🏠", style = MaterialTheme.typography.titleLarge)
                    SpacerHeight(4.dp)
                    Text(
                        text = "Nearby shelters",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    )
                    Text(
                        text = "Demo data",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
                MaalsiCard(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { navController.navigate(Routes.QUIZ) },
                ) {
                    Text("🧠", style = MaterialTheme.typography.titleLarge)
                    SpacerHeight(4.dp)
                    Text(
                        text = "Reflex quiz",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    )
                    Text(
                        text = "No score, no timer",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }

            // P2: Bluetooth mesh entry point (offline alert relay)
            MaalsiCard(modifier = Modifier.clickable {
                navController.navigate(Routes.MESH)
            }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("📡", style = MaterialTheme.typography.titleLarge)
                        Spacer(modifier = Modifier.padding(horizontal = 8.dp))
                        Column {
                            Text(
                                text = "Local mesh",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            )
                            Text(
                                text = "Bluetooth alerts — no network needed",
                                style = MaterialTheme.typography.bodySmall,
                                color = BlackoutColors.TextMuted,
                            )
                        }
                    }
                    Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null)
                }
            }

            Text(
                text = "Works fully offline · no account · no data collected",
                style = MaterialTheme.typography.labelSmall,
                color = BlackoutColors.TextDisabled,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}