package com.maalsi.blackout.app.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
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
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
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

private val bottomItems = listOf(
    BottomItem(Routes.HOME, "Home", Icons.Filled.Home),
    BottomItem(Routes.SECTIONS, "Guide", Icons.Filled.List),
    BottomItem(Routes.KIT, "Kit", Icons.Filled.CheckCircle),
    BottomItem(Routes.SHELTERS, "Shelters", Icons.Filled.Place),
    BottomItem(Routes.EMERGENCY, "Card", Icons.Filled.Share),
)

@Composable
fun BlackoutApp(navController: NavHostController = rememberNavController()) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    Scaffold(
        containerColor = BlackoutColors.BgBottom,
        bottomBar = {
            NavigationBar(containerColor = BlackoutColors.Surface) {
                bottomItems.forEach { item ->
                    val selected = currentDestination?.hierarchy
                        ?.any { it.route == item.route } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            navController.navigate(item.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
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