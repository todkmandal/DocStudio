package com.docstudio.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.docstudio.app.MainViewModel
import com.docstudio.app.navigation.DocStudioNavigator
import com.docstudio.app.navigation.EditorRoute
import com.docstudio.app.navigation.ExportRoute
import com.docstudio.app.navigation.HomeRoute
import com.docstudio.app.navigation.PrintPreviewRoute
import com.docstudio.app.navigation.SettingsRoute
import com.docstudio.app.navigation.SetupRoute
import com.docstudio.app.navigation.ShopRoute
import com.docstudio.app.navigation.rememberDocStudioNavigationState
import com.docstudio.app.navigation.topLevelDestinations
import com.docstudio.core.datastore.ThemeMode
import com.docstudio.core.designsystem.theme.DocStudioTheme
import com.docstudio.feature.editor.EditorScreen
import com.docstudio.feature.export.ExportScreen
import com.docstudio.feature.home.HomeScreen
import com.docstudio.feature.printpreview.PrintPreviewScreen
import com.docstudio.feature.settings.SettingsScreen
import com.docstudio.feature.settings.SetupScreen
import com.docstudio.feature.shop.ShopScreen

@Composable
fun DocStudioApp(viewModel: MainViewModel = hiltViewModel()) {
    val appPreferences by viewModel.appPreferences.collectAsStateWithLifecycle()
    val themeMode = appPreferences?.themeMode
    val darkTheme = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM, null -> isSystemInDarkTheme()
    }

    DocStudioTheme(darkTheme = darkTheme) {
        val prefs = appPreferences
        when {
            prefs == null -> Box(modifier = Modifier.fillMaxSize())
            !prefs.setupCompleted -> {
                // One-time full-system setup on first launch. "Later" marks it
                // seen so the wizard never blocks the app; it remains in Settings.
                // imePadding keeps the focused text field above the keyboard.
                Box(modifier = Modifier.fillMaxSize().imePadding()) {
                    SetupScreen(
                        onDone = {},
                        onSkip = viewModel::markSetupComplete,
                    )
                }
            }
            else -> MainNavigation()
        }
    }
}

@Composable
private fun MainNavigation() {
    val navigationState = rememberDocStudioNavigationState()
    val navigator = remember(navigationState) { DocStudioNavigator(navigationState) }

    // Detail routes (editor, export, print preview) are full-screen: the
    // bottom navigation bar is only shown while a tab's root is on top.
    val activeStackTop = navigationState.backStacks[navigationState.topLevelRoute]?.lastOrNull()
        ?: navigationState.topLevelRoute
    val showBottomBar = activeStackTop in topLevelDestinations.keys

    val entryProvider: (NavKey) -> NavEntry<NavKey> = entryProvider {
        entry<HomeRoute> {
            HomeScreen(
                onOpenProject = { projectId -> navigator.navigate(EditorRoute(projectId)) },
                onOpenPrint = { projectId ->
                    navigator.navigate(PrintPreviewRoute(projectId = projectId, pageIndex = 0))
                },
                onOpenSetup = { navigator.navigate(SetupRoute) },
            )
        }
        entry<ShopRoute> {
            ShopScreen(
                onOpenPrint = { projectId ->
                    navigator.navigate(PrintPreviewRoute(projectId = projectId, pageIndex = 0))
                },
                onOpenEditor = { projectId -> navigator.navigate(EditorRoute(projectId)) },
            )
        }
        entry<SettingsRoute> {
            SettingsScreen(
                onOpenSetup = { navigator.navigate(SetupRoute) },
            )
        }
        entry<SetupRoute> {
            SetupScreen(
                onDone = { navigator.goBack() },
                onSkip = { navigator.goBack() },
            )
        }
        entry<EditorRoute> { route ->
            EditorScreen(
                projectId = route.projectId,
                onBack = { navigator.goBack() },
                onExport = { pageIndex ->
                    navigator.navigate(ExportRoute(projectId = route.projectId, pageIndex = pageIndex))
                },
                onPrintPreview = { pageIndex ->
                    navigator.navigate(PrintPreviewRoute(projectId = route.projectId, pageIndex = pageIndex))
                },
            )
        }
        entry<ExportRoute> { route ->
            ExportScreen(
                projectId = route.projectId,
                pageIndex = route.pageIndex,
                onBack = { navigator.goBack() },
            )
        }
        entry<PrintPreviewRoute> { route ->
            PrintPreviewScreen(
                projectId = route.projectId,
                pageIndex = route.pageIndex,
                onBack = { navigator.goBack() },
            )
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    topLevelDestinations.forEach { (route, destination) ->
                        NavigationBarItem(
                            selected = navigationState.topLevelRoute == route,
                            onClick = { navigator.navigate(route) },
                            icon = { Icon(destination.icon, contentDescription = destination.label) },
                            label = { Text(destination.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavDisplay(
            entries = navigationState.toDecoratedEntries(entryProvider),
            onBack = { navigator.goBack() },
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(innerPadding),
        )
    }
}
