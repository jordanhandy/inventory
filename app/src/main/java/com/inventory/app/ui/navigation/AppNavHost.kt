package com.inventory.app.ui.navigation

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.inventory.app.AppContainer
import com.inventory.app.server.LanServerService
import com.inventory.app.ui.about.AboutScreen
import com.inventory.app.ui.about.LicenseTextScreen
import com.inventory.app.ui.about.Terms
import com.inventory.app.ui.ask.AskScreen
import com.inventory.app.ui.ask.AskViewModel
import com.inventory.app.ui.common.FitText
import com.inventory.app.ui.home.HomeScreen
import com.inventory.app.ui.home.HomeViewModel
import com.inventory.app.ui.items.ItemDetailScreen
import com.inventory.app.ui.items.ItemEditorScreen
import com.inventory.app.ui.items.ItemsScreen
import com.inventory.app.ui.items.ItemsViewModel
import com.inventory.app.ui.locations.LocationsScreen
import com.inventory.app.ui.locations.LocationsViewModel
import com.inventory.app.ui.server.ServerScreen
import com.inventory.app.ui.server.ServerViewModel
import com.inventory.app.ui.tools.AiSettingsScreen
import com.inventory.app.ui.tools.AiSettingsViewModel
import com.inventory.app.ui.tools.BackupsScreen
import com.inventory.app.ui.tools.BackupsViewModel
import com.inventory.app.ui.tools.ImportWizardScreen
import com.inventory.app.ui.tools.LabelsScreen
import com.inventory.app.ui.tools.ToolsScreen
import com.inventory.app.ui.tools.ToolsViewModel
import com.inventory.app.ui.tools.WebSyncScreen
import com.inventory.app.ui.tools.WebSyncViewModel

enum class AppTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    HOME("home", "Home", Icons.Outlined.Home, Icons.Rounded.Home),
    ITEMS("items", "Items", Icons.Outlined.Inventory2, Icons.Rounded.Inventory2),
    LOCATIONS("locations", "Locations", Icons.Outlined.Folder, Icons.Rounded.Folder),
    ASK("ask", "Ask", Icons.Outlined.AutoAwesome, Icons.Rounded.AutoAwesome),
}

object Routes {
    const val TOOLS = "tools"
    const val ITEM_NEW = "item/new"
    const val ITEM_DETAIL = "item/{itemId}"
    const val ITEM_EDIT = "item/{itemId}/edit"
    const val SERVER = "tools/server"
    const val LABELS = "tools/labels"
    const val IMPORT_WIZARD = "tools/import"
    const val BACKUPS = "tools/backups"
    const val WEB_SYNC = "tools/web-sync"
    const val AI_SETTINGS = "tools/ai"
    const val ABOUT = "tools/about"
    const val LICENSE = "tools/about/license?title={title}&asset={asset}"

    fun itemDetail(itemId: String): String = "item/$itemId"
    fun license(title: String, asset: String): String = "tools/about/license?title=${Uri.encode(title)}&asset=${Uri.encode(asset)}"
    fun itemEdit(itemId: String): String = "item/$itemId/edit"
}

@Composable
fun AppNavHost(
    container: AppContainer,
) {
    val navController = rememberNavController()
    val appContext = LocalContext.current.applicationContext
    val homeViewModel: HomeViewModel = viewModel(
        factory = HomeViewModel.factory(
            repository = container.repository,
            currencySettings = container.currencySettings,
        ),
    )
    val itemsViewModel: ItemsViewModel = viewModel(
        factory = ItemsViewModel.factory(
            repository = container.repository,
            blobStore = container.blobStore,
            thumbnailGenerator = container.thumbnailGenerator,
            searchSettings = container.searchSettings,
            currencySettings = container.currencySettings,
        ),
    )
    val locationsViewModel: LocationsViewModel = viewModel(
        factory = LocationsViewModel.factory(
            repository = container.repository,
        ),
    )
    val serverViewModel: ServerViewModel = viewModel(
        factory = ServerViewModel.factory(
            repository = container.repository,
            serverState = LanServerService.state,
            onStartServer = { LanServerService.start(appContext) },
            onStopServer = { LanServerService.stop(appContext) },
            onRegeneratePin = { LanServerService.regeneratePin() },
        ),
    )
    val toolsViewModel: ToolsViewModel = viewModel(
        factory = ToolsViewModel.factory(
            repository = container.repository,
            blobStore = container.blobStore,
            importCoordinator = container.importCoordinator,
        ),
    )

    val backupsViewModel: BackupsViewModel = viewModel(factory = BackupsViewModel.factory(container))
    val webSyncViewModel: WebSyncViewModel = viewModel(factory = WebSyncViewModel.factory(container))
    val askViewModel: AskViewModel = viewModel(factory = AskViewModel.factory(container))
    val aiSettingsViewModel: AiSettingsViewModel = viewModel(factory = AiSettingsViewModel.factory(container))

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    // An item page belongs to Items, whichever screen it was opened from.
    val currentTab = when (val route = currentDestination?.route) {
        Routes.ITEM_DETAIL -> AppTab.ITEMS
        else -> AppTab.entries.find { it.route == route }
    }

    var focusSearch by rememberSaveable { mutableStateOf(false) }

    fun openTab(tab: AppTab) {
        // Otherwise the item page would be saved with its tab and come back in place of the tab.
        navController.popBackStack(Routes.ITEM_DETAIL, inclusive = true)
        if (navController.currentDestination?.route == tab.route) return
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openLocation(locationId: String?) {
        itemsViewModel.onLocationFilterChange(locationId)
        openTab(AppTab.ITEMS)
    }

    Scaffold(
        bottomBar = { currentTab?.let { TabBar(it, ::openTab) } },
    ) { outerPadding ->
        val bottomPadding = PaddingValues(bottom = outerPadding.calculateBottomPadding())
        NavHost(
            navController = navController,
            startDestination = AppTab.HOME.route,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottomPadding)
                .consumeWindowInsets(bottomPadding),
        ) {
            composable(AppTab.HOME.route) {
                HomeScreen(
                    viewModel = homeViewModel,
                    onAddItemClick = { navController.navigate(Routes.ITEM_NEW) },
                    onSearchClick = {
                        itemsViewModel.clearFilters()
                        focusSearch = true
                        openTab(AppTab.ITEMS)
                    },
                    onItemClick = { id -> navController.navigate(Routes.itemDetail(id)) },
                    onLocationClick = ::openLocation,
                    onAllLocationsClick = { openTab(AppTab.LOCATIONS) },
                    onImportClick = { navController.navigate(Routes.IMPORT_WIZARD) },
                    onOpenTools = { navController.navigate(Routes.TOOLS) },
                )
            }
            composable(AppTab.ITEMS.route) {
                ItemsScreen(
                    viewModel = itemsViewModel,
                    onItemClick = { id -> navController.navigate(Routes.itemDetail(id)) },
                    onAddItemClick = { navController.navigate(Routes.ITEM_NEW) },
                    focusSearch = focusSearch,
                    onSearchFocused = { focusSearch = false },
                )
            }
            composable(AppTab.LOCATIONS.route) {
                LocationsScreen(
                    viewModel = locationsViewModel,
                    onLocationClick = ::openLocation,
                )
            }
            composable(AppTab.ASK.route) {
                AskScreen(
                    viewModel = askViewModel,
                    onItemClick = { id -> navController.navigate(Routes.itemDetail(id)) },
                    onLocationClick = ::openLocation,
                    onOpenSettings = { navController.navigate(Routes.AI_SETTINGS) },
                )
            }
            composable(Routes.TOOLS) {
                val lanServerState by LanServerService.state.collectAsState()
                ToolsScreen(
                    viewModel = toolsViewModel,
                    onBack = { navController.popBackStack() },
                    serverState = lanServerState,
                    onOpenServer = { navController.navigate(Routes.SERVER) },
                    onOpenLabels = { navController.navigate(Routes.LABELS) },
                    onOpenImportWizard = { navController.navigate(Routes.IMPORT_WIZARD) },
                    onOpenBackups = { navController.navigate(Routes.BACKUPS) },
                    onOpenWebSync = { navController.navigate(Routes.WEB_SYNC) },
                    onOpenAiSettings = { navController.navigate(Routes.AI_SETTINGS) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    display = container.displaySettings,
                    currencySettings = container.currencySettings,
                )
            }
            composable(Routes.SERVER) {
                ServerScreen(
                    viewModel = serverViewModel,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.LABELS) {
                LabelsScreen(
                    viewModel = toolsViewModel,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.BACKUPS) {
                BackupsScreen(
                    viewModel = backupsViewModel,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.WEB_SYNC) {
                WebSyncScreen(
                    viewModel = webSyncViewModel,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.AI_SETTINGS) {
                AiSettingsScreen(
                    viewModel = aiSettingsViewModel,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.ABOUT) {
                AboutScreen(
                    onBack = { navController.popBackStack() },
                    onOpenText = { navController.navigate(Routes.license(it.name, (it.terms as Terms.Text).asset)) },
                )
            }
            composable(Routes.LICENSE) { entry ->
                LicenseTextScreen(
                    title = entry.arguments?.getString("title").orEmpty(),
                    asset = entry.arguments?.getString("asset").orEmpty(),
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.IMPORT_WIZARD) {
                ImportWizardScreen(
                    viewModel = toolsViewModel,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.ITEM_NEW) {
                ItemEditorScreen(
                    itemId = null,
                    viewModel = itemsViewModel,
                    onCancel = { navController.popBackStack() },
                    onSaved = { savedId ->
                        navController.navigate(Routes.itemDetail(savedId)) {
                            popUpTo(Routes.ITEM_NEW) { inclusive = true }
                        }
                    },
                )
            }
            composable(
                route = Routes.ITEM_DETAIL,
                arguments = listOf(navArgument("itemId") { type = NavType.StringType }),
            ) { entry ->
                val itemId = entry.arguments?.getString("itemId").orEmpty()
                ItemDetailScreen(
                    itemId = itemId,
                    viewModel = itemsViewModel,
                    onBack = { navController.popBackStack() },
                    onEditClick = { id -> navController.navigate(Routes.itemEdit(id)) },
                    onLocationClick = ::openLocation,
                )
            }
            composable(
                route = Routes.ITEM_EDIT,
                arguments = listOf(navArgument("itemId") { type = NavType.StringType }),
            ) { entry ->
                val itemId = entry.arguments?.getString("itemId").orEmpty()
                ItemEditorScreen(
                    itemId = itemId,
                    viewModel = itemsViewModel,
                    onCancel = { navController.popBackStack() },
                    onSaved = { navController.popBackStack() },
                )
            }
        }
    }
}

@Composable
private fun TabBar(current: AppTab, onOpen: (AppTab) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surfaceContainer) {
        Column(Modifier.navigationBarsPadding()) {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                AppTab.entries.forEach { tab ->
                    val selected = tab == current
                    Column(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 72.dp)
                            .selectable(selected, role = Role.Tab) { onOpen(tab) }
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            Modifier
                                .size(width = 56.dp, height = 32.dp)
                                .background(
                                    if (selected) scheme.primaryContainer else Color.Transparent,
                                    CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (selected) tab.selectedIcon else tab.icon,
                                contentDescription = null,
                                tint = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        FitText(
                            tab.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (selected) scheme.primary else scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
