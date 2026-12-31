package com.focus.app.ui.profiles

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import kotlinx.coroutines.CancellationException

/** Entry point of everything about users and profiles. */
@Composable
fun ProfileManagerScreen(onOpen: (String) -> Unit, onBack: () -> Unit) {
    FocusScreen(title = stringResource(R.string.pm_title), onBack = onBack) {
        NavRow(stringResource(R.string.profiles_title), stringResource(R.string.pm_profiles_note)) { onOpen("profiles") }
        NavRow(stringResource(R.string.pm_apps), stringResource(R.string.pm_apps_note)) { onOpen("app_manager") }
        NavRow(stringResource(R.string.pm_shortcuts), null) { onOpen("shortcuts") }
        NavRow(stringResource(R.string.oem_title), null) { onOpen("oem") }
        NavRow(stringResource(R.string.pm_caps), null) { onOpen("capabilities") }
    }
}

/** One row per profile, leading to its apps. */
@Composable
fun AppManagerScreen(profiles: Profiles, onOpenApps: (Int) -> Unit, onBack: () -> Unit, title: Int = R.string.pm_apps) {
    var tick by remember { mutableIntStateOf(0) }
    var listing by remember { mutableStateOf<ProfileListing?>(null) }
    var loading by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) { profiles.changes().collect { tick++ } }
    LaunchedEffect(tick) {
        loading = true
        listing = try {
            profiles.list()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProfileListing(emptyList(), complete = false, error = e.message ?: e.javaClass.simpleName)
        }
        loading = false
    }
    FocusScreen(title = stringResource(title), onBack = onBack) {
        // Only before the first answer: a later reload keeps the page as it is, so nothing jumps.
        if (loading && listing == null) NoteText(stringResource(R.string.profiles_loading))
        listing?.let { list ->
            list.error?.let { NoteText(stringResource(R.string.profiles_list_error, it)) }
            if (!list.complete) NoteText(stringResource(R.string.profiles_partial))
            list.profiles.forEach { profile ->
                val name = profile.name ?: stringResource(R.string.profiles_unnamed, profile.userId)
                NavRow(name, stringResource(R.string.pm_user, profile.userId)) { onOpenApps(profile.userId) }
            }
        }
        SecondaryButton(stringResource(R.string.profiles_refresh), { tick++ })
    }
}

/** What this install can do right now. Read again on every resume. */
@Composable
fun CapabilitiesScreen(
    profiles: Profiles,
    switching: ProfileSwitching,
    apps: ProfileApps,
    shortcuts: ProfileShortcuts,
    onOpenGuide: () -> Unit,
    onBack: () -> Unit,
) {
    var tick by remember { mutableIntStateOf(0) }
    var checked by remember { mutableStateOf<List<Pair<ProfileInfo, AppList>>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { apps.close() } }
    LaunchedEffect(tick) {
        var error: String? = null
        checked = guarded({ error = it; emptyList() }) {
            profiles.list().profiles.map { profile ->
                profile to guarded({ AppList(emptyList(), false, AppsProblem.Unreadable) }) { apps.list(profile.userId) }
            }
        }
        failure = error
    }
    var caps by remember { mutableStateOf(profiles.capabilities()) }
    LifecycleResumeEffect(Unit) {
        caps = profiles.capabilities()
        tick++
        onPauseOrDispose { }
    }
    FocusScreen(title = stringResource(R.string.pm_caps), onBack = onBack) {
        listOf(
            R.string.pm_cap_list to caps.listAllUsers,
            R.string.pm_cap_full to caps.createFullUser,
            R.string.pm_cap_managed to caps.createManagedProfile,
            R.string.pm_cap_clone to caps.createCloneProfile,
            R.string.pm_cap_remove to caps.removeUser,
        ).forEach { (label, status) -> InfoRow(stringResource(label), stringResource(statusName(status))) }
        InfoRow(
            stringResource(R.string.pm_cap_shortcut),
            stringResource(if (shortcuts.supported) R.string.profiles_cap_available else R.string.profiles_cap_unsupported),
        )
        if (checked == null) NoteText(stringResource(R.string.profiles_loading))
        failure?.let { NoteText(stringResource(R.string.profiles_failed, it)) }
        checked?.forEach { (profile, list) ->
            SectionLabel(profile.name ?: stringResource(R.string.profiles_unnamed, profile.userId))
            if (!profile.isCurrent) {
                InfoRow(stringResource(R.string.pm_cap_switch), stringResource(statusName(switching.capability(profile))))
            }
            val problem = list.problem
            if (problem != null) {
                NoteText(stringResource(problemName(problem)))
            } else {
                listOf(
                    R.string.pm_cap_query to true,
                    R.string.pm_cap_info to true,
                    R.string.pm_cap_launch to list.launchable,
                    R.string.pm_cap_install to list.manageable,
                    R.string.pm_cap_uninstall to list.manageable,
                ).forEach { (label, can) ->
                    InfoRow(stringResource(label), stringResource(if (can) R.string.pm_yes else R.string.pm_no))
                }
            }
        }
        SecondaryButton(stringResource(R.string.pm_retry), { tick++ }, enabled = checked != null)
        SecondaryButton(stringResource(R.string.guide_title), onOpenGuide)
    }
}
