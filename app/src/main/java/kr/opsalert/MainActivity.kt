package kr.opsalert

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import kr.opsalert.ui.home.HomeScreen
import kr.opsalert.ui.importer.ImportScreen
import kr.opsalert.ui.messages.MessagesScreen
import kr.opsalert.ui.settings.SettingsScreen
import kr.opsalert.ui.theme.OpsAlertTheme

private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    Home("home", "홈", Icons.Default.Home),
    Messages("messages", "메시지", Icons.AutoMirrored.Filled.List),
    Settings("settings", "설정", Icons.Default.Settings),
}

private const val IMPORT_ROUTE = "import"

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OpsAlertTheme {
                val nav = rememberNavController()
                val backStack by nav.currentBackStackEntryAsState()
                val route = backStack?.destination?.route
                val current = Tab.entries.firstOrNull { it.route == route }
                val goTo: (Tab) -> Unit = { tab ->
                    nav.navigate(tab.route) {
                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    when (current) {
                                        Tab.Home -> "관제알람"
                                        null -> if (route == IMPORT_ROUTE) "기존 문자 가져오기" else ""
                                        else -> current.label
                                    },
                                )
                            },
                            navigationIcon = {
                                if (current == null && route != null) {
                                    IconButton(onClick = { nav.popBackStack() }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                                    }
                                }
                            },
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            Tab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = tab == current,
                                    onClick = { goTo(tab) },
                                    icon = { Icon(tab.icon, contentDescription = null) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                    },
                ) { padding ->
                    NavHost(nav, startDestination = Tab.Home.route, modifier = Modifier.padding(padding)) {
                        composable(Tab.Home.route) {
                            HomeScreen(
                                onOpenSettings = { goTo(Tab.Settings) },
                                onOpenImport = { nav.navigate(IMPORT_ROUTE) },
                            )
                        }
                        composable(Tab.Messages.route) { MessagesScreen() }
                        composable(Tab.Settings.route) { SettingsScreen(onOpenImport = { nav.navigate(IMPORT_ROUTE) }) }
                        composable(IMPORT_ROUTE) {
                            ImportScreen(
                                onOpenSettings = { goTo(Tab.Settings) },
                                onFinished = { goTo(Tab.Messages) },
                            )
                        }
                    }
                }
            }
        }
    }
}
