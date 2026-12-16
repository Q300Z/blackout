package com.maalsi.blackout.app.ui.shelters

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.theme.ScreenBackground
import com.maalsi.blackout.app.ui.common.MaalsiCard
import com.maalsi.blackout.app.ui.common.SpacerHeight
import com.maalsi.blackout.data.ContentRepository
import com.maalsi.blackout.domain.Shelter
import com.maalsi.blackout.domain.ShelterStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheltersScreen(navController: NavHostController) {
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Nearby shelters", fontWeight = FontWeight.Bold) },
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
                // Demo-data disclaimer, per product decision: fictional data in P1.
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BlackoutColors.SurfaceRaised,
                    border = androidx.compose.foundation.BorderStroke(1.dp, BlackoutColors.Border),
                ) {
                    Text(
                        text = "Demo data — these shelters are fictional. Real geolocated " +
                            "shelters arrive in a later release.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BlackoutColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }

                ContentRepository.shelters.forEach { shelter ->
                    ShelterCard(shelter)
                }

                Text(
                    text = "Sorted by distance. In a real outage, follow official shelter " +
                        "announcements before moving.",
                    style = MaterialTheme.typography.labelSmall,
                    color = BlackoutColors.TextDisabled,
                )
                SpacerHeight(24.dp)
            }
        }
    }
}

@Composable
private fun ShelterCard(shelter: Shelter) {
    MaalsiCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = shelter.name,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                SpacerHeight(2.dp)
                Text(
                    text = shelter.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
                SpacerHeight(6.dp)
                Text(
                    text = shelter.amenities.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = BlackoutColors.TextMuted,
                )
                SpacerHeight(6.dp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusChip(shelter.status)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Capacity ${shelter.capacity}",
                        style = MaterialTheme.typography.labelSmall,
                        color = BlackoutColors.TextMuted,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = formatDistance(shelter.distanceMeters),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = BlackoutColors.Primary,
            )
        }
    }
}

@Composable
private fun StatusChip(status: ShelterStatus) {
    val (label, color) = when (status) {
        ShelterStatus.OPEN -> "Open" to BlackoutColors.Success
        ShelterStatus.OPENING_LATER -> "Opens later" to BlackoutColors.Primary
        ShelterStatus.CLOSED -> "Closed" to BlackoutColors.TextDisabled
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, color),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

private fun formatDistance(meters: Int): String =
    if (meters < 1000) "$meters m" else String.format("%.1f km", meters / 1000.0)