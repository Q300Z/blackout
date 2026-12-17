package com.maalsi.blackout.app.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.maalsi.blackout.app.navigation.Routes
import com.maalsi.blackout.app.theme.BlackoutColors

/**
 * Security fix #2 — reusable "Admin only" refusal panel for admin screens
 * (Compose alert, Shared positions, Mesh diagnostics, Settings technical
 * section). The routes stay registered in the NavHost (back stack / deep
 * links can still reach them), but the screen itself refuses to render
 * admin content for non-admins and offers a way back home — no crash, no
 * dead end.
 */
@Composable
fun AdminOnlyPanel(navController: NavHostController) {
    MaalsiCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Admin only",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = BlackoutColors.Text,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "This area is reserved for mesh admins. Enable " +
                    "\u201CAdmin mode (demo)\u201D in Settings \u2192 Device to manage it.",
                style = MaterialTheme.typography.bodySmall,
                color = BlackoutColors.TextMuted,
            )
            Spacer(Modifier.height(14.dp))
            OrangeButton(
                text = "Back to home",
                onClick = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.HOME) { inclusive = false }
                        launchSingleTop = true
                    }
                },
            )
        }
    }
}