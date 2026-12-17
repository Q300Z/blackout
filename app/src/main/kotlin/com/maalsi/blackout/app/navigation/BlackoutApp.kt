package com.maalsi.blackout.app.navigation

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.app.mesh.MeshUiState
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.ui.alerts.AlertsCenterScreen
import com.maalsi.blackout.app.ui.emergency.EmergencyScreen
import com.maalsi.blackout.app.ui.home.HomeScreen
import com.maalsi.blackout.app.ui.kit.KitScreen
import com.maalsi.blackout.app.ui.mesh.AlertHistoryScreen
import com.maalsi.blackout.app.ui.mesh.ComposeAlertScreen
import com.maalsi.blackout.app.ui.mesh.DeviceIdentityScreen
import com.maalsi.blackout.app.ui.mesh.LocationMapScreen
import com.maalsi.blackout.app.ui.mesh.MeshDiagnosticsScreen
import com.maalsi.blackout.app.ui.mesh.MeshScreen
import com.maalsi.blackout.app.ui.mesh.MessagesScreen
import com.maalsi.blackout.app.ui.mesh.NewConversationScreen
import com.maalsi.blackout.app.ui.mesh.SharedPositionsScreen
import com.maalsi.blackout.app.ui.mesh.ThreadScreen
import com.maalsi.blackout.app.ui.mesh.TransmissionsScreen
import com.maalsi.blackout.app.ui.quiz.QuizScreen
import com.maalsi.blackout.app.ui.sections.SectionReaderScreen
import com.maalsi.blackout.app.ui.sections.SectionsScreen
import com.maalsi.blackout.app.ui.settings.SettingsScreen
import com.maalsi.blackout.app.ui.shelters.SheltersScreen

object Routes {
    const val HOME = "home"
    const val SECTIONS = "sections"
    const val SECTION = "section/{sectionId}"
    const val KIT = "kit"
    const val EMERGENCY = "emergency"
    const val SHELTERS = "shelters"
    const val QUIZ = "quiz"
    const val MESH = "mesh"

    // P4a mesh tools (child screens of Mesh).
    const val MESH_IDENTITY = "mesh/identity"
    const val MESH_COMPOSE = "mesh/compose"
    const val MESH_HISTORY = "mesh/history"
    const val MESH_TRANSMISSIONS = "mesh/transmissions"

    // P4b private messaging.
    const val MESH_MESSAGES = "mesh/messages"
    const val MESH_THREAD = "mesh/thread/{fingerprint}"
    const val MESH_NEW_CONVERSATION = "mesh/new-conversation"
    const val MESH_LOCATION_MAP = "mesh/location?lat={lat}&lon={lon}&label={label}&ts={ts}"

    // P4b tracer: admin-only map of the positions shared by peers.
    const val MESH_POSITIONS = "mesh/positions"

    // Audit fix 4: technical mesh diagnostics (admin-only, reached from
    // Settings → Mesh technical).
    const val MESH_DIAGNOSTICS = "mesh/diagnostics"

    const val SETTINGS = "settings"

    /** Alerts centre (mockup st_alerts_center.html) — target of the Home clock badge. */
    const val ALERTS_CENTER = "alerts"

    fun section(id: Int) = "section/$id"

    fun thread(peerFingerprint: String) = "mesh/thread/$peerFingerprint"

    fun locationMap(lat: Double, lon: Double, label: String, sentAtMs: Long): String =
        "mesh/location?lat=$lat&lon=$lon&label=${android.net.Uri.encode(label)}&ts=$sentAtMs"
}

private data class BottomItem(val route: String, val label: String, val icon: ImageVector)

/**
 * Top-level tabs (hd_home_dashboard_6): Home, Messages, Guide. Every other
 * route (kit, quiz, shelters, mesh tools, settings) is reached imperatively
 * and gets the full screen back without the bottom bar.
 */
private val topRoutes = setOf(
    Routes.HOME,
    Routes.MESH_MESSAGES,
    Routes.SECTIONS,
    // Alerts centre keeps the 3-tab bottom bar (mockup st_alerts_center.html).
    Routes.ALERTS_CENTER,
)

private val bottomItems = listOf(
    BottomItem(Routes.HOME, "Home", Icons.Filled.Home),
    BottomItem(Routes.MESH_MESSAGES, "Messages", Icons.AutoMirrored.Filled.Chat),
    BottomItem(Routes.SECTIONS, "Guide", Icons.AutoMirrored.Filled.MenuBook),
)

@Composable
fun BlackoutApp(navController: NavHostController = rememberNavController()) {
    val context = LocalContext.current
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showBottomBar = currentDestination?.route in topRoutes

    // Unread private messages for the Messages tab badge — real data: the sum
    // of per-conversation unreadCount from the SQLDelight store. The store is
    // pull-based, so re-query whenever MeshUiState.messagesChanged bumps
    // (inbound message, send, or mark-read from ThreadScreen).
    val messagesVersion by MeshUiState.messagesChanged.collectAsState()
    var unreadMessages by remember { mutableStateOf(0) }
    LaunchedEffect(messagesVersion) {
        unreadMessages = AppStores.messageStore(context).conversations().sumOf { it.unreadCount }
    }

    Scaffold(
        containerColor = BlackoutColors.BgBottom,
        // P3 point 3: edge-to-edge — the outer Scaffold must not consume the
        // status-bar inset a second time; each screen handles its own insets
        // (inner Scaffolds use safeDrawing, Home/Mesh pad manually).
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(containerColor = BlackoutColors.Surface) {
                    bottomItems.forEach { item ->
                        val selected = currentDestination?.route == item.route
                        // Spec: the numbered badge shows while unread > 0 and
                        // disappears at 0 (regardless of tab selection).
                        val badgeCount =
                            if (item.route == Routes.MESH_MESSAGES) unreadMessages else 0
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                // P3 point 2: tabs (and especially « Home »)
                                // always return to the top-level route and
                                // clear everything stacked above it.
                                navController.navigate(item.route) {
                                    popUpTo(Routes.HOME) { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            icon = {
                                if (badgeCount > 0) {
                                    BadgedBox(
                                        badge = {
                                            Badge(
                                                containerColor = BlackoutColors.Primary,
                                                contentColor = BlackoutColors.OnPrimary,
                                            ) {
                                                Text(
                                                    text = if (badgeCount > 9) "9+" else "$badgeCount",
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        },
                                    ) {
                                        Icon(item.icon, contentDescription = null)
                                    }
                                } else {
                                    Icon(item.icon, contentDescription = null)
                                }
                            },
                            label = { Text(item.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = BlackoutColors.Primary,
                                selectedTextColor = BlackoutColors.Text,
                                unselectedIconColor = BlackoutColors.TextMuted,
                                unselectedTextColor = BlackoutColors.TextMuted,
                                indicatorColor = BlackoutColors.SurfaceRaised,
                            ),
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Routes.HOME) { HomeScreen(navController) }
            composable(Routes.SECTIONS) { SectionsScreen(navController) }
            composable(
                route = Routes.SECTION,
                arguments = listOf(navArgument("sectionId") { type = NavType.IntType }),
            ) { entry ->
                SectionReaderScreen(navController, entry.arguments?.getInt("sectionId") ?: 1)
            }
            composable(Routes.KIT) { KitScreen(navController) }
            composable(Routes.EMERGENCY) { EmergencyScreen(navController) }
            composable(Routes.SHELTERS) { SheltersScreen(navController) }
            composable(Routes.QUIZ) { QuizScreen(navController) }
            composable(Routes.MESH) { MeshScreen(navController) }
            composable(Routes.MESH_IDENTITY) { DeviceIdentityScreen(navController) }
            composable(Routes.MESH_COMPOSE) { ComposeAlertScreen(navController) }
            composable(Routes.MESH_HISTORY) { AlertHistoryScreen(navController) }
            composable(Routes.ALERTS_CENTER) { AlertsCenterScreen(navController) }
            composable(Routes.MESH_TRANSMISSIONS) { TransmissionsScreen(navController) }
            composable(Routes.MESH_MESSAGES) { MessagesScreen(navController) }
            composable(Routes.MESH_NEW_CONVERSATION) { NewConversationScreen(navController) }
            composable(Routes.MESH_POSITIONS) { SharedPositionsScreen(navController) }
            composable(Routes.MESH_DIAGNOSTICS) { MeshDiagnosticsScreen(navController) }
            composable(Routes.SETTINGS) { SettingsScreen(navController) }
            composable(
                route = Routes.MESH_THREAD,
                arguments = listOf(navArgument("fingerprint") { type = NavType.StringType }),
            ) { entry ->
                ThreadScreen(navController, entry.arguments?.getString("fingerprint").orEmpty())
            }
            composable(
                route = Routes.MESH_LOCATION_MAP,
                arguments = listOf(
                    navArgument("lat") { type = NavType.StringType },
                    navArgument("lon") { type = NavType.StringType },
                    navArgument("label") {
                        type = NavType.StringType
                        defaultValue = "Shared location"
                    },
                    navArgument("ts") {
                        type = NavType.LongType
                        defaultValue = 0L
                    },
                ),
            ) { entry ->
                val lat = entry.arguments?.getString("lat")?.toDoubleOrNull() ?: 0.0
                val lon = entry.arguments?.getString("lon")?.toDoubleOrNull() ?: 0.0
                val label = entry.arguments?.getString("label") ?: "Shared location"
                val ts = entry.arguments?.getLong("ts") ?: 0L
                LocationMapScreen(navController, lat, lon, label, ts)
            }
        }
    }
}