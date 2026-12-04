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
import androidx.compose.material.icons.filled.DateRange
import kr.opsalert.ui.blackout.BlackoutScreen
import kr.opsalert.ui.dashboard.DashboardScreen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dagger.hilt.android.AndroidEntryPoint
import kr.opsalert.data.db.TemplateDao
import kr.opsalert.ui.categories.CategoriesScreen
import kr.opsalert.ui.categories.CategoryDetailScreen
import kr.opsalert.ui.home.HomeScreen
import kr.opsalert.ui.importer.ImportScreen
import kr.opsalert.ui.messages.MessageDetailScreen
import kr.opsalert.ui.messages.MessagesScreen
import kr.opsalert.ui.settings.SettingsScreen
import kr.opsalert.ui.tagging.TaggingScreen
import kr.opsalert.ui.conditions.ConditionEditScreen
import kr.opsalert.ui.conditions.ConditionsScreen
import kr.opsalert.ui.tags.TagsScreen
import kr.opsalert.ui.theme.OpsAlertTheme
import kr.opsalert.ui.unclassified.UnclassifiedScreen
import javax.inject.Inject

private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    Home("home", "홈", Icons.Default.Home),
    Messages("messages", "메시지", Icons.AutoMirrored.Filled.List),
    Dashboard("dashboard", "현황", Icons.Default.DateRange),
    Unclassified("unclassified", "미분류", Icons.Default.Info),
    Settings("settings", "설정", Icons.Default.Settings),
}

private object Routes {
    const val IMPORT = "import"
    const val TEMPLATE = "template/{id}"
    const val MESSAGE = "message/{id}"
    const val CATEGORIES = "categories"
    const val CATEGORY = "category/{id}"
    const val TAGS = "tags"
    const val CONDITIONS = "conditions"
    const val BLACKOUT = "blackout"
    const val CONDITION = "condition/{id}?categoryId={categoryId}"

    fun condition(id: Long, categoryId: Long = 0) = "condition/$id?categoryId=$categoryId"
    fun template(id: Long) = "template/$id"
    fun message(id: Long) = "message/$id"
    fun category(id: Long) = "category/$id"

    val titles = mapOf(
        IMPORT to "기존 문자 가져오기",
        TEMPLATE to "유형 태깅",
        MESSAGE to "문자 상세",
        CATEGORIES to "카테고리 관리",
        CATEGORY to "카테고리",
        TAGS to "태그 관리",
        CONDITIONS to "관제 조건",
        CONDITION to "조건 편집",
        BLACKOUT to "블랙아웃 일정",
    )
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var templateDao: TemplateDao

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val unclassifiedCount = templateDao.observeUnclassifiedCount()
        setContent {
            OpsAlertTheme {
                val nav = rememberNavController()
                val backStack by nav.currentBackStackEntryAsState()
                val route = backStack?.destination?.route
                val current = Tab.entries.firstOrNull { it.route == route }
                val unclassified by unclassifiedCount.collectAsState(initial = 0)
                val goTo: (Tab) -> Unit = { tab ->
                    nav.navigate(tab.route) {
                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                val idArg = listOf(navArgument("id") { type = NavType.LongType })
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    when (current) {
                                        Tab.Home -> "관제알람"
                                        null -> Routes.titles[route].orEmpty()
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
                                    icon = {
                                        if (tab == Tab.Unclassified && unclassified > 0) {
                                            BadgedBox(badge = { Badge { Text("$unclassified") } }) {
                                                Icon(tab.icon, contentDescription = null)
                                            }
                                        } else {
                                            Icon(tab.icon, contentDescription = null)
                                        }
                                    },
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
                                onOpenImport = { nav.navigate(Routes.IMPORT) },
                                onOpenUnclassified = { goTo(Tab.Unclassified) },
                                onOpenBlackout = { nav.navigate(Routes.BLACKOUT) },
                            )
                        }
                        composable(Tab.Messages.route) {
                            MessagesScreen(onOpenMessage = { nav.navigate(Routes.message(it)) })
                        }
                        composable(Tab.Dashboard.route) {
                            DashboardScreen(onOpenCategory = { nav.navigate(Routes.category(it)) })
                        }
                        composable(Routes.BLACKOUT) { BlackoutScreen() }
                        composable(Tab.Unclassified.route) {
                            UnclassifiedScreen(onOpenTemplate = { nav.navigate(Routes.template(it)) })
                        }
                        composable(Tab.Settings.route) {
                            SettingsScreen(
                                onOpenImport = { nav.navigate(Routes.IMPORT) },
                                onOpenCategories = { nav.navigate(Routes.CATEGORIES) },
                                onOpenTags = { nav.navigate(Routes.TAGS) },
                                onOpenConditions = { nav.navigate(Routes.CONDITIONS) },
                                onOpenBlackout = { nav.navigate(Routes.BLACKOUT) },
                            )
                        }
                        composable(Routes.IMPORT) {
                            ImportScreen(
                                onOpenSettings = { goTo(Tab.Settings) },
                                onFinished = { goTo(Tab.Messages) },
                            )
                        }
                        composable(Routes.TEMPLATE, arguments = idArg) {
                            TaggingScreen(onDone = { nav.popBackStack() })
                        }
                        composable(Routes.MESSAGE, arguments = idArg) {
                            MessageDetailScreen(onOpenTemplate = { nav.navigate(Routes.template(it)) })
                        }
                        composable(Routes.CATEGORIES) {
                            CategoriesScreen(onOpenCategory = { nav.navigate(Routes.category(it)) })
                        }
                        composable(Routes.CATEGORY, arguments = idArg) {
                            CategoryDetailScreen(
                                onOpenTemplate = { nav.navigate(Routes.template(it)) },
                                onDeleted = { nav.popBackStack() },
                                onOpenCondition = { nav.navigate(Routes.condition(it)) },
                                onAddCondition = { nav.navigate(Routes.condition(0, it)) },
                            )
                        }
                        composable(Routes.TAGS) { TagsScreen() }
                        composable(Routes.CONDITIONS) {
                            ConditionsScreen(
                                onOpen = { nav.navigate(Routes.condition(it)) },
                                onAdd = { nav.navigate(Routes.condition(0)) },
                            )
                        }
                        composable(
                            Routes.CONDITION,
                            arguments = listOf(
                                navArgument("id") { type = NavType.LongType },
                                navArgument("categoryId") {
                                    type = NavType.LongType
                                    defaultValue = 0L
                                },
                            ),
                        ) {
                            ConditionEditScreen(onDone = { nav.popBackStack() })
                        }
                    }
                }
            }
        }
    }
}
