package com.docstudio.app.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.serialization.NavKeySerializer
import androidx.savedstate.serialization.SavedStateConfiguration
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

@Serializable
data object HomeRoute : NavKey

@Serializable
data object ShopRoute : NavKey

@Serializable
data object SettingsRoute : NavKey

/** One-time full shop setup wizard, also reopenable from Settings. */
@Serializable
data object SetupRoute : NavKey

/** Full-screen editor for one project. */
@Serializable
data class EditorRoute(val projectId: String) : NavKey

/** Export & share screen for a project page. */
@Serializable
data class ExportRoute(val projectId: String, val pageIndex: Int = 0) : NavKey

/** Print preview screen for a project page. */
@Serializable
data class PrintPreviewRoute(val projectId: String, val pageIndex: Int = 0) : NavKey

/** A bottom navigation tab. */
data class TopLevelDestination(
    val route: NavKey,
    val label: String,
    val icon: ImageVector,
)

val topLevelDestinations: Map<NavKey, TopLevelDestination> = mapOf(
    HomeRoute to TopLevelDestination(HomeRoute, "Home", Icons.Rounded.Home),
    ShopRoute to TopLevelDestination(ShopRoute, "Shop", Icons.Rounded.Storefront),
    SettingsRoute to TopLevelDestination(SettingsRoute, "Settings", Icons.Rounded.Settings),
)

/**
 * Explicit polymorphic registration of every [NavKey] used in the app. Required
 * by Navigation 3 so back stacks survive configuration changes and process death.
 */
private val navKeyConfiguration: SavedStateConfiguration = SavedStateConfiguration {
    serializersModule = SerializersModule {
        polymorphic(NavKey::class) {
            subclass(HomeRoute::class, HomeRoute.serializer())
            subclass(ShopRoute::class, ShopRoute.serializer())
            subclass(SettingsRoute::class, SettingsRoute.serializer())
            subclass(SetupRoute::class, SetupRoute.serializer())
            subclass(EditorRoute::class, EditorRoute.serializer())
            subclass(ExportRoute::class, ExportRoute.serializer())
            subclass(PrintPreviewRoute::class, PrintPreviewRoute.serializer())
        }
    }
}

/**
 * Navigation state with one back stack per bottom navigation tab. Each tab
 * keeps its own state while switching, and back always exits through Home.
 */
class DocStudioNavigationState(
    val startRoute: NavKey,
    topLevelRoute: MutableState<NavKey>,
    val backStacks: Map<NavKey, NavBackStack<NavKey>>,
) {
    var topLevelRoute: NavKey by topLevelRoute

    @Composable
    fun toDecoratedEntries(entryProvider: (NavKey) -> NavEntry<NavKey>): List<NavEntry<NavKey>> {
        val decoratedEntries = backStacks.mapValues { (_, stack) ->
            val decorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
                rememberViewModelStoreNavEntryDecorator<NavKey>(),
            )
            rememberDecoratedNavEntries(
                backStack = stack,
                entryDecorators = decorators,
                entryProvider = entryProvider,
            )
        }
        val routesInUse = if (topLevelRoute == startRoute) {
            listOf(startRoute)
        } else {
            listOf(startRoute, topLevelRoute)
        }
        return routesInUse.flatMap { route -> decoratedEntries[route].orEmpty() }
    }
}

@Composable
fun rememberDocStudioNavigationState(
    startRoute: NavKey = HomeRoute,
    topLevelRoutes: Set<NavKey> = topLevelDestinations.keys,
): DocStudioNavigationState {
    val topLevelRoute = rememberNavKey(startRoute)
    val backStacks = topLevelRoutes.associateWith { key ->
        rememberNavBackStack(navKeyConfiguration, key)
    }
    return remember(startRoute, topLevelRoutes) {
        DocStudioNavigationState(
            startRoute = startRoute,
            topLevelRoute = topLevelRoute,
            backStacks = backStacks,
        )
    }
}

class DocStudioNavigator(private val state: DocStudioNavigationState) {

    /** Switches tabs for top-level routes, or pushes a detail route on the active tab. */
    fun navigate(route: NavKey) {
        if (route in state.backStacks.keys) {
            state.topLevelRoute = route
        } else {
            state.backStacks[state.topLevelRoute]?.add(route)
        }
    }

    fun goBack() {
        val currentStack = state.backStacks[state.topLevelRoute] ?: return
        if (currentStack.lastOrNull() == state.topLevelRoute) {
            state.topLevelRoute = state.startRoute
        } else {
            currentStack.removeLastOrNull()
        }
    }
}

@Composable
private fun rememberNavKey(initialKey: NavKey): MutableState<NavKey> =
    rememberSerializable(stateSerializer = NavKeySerializer()) {
        mutableStateOf(initialKey)
    }
