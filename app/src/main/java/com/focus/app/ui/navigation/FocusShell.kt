package com.focus.app.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.focus.app.R
import com.focus.app.ui.FocusDependencies
import com.focus.app.ui.ProfileRoute
import com.focus.app.ui.state.AppViewModel
import com.focus.app.ui.state.SessionDraftViewModel

internal enum class Tab(val route: String, val label: Int, val icon: Int) {
    Home(FocusRoutes.HOME, R.string.tab_home, R.drawable.ic_tab_home),
    Focus(FocusRoutes.FOCUS, R.string.tab_focus, R.drawable.ic_tab_focus),
    Device(FocusRoutes.DEVICE, R.string.tab_device, R.drawable.ic_tab_device),
    Settings(FocusRoutes.SETTINGS, R.string.settings_title, R.drawable.ic_tab_settings),
}

/**
 * Switches tabs. A tab always opens at its root: no stack is saved or restored. Home is the
 * graph's start and always stays at the bottom, so going to it is a pop.
 */
internal fun NavHostController.openTab(route: String) {
    if (route == FocusRoutes.HOME) {
        popBackStack(FocusRoutes.HOME, inclusive = false)
    } else {
        navigate(route) {
            popUpTo(FocusRoutes.HOME)
            launchSingleTop = true
        }
    }
}

/** The four tabs: content above, bottom bar below. */
@Composable
fun FocusShell(
    appViewModel: AppViewModel,
    draftViewModel: SessionDraftViewModel,
    dependencies: FocusDependencies,
    openProfile: ProfileRoute? = null,
    onProfileOpened: () -> Unit = {},
) {
    val navController = rememberNavController()
    var selected by rememberSaveable { mutableStateOf(Tab.Home) }
    // Only tab roots move the highlight; screens pushed on a tab leave it where it is.
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, destination, _ ->
            Tab.entries.firstOrNull { it.route == destination.route }?.let { selected = it }
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Column(Modifier.fillMaxSize()) {
        FocusNavHost(
            appViewModel = appViewModel,
            draftViewModel = draftViewModel,
            dependencies = dependencies,
            navController = navController,
            // The bar below already covers the navigation inset.
            modifier = Modifier.weight(1f).then(
                if (keyboardOpen) Modifier else Modifier.consumeWindowInsets(WindowInsets.navigationBars),
            ),
        )
        if (!keyboardOpen) {
            // Material's bar is 80dp. This one is 64dp, plus room for a larger font and the system inset.
            val barHeight = 64.dp +
                16.dp * (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f) +
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            NavigationBar(
                modifier = Modifier.height(barHeight),
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                Tab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = tab == selected,
                        onClick = {
                            if (tab == selected) {
                                navController.popBackStack(tab.route, inclusive = false)
                            } else {
                                selected = tab
                                navController.openTab(tab.route)
                            }
                        },
                        icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                        label = { Text(stringResource(tab.label)) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primary,
                            selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
        }
    }

    // Placed after the NavHost, so its graph exists by the time this runs.
    LaunchedEffect(openProfile) {
        val route = openProfile ?: return@LaunchedEffect
        navController.openTab(FocusRoutes.DEVICE)
        navController.navigate(
            if (route.dashboard) "profile_dashboard/${route.userId}" else "profiles/${route.userId}",
        )
        onProfileOpened()
    }
}
