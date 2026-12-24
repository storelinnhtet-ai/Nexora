package com.nexora.pos.app.navigation

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PointOfSale
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.ProvideNexoraLocale
import com.nexora.pos.core.theme.NexoraTheme
import com.nexora.pos.feature.dashboard.DashboardRoute
import com.nexora.pos.feature.dashboard.DashboardViewModel
import com.nexora.pos.feature.finance.FinanceHubScreen
import com.nexora.pos.feature.inventory.InventoryHubScreen
import com.nexora.pos.feature.sales.SalesHubScreen
import com.nexora.pos.feature.settings.SettingsViewModel
import com.nexora.pos.feature.tools.ToolsAndSettingsHubScreen
import kotlinx.coroutines.launch

/**
 * The 5 canonical top-level navigation groups for NEXORA.
 */
enum class NexoraDestination(
    val route: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    DASHBOARD("dashboard", Icons.Filled.Dashboard, Icons.Outlined.Dashboard),
    SALES("sales", Icons.Filled.PointOfSale, Icons.Outlined.PointOfSale),
    INVENTORY("inventory", Icons.Filled.Inventory2, Icons.Outlined.Inventory2),
    FINANCE("finance", Icons.Filled.AccountBalance, Icons.Outlined.AccountBalance),
    TOOLS_SETTINGS("tools_settings", Icons.Filled.Settings, Icons.Outlined.Settings);

    fun label(hub: NexoraHubStrings): String = when (this) {
        DASHBOARD -> hub.navDashboard
        SALES -> hub.navSales
        INVENTORY -> hub.navInventory
        FINANCE -> hub.navFinance
        TOOLS_SETTINGS -> hub.navToolsSettings
    }

    val testTagName: String get() = "nav_$route"
}

private class DashboardViewModelFactory(
    private val container: CoreAppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(DashboardViewModel::class.java))
        return DashboardViewModel(
            dashboardRepository = container.dashboardRepository,
            reportRepository = container.dailySalesReportRepository,
            clock = container.clock
        ) as T
    }
}

private class SettingsViewModelFactory(
    private val container: CoreAppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(SettingsViewModel::class.java))
        return SettingsViewModel(
            settingsStore = container.settingsStore,
            printerClient = container.thermalPrinterClient
        ) as T
    }
}

/**
 * Root Compose shell for the clean-rebuild NEXORA app.
 *
 * - Hosts a single [NavHost] across the 5 main groups with `launchSingleTop`, `saveState`,
 *   and `restoreState` to prevent duplicate destinations and preserve tab state.
 * - Adapts automatically between bottom [NavigationBar] (phones < 700.dp) and side
 *   [NavigationRail] (tablets >= 700.dp).
 * - Applies White & Gold / Black & Gold [NexoraTheme] and live Burmese/English locale.
 */
@Composable
fun NexoraMainApp(
    container: CoreAppContainer,
    navController: NavHostController = rememberNavController()
) {
    val settings by container.settingsStore.settingsFlow.collectAsStateWithLifecycle(
        initialValue = NexoraSettings()
    )
    val hub = remember(settings.languageTag) { NexoraHubStrings.forLanguage(settings.languageTag) }

    val dashboardViewModel: DashboardViewModel = viewModel(
        key = "nexora_dashboard_vm_${System.identityHashCode(container)}",
        factory = remember(container) { DashboardViewModelFactory(container) }
    )
    val settingsViewModel: SettingsViewModel = viewModel(
        key = "nexora_settings_vm_${System.identityHashCode(container)}",
        factory = remember(container) { SettingsViewModelFactory(container) }
    )

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val showFeedback: (String) -> Unit = { msg ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val destinations = remember { NexoraDestination.entries }

    fun navigateTopLevel(target: NexoraDestination) {
        navController.navigate(target.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    NexoraTheme(settings = settings) {
        ProvideNexoraLocale(languageTag = settings.languageTag) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useRail = maxWidth >= 700.dp

                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        if (!useRail) {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface,
                                tonalElevation = 2.dp
                            ) {
                                destinations.forEach { dest ->
                                    val selected = currentDestination?.hierarchy?.any {
                                        it.route == dest.route
                                    } == true
                                    val label = dest.label(hub)
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { navigateTopLevel(dest) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = label
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = label,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.testTag(dest.testTagName)
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useRail) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxHeight()
                            ) {
                                destinations.forEach { dest ->
                                    val selected = currentDestination?.hierarchy?.any {
                                        it.route == dest.route
                                    } == true
                                    val label = dest.label(hub)
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = { navigateTopLevel(dest) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = label
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = label,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.testTag(dest.testTagName)
                                    )
                                }
                            }
                        }

                        NavHost(
                            navController = navController,
                            startDestination = NexoraDestination.DASHBOARD.route,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            composable(NexoraDestination.DASHBOARD.route) {
                                DashboardRoute(
                                    viewModel = dashboardViewModel,
                                    settings = settings,
                                    hubStrings = hub
                                )
                            }
                            composable(NexoraDestination.SALES.route) {
                                SalesHubScreen(
                                    container = container,
                                    settings = settings,
                                    hub = hub,
                                    onFeedback = showFeedback
                                )
                            }
                            composable(NexoraDestination.INVENTORY.route) {
                                InventoryHubScreen(
                                    container = container,
                                    settings = settings,
                                    hub = hub,
                                    onFeedback = showFeedback
                                )
                            }
                            composable(NexoraDestination.FINANCE.route) {
                                FinanceHubScreen(
                                    container = container,
                                    settings = settings,
                                    hub = hub,
                                    onFeedback = showFeedback
                                )
                            }
                            composable(NexoraDestination.TOOLS_SETTINGS.route) {
                                ToolsAndSettingsHubScreen(
                                    container = container,
                                    settingsViewModel = settingsViewModel,
                                    settings = settings,
                                    hub = hub,
                                    onFeedback = showFeedback
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
