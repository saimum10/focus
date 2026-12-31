package com.focus.app.ui

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.focus.app.domain.Appearance
import com.focus.app.domain.ThemeMode
import com.focus.app.ui.navigation.FocusShell
import com.focus.app.ui.onboarding.OnboardingScreen
import com.focus.app.ui.state.AppViewModel
import com.focus.app.ui.state.SessionDraftViewModel
import com.focus.app.ui.theme.FocusTheme

/** Root composable: theme, background, state holders, navigation. */
@Composable
fun FocusApp(
    dependencies: FocusDependencies,
    openProfile: ProfileRoute? = null,
    onProfileOpened: () -> Unit = {},
    // Set only inside a user fOCUS made.
    returnToMain: (() -> Unit)? = null,
) {
    val stored by dependencies.appearance.appearance.collectAsStateWithLifecycle<Appearance?>(null)
    // Wait for the saved theme so the default one never flashes first.
    val appearance = stored ?: return
    val dark = when (appearance.theme) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    // Status and navigation bar icons follow the chosen theme, not only the system's.
    val activity = LocalActivity.current as? ComponentActivity
    LaunchedEffect(activity, dark) {
        val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
        activity?.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
    FocusTheme(darkTheme = dark, accent = appearance.accent, compact = appearance.compact) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            val appViewModel: AppViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { AppViewModel(dependencies.onboarding, dependencies.sessions) }
                },
            )
            val draftViewModel: SessionDraftViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { SessionDraftViewModel(dependencies.appSelection, createSavedStateHandle()) }
                },
            )
            val onboardingCompleted by appViewModel.onboardingCompleted.collectAsStateWithLifecycle()
            // Lets the person in even if saving the flag fails.
            var introDone by rememberSaveable { mutableStateOf(false) }

            // Every time the app comes to the foreground: end an expired session, re-check
            // restrictions and start a due schedule. Cheap and safe to repeat.
            LifecycleResumeEffect(Unit) {
                appViewModel.reconcile()
                onPauseOrDispose { }
            }

            var openAll by rememberSaveable { mutableStateOf(false) }

            when {
                // A home screen shortcut still goes to the screen it names.
                returnToMain != null && !openAll && openProfile == null ->
                    SecondSpaceHome(returnToMain, onOpenAll = { openAll = true })
                // Wait for the stored flag so returning users never see the intro flash by.
                onboardingCompleted == null -> Unit
                onboardingCompleted == true || introDone ->
                    FocusShell(appViewModel, draftViewModel, dependencies, openProfile, onProfileOpened)
                else -> OnboardingScreen(
                    onFinish = {
                        introDone = true
                        appViewModel.completeOnboarding()
                    },
                )
            }
        }
    }
}
