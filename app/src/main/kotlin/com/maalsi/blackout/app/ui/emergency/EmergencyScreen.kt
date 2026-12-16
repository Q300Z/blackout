package com.maalsi.blackout.app.ui.emergency

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.OrangeButton
import com.maalsi.blackout.app.ui.common.PhaseLabel
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.domain.EmergencyContact

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmergencyScreen(navController: NavHostController) {
    val context = LocalContext.current

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Emergency card", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { shareCard(context) }) {
                        Icon(
                            Icons.Filled.Share,
                            contentDescription = "Share card",
                            tint = BlackoutColors.Primary,
                        )
                    }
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
                // Offline banner — orange, never red.
                MaalsiCard(withBorder = false) {
                    Text(
                        text = "OFFLINE — everything is here. No network needed.",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = BlackoutColors.Primary,
                    )
                }

                PhaseLabel("Who to call")
                ContentRepository.emergencyContacts.forEach { contact ->
                    ContactRow(contact) { dial(context, contact.number) }
                }

                PhaseLabel("Key gestures")
                MaalsiCard {
                    ContentRepository.keyActions.forEachIndexed { index, action ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                        ) {
                            Text(
                                text = "${index + 1}.",
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                color = BlackoutColors.Primary,
                                modifier = Modifier.width(24.dp),
                            )
                            Text(
                                text = action,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }

                OrangeButton(
                    text = "Share this card",
                    onClick = { shareCard(context) },
                )
                OrangeButton(
                    text = "Nearest shelters →",
                    onClick = { navController.navigate(Routes.SHELTERS) },
                )
                SpacerHeight(24.dp)
            }
        }
    }
}

@Composable
private fun ContactRow(contact: EmergencyContact, onCall: () -> Unit) {
    MaalsiCard(
        modifier = Modifier.clickable(onClick = onCall),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.Phone,
                contentDescription = null,
                tint = BlackoutColors.Primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = contact.label,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = contact.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
            }
            Text(
                text = contact.number,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = BlackoutColors.Primary,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

private fun dial(context: Context, number: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + number.replace(" ", "")))
        )
    }
}

private fun shareCard(context: Context) {
    val text = buildString {
        appendLine("Blackout! — MAALSI Corp emergency card")
        appendLine()
        appendLine("WHO TO CALL")
        ContentRepository.emergencyContacts.forEach {
            appendLine("${it.number} — ${it.label} (${it.note})")
        }
        appendLine()
        appendLine("KEY GESTURES")
        ContentRepository.keyActions.forEachIndexed { i, action ->
            appendLine("${i + 1}. $action")
        }
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Blackout! — emergency card")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, "Share emergency card")) }
}