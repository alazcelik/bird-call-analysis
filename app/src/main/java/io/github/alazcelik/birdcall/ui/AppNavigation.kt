package io.github.alazcelik.birdcall.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.ui.box.BoxCaptureScreen
import io.github.alazcelik.birdcall.ui.box.BoxConnectScreen
import io.github.alazcelik.birdcall.ui.box.BoxGalleryScreen
import io.github.alazcelik.birdcall.ui.box.BoxHomeScreen
import io.github.alazcelik.birdcall.ui.box.BoxReportScreen
import io.github.alazcelik.birdcall.ui.listen.ListenScreen
import io.github.alazcelik.birdcall.ui.locate.LocateScreen
import io.github.alazcelik.birdcall.ui.log.EntryScreen
import io.github.alazcelik.birdcall.ui.log.LogScreen
import io.github.alazcelik.birdcall.ui.settings.SettingsScreen
import io.github.alazcelik.birdcall.ui.species.SpeciesScreen

private data class Tab(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

private val tabs = listOf(
    Tab("listen", "Listen", Icons.Outlined.Mic, Icons.Filled.Mic),
    Tab("log", "Field log", Icons.AutoMirrored.Outlined.MenuBook, Icons.AutoMirrored.Filled.MenuBook),
    Tab("species", "Species", Icons.Outlined.Search, Icons.Filled.Search),
    Tab("locate", "Locate", Icons.Outlined.Explore, Icons.Filled.Explore),
    Tab("box", "Box", Icons.Outlined.Sensors, Icons.Filled.Sensors),
)

@Composable
fun AppNavigation(
    pendingEntry: Long?,
    onPendingHandled: () -> Unit,
    pendingBoxCapture: Long? = null,
    onPendingBoxHandled: () -> Unit = {},
) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val topLevel = tabs.any { route == it.route || route?.startsWith(it.route + "?") == true }
    val live by LocalContext.current.container.live.state.collectAsStateWithLifecycle()
    val box by LocalContext.current.container.box.state.collectAsStateWithLifecycle()

    LaunchedEffect(pendingEntry) {
        if (pendingEntry != null) {
            nav.navigate("entry/$pendingEntry")
            onPendingHandled()
        }
    }
    LaunchedEffect(pendingBoxCapture) {
        if (pendingBoxCapture != null) {
            nav.navigate("box/capture/$pendingBoxCapture")
            onPendingBoxHandled()
        }
    }

    Scaffold(
        bottomBar = {
            if (topLevel) {
                NavigationBar {
                    tabs.forEach { t ->
                        val selected = route == t.route || route?.startsWith(t.route + "?") == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = { nav.switchTab(t.route) },
                            icon = {
                                BadgedBox(badge = {
                                    if (t.route == "listen" && live.running) Badge()
                                    if (t.route == "box" && box.connected) Badge(containerColor = MaterialTheme.colorScheme.primary)
                                }) {
                                    Icon(if (selected) t.selectedIcon else t.icon, null)
                                }
                            },
                            label = { Text(t.label) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        NavHost(nav, startDestination = "listen", modifier = Modifier.padding(bottom = pad.calculateBottomPadding())) {
            composable("listen") {
                ListenScreen(
                    onOpenEntry = { if (it > 0) nav.navigate("entry/$it") },
                    onOpenLog = { nav.switchTab("log") },
                    onOpenSettings = { nav.navigate("settings") },
                )
            }
            composable("log") { LogScreen(onOpenEntry = { nav.navigate("entry/$it") }) }
            composable("species") { SpeciesScreen(onLocate = { nav.navigate("locate?species=$it") }) }
            composable(
                "locate?species={species}&entry={entry}",
                arguments = listOf(
                    navArgument("species") { type = NavType.IntType; defaultValue = -1 },
                    navArgument("entry") { type = NavType.LongType; defaultValue = -1L },
                ),
            ) { entry ->
                val species = entry.arguments?.getInt("species")?.takeIf { it >= 0 }
                val entryId = entry.arguments?.getLong("entry")?.takeIf { it > 0 }
                LocateScreen(species, entryId, onBack = if (nav.previousBackStackEntry != null && species != null) ({ nav.popBackStack() }) else null)
            }
            composable("entry/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                EntryScreen(
                    id = entry.arguments?.getLong("id") ?: 0,
                    onBack = { nav.popBackStack() },
                    onLocate = { species, id -> nav.navigate("locate?species=$species&entry=$id") },
                )
            }
            composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }) }
            composable("box") {
                BoxHomeScreen(
                    onOpenCaptures = { nav.navigate("box/captures") },
                    onOpenCapture = { nav.navigate("box/capture/$it") },
                    onOpenReport = { nav.navigate("box/report") },
                    onConnectOther = { nav.navigate("box/connect") },
                )
            }
            composable("box/connect") { BoxConnectScreen(onBack = { nav.popBackStack() }, onConnected = { nav.popBackStack() }) }
            composable("box/captures") { BoxGalleryScreen(onBack = { nav.popBackStack() }, onOpenCapture = { nav.navigate("box/capture/$it") }) }
            composable("box/capture/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                BoxCaptureScreen(id = entry.arguments?.getLong("id") ?: 0, onBack = { nav.popBackStack() })
            }
            composable("box/report") { BoxReportScreen(onBack = { nav.popBackStack() }) }
        }
    }
}

private fun NavHostController.switchTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
