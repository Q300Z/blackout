package com.maalsi.blackout.app.ui.mesh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.data.ConversationSummary
import com.maalsi.blackout.data.TracerMarker

/**
 * P4b — Messages (mockup .stitch/designs/messages-list.html): the
 * conversation list of the encrypted 1-à-1 mesh messaging. Rows come from
 * the SQLDelight store (re-queried whenever [MeshUiState.messagesChanged]
 * bumps); tapping one opens [ThreadScreen].
 */
@Composable
fun MessagesScreen(navController: NavHostController) {
    val context = LocalContext.current
    val version by MeshUiState.messagesChanged.collectAsState()
    var conversations by remember { mutableStateOf<List<ConversationSummary>>(emptyList()) }

    LaunchedEffect(version) {
        conversations = AppStores.messageStore(context).conversations()
    }

    ScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            P4aHeader(
                title = "Messages",
                onBack = { navController.popBackStack() },
                trailing = {
                    IconButton(onClick = { navController.navigate(Routes.MESH_NEW_CONVERSATION) }) {
                        Icon(
                            imageVector = Icons.Filled.AddComment,
                            contentDescription = "New conversation",
                            tint = BlackoutColors.Primary,
                        )
                    }
                },
            )

            if (conversations.isEmpty()) {
                // Discreet empty state — no dialog, no call to action.
                Text(
                    text = "No conversations yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BlackoutColors.TextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                )
            } else {
                conversations.forEach { summary ->
                    ConversationRow(summary) {
                        navController.navigate(Routes.thread(summary.peerFingerprint))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(summary: ConversationSummary, onOpen: () -> Unit) {
    MaalsiCard(modifier = Modifier.clickable(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(initialsOf(summary.peerName))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = summary.peerName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = BlackoutColors.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = relativeTime(summary.lastSentAtMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
                Text(
                    text = fingerprintLabel(summary.peerFingerprint),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    ),
                    color = BlackoutColors.TextMuted,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val preview = if (TracerMarker.parse(summary.lastText) != null) {
                        "Shared location"
                    } else {
                        summary.lastText
                    }
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = BlackoutColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (summary.unreadCount > 0) {
                        Box(
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .background(BlackoutColors.Primary, CircleShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${summary.unreadCount}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = BlackoutColors.OnPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Circular initials avatar (mockup: surface-raised, 1dp border). */
@Composable
fun Avatar(initials: String, size: Int = 44) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .background(BlackoutColors.SurfaceRaised, CircleShape)
            .border(1.dp, BlackoutColors.Border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = BlackoutColors.Text,
        )
    }
}

/** "Léa M." → "LM"; single word → first two letters. */
fun initialsOf(name: String): String {
    val words = name.split(' ').filter { it.isNotBlank() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase()
        else -> "${words[0].first()}${words[1].first()}".uppercase()
    }
}

/** 8-hex fingerprint → "3F2A · 91C4" display form. */
fun fingerprintLabel(fingerprint: String): String =
    fingerprint.uppercase().chunked(4).joinToString(" · ")

/** Compact relative time for conversation rows ("now", "12 min", "3 h", "earlier"). */
fun relativeTime(sentAtMs: Long): String {
    val delta = System.currentTimeMillis() - sentAtMs
    return when {
        delta < 60_000 -> "now"
        delta < 3_600_000 -> "${delta / 60_000} min"
        delta < 86_400_000 -> "${delta / 3_600_000} h"
        else -> "earlier"
    }
}