package kr.opsalert

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import kr.opsalert.ui.messages.MessagesScreen
import kr.opsalert.ui.settings.SettingsScreen
import kr.opsalert.ui.theme.OpsAlertTheme

private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    Home("home", "홈", Icons.Default.Home),
    Messages("messages", "메시지", Icons.AutoMirrored.Filled.List),
    Settings("settings", "설정", Icons.Default.Settings),
}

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
                val current = Tab.entries.firstOrNull { it.route == backStack?.destination?.route } ?: Tab.Home
                val goTo: (Tab) -> Unit = { tab ->
                    nav.navigate(tab.route) {
                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                Scaffold(
                    topBar = { TopAppBar(title = { Text(if (current == Tab.Home) "관제알람" else current.label) }) },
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
                        composable(Tab.Home.route) { HomeScreen(onOpenSettings = { goTo(Tab.Settings) }) }
                        composable(Tab.Messages.route) { MessagesScreen() }
                        composable(Tab.Settings.route) { SettingsScreen() }
                    }
                }
            }
        }
    }
}
