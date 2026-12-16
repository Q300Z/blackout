package com.maalsi.blackout.app.navigation

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.maalsi.blackout.app.theme.BlackoutColors
import com.maalsi.blackout.app.ui.emergency.EmergencyScreen
import com.maalsi.blackout.app.ui.home.HomeScreen
import com.maalsi.blackout.app.ui.kit.KitScreen
import com.maalsi.blackout.app.ui.mesh.MeshScreen
import com.maalsi.blackout.app.ui.quiz.QuizScreen
import com.maalsi.blackout.app.ui.sections.SectionReaderScreen
import com.maalsi.blackout.app.ui.sections.SectionsScreen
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

    fun section(id: Int) = "section/$id"
}

private data class BottomItem(val route: String, val label: String, val icon: ImageVector)

/**
 * Top-level tabs (P3 point 5: the Kit tab moved into the Guide). The bottom
 * bar is only shown on these routes; child screens (section reader, kit,
 * quiz, mesh) get the full screen back — P3 point 2.
 */
private val topRoutes = setOf(
    Routes.HOME,
    Routes.SECTIONS,
    Routes.SHELTERS,
    Routes.EMERGENCY,
)

private val bottomItems = listOf(
    BottomItem(Routes.HOME, "Home", Icons.Filled.Home),
    BottomItem(Routes.SECTIONS, "Guide", Icons.Filled.List),
    BottomItem(Routes.SHELTERS, "Shelters", Icons.Filled.Place),
    BottomItem(Routes.EMERGENCY, "Card", Icons.Filled.Share),
)

@Composable
fun BlackoutApp(navController: NavHostController = rememberNavController()) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showBottomBar = currentDestination?.route in topRoutes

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
                            icon = { Icon(item.icon, contentDescription = item.label) },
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
            composable(Routes.MESH) { MeshScreen() }
        }
    }
}