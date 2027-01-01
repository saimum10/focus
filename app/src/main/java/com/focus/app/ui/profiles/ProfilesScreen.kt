package com.focus.app.ui.profiles

import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * All users and profiles, with switch, create, delete and shortcuts. What the device refuses is shown as
 * such. With [focusUserId] it is the dashboard of that one profile.
 */
@Composable
fun ProfilesScreen(
    profiles: Profiles,
    switching: ProfileSwitching,
    shortcuts: ProfileShortcuts,
    sessionIdle: Boolean,
    onOpenGuide: () -> Unit,
    onOpenApps: (Int) -> Unit,
    onBack: () -> Unit,
    focusUserId: Int? = null,
    onOpenOem: (() -> Unit)? = null,
    onOpenDetails: ((Int) -> Unit)? = null,
    onRename: (Long, String) -> Unit = { _, _ -> },
) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var listing by remember { mutableStateOf<ProfileListing?>(null) }
    var caps by remember { mutableStateOf(profiles.capabilities()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ProfileResult?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf(NewProfileType.FullUser) }
    var deleting by remember { mutableStateOf<ProfileInfo?>(null) }
    var renaming by remember { mutableStateOf<ProfileInfo?>(null) }
    // The user id it was for, so the answer shows on that card.
    var switched by remember { mutableStateOf<Pair<Int, SwitchResult>?>(null) }
    var shortcutFor by remember { mutableStateOf<ProfileInfo?>(null) }
    // The switch waiting for a yes.
    var confirming by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pinned by remember { mutableStateOf<Pair<Int, PinResult>?>(null) }

    fun pin(kind: ShortcutKind, userId: Int, serial: Long?, label: String, longLabel: String) {
        shortcutFor = null
        pinned = null
        scope.launch { pinned = userId to guarded({ PinResult.Failed }) { shortcuts.pin(kind, userId, serial, label, longLabel) } }
    }

    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) { profiles.changes().collect { tick++ } }
    LaunchedEffect(tick) {
        loading = true
        caps = profiles.capabilities()
        listing = try {
            profiles.list()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProfileListing(emptyList(), complete = false, error = e.message ?: e.javaClass.simpleName)
        }
        loading = false
    }

    fun switchTo(userId: Int, work: suspend () -> SwitchResult) {
        busy = true
        result = null
        switched = null
        scope.launch {
            val outcome = guarded({ SwitchResult.Failed(it) }) { work() }
            busy = false
            if (outcome == SwitchResult.ProfileReady) {
                onOpenApps(userId)
            } else {
                switched = userId to outcome
                tick++
            }
        }
    }

    fun perform(work: suspend () -> ProfileResult) {
        busy = true
        result = null
        switched = null
        scope.launch {
            result = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProfileResult.Failed(e.message ?: e.javaClass.simpleName)
            }
            busy = false
            tick++
        }
    }

    confirming?.let { proceed ->
        SwitchConfirmDialog(
            onConfirm = {
                confirming = null
                proceed()
            },
            onDismiss = { confirming = null },
        )
    }

    val title = if (focusUserId == null) R.string.profiles_title else R.string.profile_dashboard_title
    FocusScreen(
        title = stringResource(title),
        onBack = onBack,
        onRefresh = { tick++ },
        refreshEnabled = !busy,
    ) {
        // Only before the first answer: a later reload keeps the page as it is, so nothing jumps.
        if (loading && listing == null) NoteText(stringResource(R.string.profiles_loading))
        if (busy) NoteText(stringResource(R.string.profiles_working))
        result?.let { NoteText(resultText(it)) }
        listing?.let { list ->
            list.error?.let {
                NoteText(stringResource(R.string.profiles_list_error, it))
                SecondaryButton(stringResource(R.string.pm_retry), { tick++ }, enabled = !busy)
            }
            if (!list.complete) {
                NoteText(stringResource(R.string.profiles_partial))
                SecondaryButton(stringResource(R.string.guide_title), onOpenGuide)
            }
            if (!sessionIdle) NoteText(stringResource(R.string.profile_switch_session))
            // Inside another user the main user is often not listed, so the way back gets its own button.
            val canReturn = remember(list, tick) { switching.canReturnToMain() }
            if (focusUserId == null && canReturn && list.profiles.none { it.userId == 0 }) {
                PrimaryButton(
                    stringResource(R.string.profile_switch_main),
                    { confirming = { switchTo(0) { switching.returnToMain() } } },
                    enabled = !busy,
                )
                switched?.takeIf { it.first == 0 }?.let { NoteText(switchText(it.second)) }
                // Pinned on this user's own home screen: the way back without opening fOCUS first.
                val main = stringResource(R.string.shortcut_main_user)
                val mainLong = stringResource(R.string.shortcut_switch_long, main, 0)
                SecondaryButton(
                    stringResource(R.string.shortcut_add_main),
                    { pin(ShortcutKind.Switch, 0, null, main, mainLong) },
                    enabled = !busy && shortcuts.supported,
                )
                pinned?.takeIf { it.first == 0 }?.let { NoteText(stringResource(pinName(it.second))) }
            }
            val switchable = remember(list, tick) { list.profiles.associate { it.userId to switching.capability(it) } }
            val visible = list.profiles.filter { focusUserId == null || it.userId == focusUserId }
            if (focusUserId != null && visible.isEmpty() && !loading) {
                NoteText(stringResource(R.string.profile_switch_gone))
            }
            visible.forEach { profile ->
                SectionCard(profile.name ?: stringResource(R.string.profiles_unnamed, profile.userId)) {
                    if (profile.type == ProfileType.Clone) CloneBadge()
                    if (profile.isCurrent) NoteText(stringResource(R.string.profiles_current))
                    InfoRow(stringResource(R.string.profiles_user_id), profile.userId.toString())
                    InfoRow(stringResource(R.string.profiles_type), stringResource(typeName(profile.type)))
                    val running = when (profile.state) {
                        ProfileState.Unlocked, ProfileState.Locked -> R.string.pm_yes
                        ProfileState.Stopped -> R.string.pm_no
                        ProfileState.Unknown -> R.string.profiles_unknown
                    }
                    val unlocked = when (profile.state) {
                        ProfileState.Unlocked -> R.string.pm_yes
                        ProfileState.Locked, ProfileState.Stopped -> R.string.pm_no
                        ProfileState.Unknown -> R.string.profiles_unknown
                    }
                    InfoRow(stringResource(R.string.pm_running), stringResource(running))
                    InfoRow(stringResource(R.string.pm_unlocked), stringResource(unlocked))
                    if (focusUserId == null && onOpenDetails != null) {
                        SecondaryButton(stringResource(R.string.pm_details), { onOpenDetails(profile.userId) })
                    }
                    InfoRow(stringResource(R.string.profiles_apps), appCount(profile))
                    profile.parentId?.let { InfoRow(stringResource(R.string.profiles_parent), it.toString()) }
                    if (!profile.isCurrent) {
                        val kind = profile.type.switchKind
                        val status = switchable[profile.userId] ?: CapabilityStatus.UNKNOWN
                        if (kind == null) {
                            NoteText(stringResource(R.string.profile_switch_unknown))
                        } else {
                            PrimaryButton(
                                stringResource(R.string.profile_switch),
                                {
                                    confirming = {
                                        switchTo(profile.userId) { switching.switch(profile.userId, profile.serial) }
                                    }
                                },
                                // The way back to the main user stays open during a session.
                                enabled = !busy && status == CapabilityStatus.AVAILABLE &&
                                    (sessionIdle || profile.userId == 0),
                            )
                            if (status != CapabilityStatus.AVAILABLE) NoteText(stringResource(statusName(status)))
                            if (kind == SwitchKind.CloneProfile) NoteText(stringResource(R.string.profile_switch_clone_note))
                            if (kind == SwitchKind.WorkProfile) NoteText(stringResource(R.string.profile_switch_work_note))
                        }
                        switched?.takeIf { it.first == profile.userId }?.let { NoteText(switchText(it.second)) }
                    }
                    if (profile.canStop) {
                        SecondaryButton(
                            stringResource(R.string.profiles_stop),
                            { perform { profiles.stop(profile.serial) } },
                            enabled = !busy,
                        )
                    }
                    SecondaryButton(stringResource(R.string.profile_apps_open), { onOpenApps(profile.userId) }, enabled = !busy)
                    SecondaryButton(
                        stringResource(R.string.shortcut_add),
                        { shortcutFor = profile },
                        enabled = !busy && shortcuts.supported && profile.serial >= 0,
                    )
                    if (!shortcuts.supported) NoteText(stringResource(R.string.shortcut_unsupported))
                    pinned?.takeIf { it.first == profile.userId }?.let { NoteText(stringResource(pinName(it.second))) }
                    if (profile.type == ProfileType.Clone) NoteText(stringResource(R.string.profiles_clone_note))
                    // Managing happens on the full list only, not on the one-profile dashboard.
                    if (focusUserId == null && profile.type == ProfileType.FullUser && profile.userId != 0 && profile.serial >= 0) {
                        SecondaryButton(stringResource(R.string.pm_rename), { renaming = profile }, enabled = !busy)
                    }
                    if (focusUserId == null && profile.canDelete) {
                        SecondaryButton(
                            stringResource(R.string.profiles_delete),
                            { deleting = profile },
                            enabled = sessionIdle && !busy && caps.removeUser == CapabilityStatus.AVAILABLE,
                        )
                    }
                }
            }
        }

        // The dashboard of one profile ends here.
        if (focusUserId != null) return@FocusScreen

        onOpenOem?.let { SecondaryButton(stringResource(R.string.oem_title), it) }

        SectionLabel(stringResource(R.string.profiles_create_heading))
        if (!sessionIdle) NoteText(stringResource(R.string.space_blocked))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(30) },
            label = { Text(stringResource(R.string.profiles_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        NewProfileType.entries.forEach {
            SelectableRow(
                title = stringResource(newTypeName(it)),
                supporting = stringResource(statusName(caps.create(it))),
                selected = type == it,
                onClick = { type = it },
            )
        }
        if (type == NewProfileType.Managed) NoteText(stringResource(R.string.profiles_managed_note))
        PrimaryButton(
            stringResource(R.string.profiles_create),
            {
                val wanted = name
                val kind = type
                perform { profiles.create(kind, wanted).also { if (it == ProfileResult.Done) name = "" } }
            },
            enabled = sessionIdle && !busy && name.isNotBlank() && caps.create(type) == CapabilityStatus.AVAILABLE,
        )
    }

    shortcutFor?.let { profile ->
        val name = profile.name ?: stringResource(R.string.profiles_unnamed, profile.userId)
        // Switching to the profile already on screen would do nothing.
        val switchChoice = if (!profile.isCurrent && profile.type.switchKind != null) {
            ShortcutChoice(ShortcutKind.Switch, R.string.shortcut_switch, name,
                stringResource(R.string.shortcut_switch_long, name, profile.userId))
        } else {
            null
        }
        val choices = listOfNotNull(
            switchChoice,
            ShortcutChoice(ShortcutKind.Apps, R.string.shortcut_apps,
                stringResource(R.string.shortcut_apps_label, name),
                stringResource(R.string.shortcut_apps_long, name, profile.userId)),
            ShortcutChoice(ShortcutKind.Dashboard, R.string.shortcut_dashboard,
                stringResource(R.string.shortcut_dashboard_label, name),
                stringResource(R.string.shortcut_dashboard_long, name, profile.userId)),
        )
        AlertDialog(
            onDismissRequest = { shortcutFor = null },
            title = { Text(stringResource(R.string.shortcut_add)) },
            text = {
                Column {
                    NoteText(stringResource(R.string.shortcut_this_user_only))
                    choices.forEach { choice ->
                        TextButton(onClick = {
                            pin(choice.kind, profile.userId, profile.serial, choice.label, choice.longLabel)
                        }) { Text(stringResource(choice.title)) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { shortcutFor = null }) { Text(stringResource(R.string.kill_cancel)) }
            },
        )
    }

    renaming?.let { profile ->
        var typed by remember(profile.serial) { mutableStateOf(profile.name.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.pm_rename)) },
            text = {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(30) },
                    label = { Text(stringResource(R.string.profiles_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(enabled = typed.isNotBlank(), onClick = {
                    renaming = null
                    onRename(profile.serial, typed)
                    tick++
                }) { Text(stringResource(R.string.pm_rename)) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }

    deleting?.let { profile ->
        // Deleting erases everything in the user, so its id always has to be typed.
        var typed by remember(profile.serial) { mutableStateOf("") }
        val confirmed = typed.trim() == profile.userId.toString()
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.profiles_delete_title)) },
            text = {
                val label = profile.name ?: stringResource(R.string.profiles_unnamed, profile.userId)
                Column {
                    Text(stringResource(R.string.profiles_delete_body, label, profile.userId))
                    val warning = if (profile.isManagedByFocus) R.string.pm_delete_type else R.string.pm_delete_foreign
                    // Passed as text so the digits match what has to be typed in every locale.
                    NoteText(stringResource(warning, profile.userId.toString()))
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        label = { Text(stringResource(R.string.profiles_user_id)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = confirmed, onClick = {
                    deleting = null
                    perform { profiles.delete(profile.serial) }
                }) { Text(stringResource(R.string.space_delete_action)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }
}

private class ShortcutChoice(val kind: ShortcutKind, @StringRes val title: Int, val label: String, val longLabel: String)

@StringRes
internal fun pinName(result: PinResult) = when (result) {
    PinResult.Requested -> R.string.shortcut_requested
    PinResult.AlreadyPinned -> R.string.shortcut_already
    PinResult.Unsupported -> R.string.shortcut_unsupported
    PinResult.UnknownProfile -> R.string.shortcut_unknown_profile
    PinResult.Failed -> R.string.shortcut_failed
}

@Composable
private fun appCount(profile: ProfileInfo): String {
    val all = profile.appCount ?: return stringResource(R.string.profiles_unknown)
    val added = profile.userAppCount ?: return stringResource(R.string.profiles_apps_launchable, all)
    return stringResource(R.string.profiles_apps_installed, all, added)
}

@Composable
private fun resultText(result: ProfileResult): String = when (result) {
    ProfileResult.Done -> stringResource(R.string.profiles_done)
    ProfileResult.Unconfirmed -> stringResource(R.string.profiles_unconfirmed)
    ProfileResult.SessionRunning -> stringResource(R.string.space_blocked)
    ProfileResult.InvalidName -> stringResource(R.string.profiles_bad_name)
    ProfileResult.NotAllowed -> stringResource(R.string.profiles_not_allowed)
    is ProfileResult.Unavailable -> stringResource(statusName(result.status))
    is ProfileResult.Failed -> stringResource(R.string.profiles_failed, result.reason)
}

@Composable
internal fun switchText(result: SwitchResult): String = when (result) {
    SwitchResult.Switched -> stringResource(R.string.profile_switch_done)
    SwitchResult.Requested -> stringResource(R.string.profile_switch_requested)
    // Never shown: a ready profile opens its apps instead.
    SwitchResult.ProfileReady -> stringResource(R.string.profiles_done)
    SwitchResult.AlreadyCurrent -> stringResource(R.string.profiles_current)
    SwitchResult.SessionRunning -> stringResource(R.string.profile_switch_session)
    SwitchResult.LimitReached -> stringResource(R.string.profile_apps_launch_limit)
    SwitchResult.NotFound -> stringResource(R.string.profile_switch_gone)
    SwitchResult.NotSupported -> stringResource(R.string.profile_switch_unknown)
    SwitchResult.SeparateUser -> stringResource(R.string.profile_switch_separate)
    SwitchResult.NeedsSystemToggle -> stringResource(R.string.profile_switch_toggle)
    SwitchResult.NotStarted -> stringResource(R.string.profile_switch_not_started)
    SwitchResult.Locked -> stringResource(R.string.profile_apps_launch_locked)
    is SwitchResult.Unavailable -> stringResource(statusName(result.status))
    is SwitchResult.Failed -> stringResource(R.string.profiles_failed, result.reason)
}

@StringRes
private fun typeName(type: ProfileType) = when (type) {
    ProfileType.Owner -> R.string.profiles_type_owner
    ProfileType.FullUser -> R.string.profiles_type_full
    ProfileType.Managed -> R.string.profiles_type_managed
    ProfileType.Clone -> R.string.profiles_type_clone
    ProfileType.Other -> R.string.profiles_type_other
    ProfileType.Unknown -> R.string.profiles_unknown
}

@StringRes
private fun newTypeName(type: NewProfileType) = when (type) {
    NewProfileType.FullUser -> R.string.profiles_type_full
    NewProfileType.Managed -> R.string.profiles_type_managed
    NewProfileType.Clone -> R.string.profiles_type_clone
}

@StringRes
internal fun statusName(status: CapabilityStatus) = when (status) {
    CapabilityStatus.AVAILABLE -> R.string.profiles_cap_available
    CapabilityStatus.REQUIRES_DEVICE_OWNER -> R.string.profiles_cap_owner
    CapabilityStatus.REQUIRES_PRIVILEGED_PERMISSION -> R.string.profiles_cap_shizuku
    CapabilityStatus.REQUIRES_OEM_API -> R.string.profiles_cap_oem
    CapabilityStatus.UNSUPPORTED -> R.string.profiles_cap_unsupported
    CapabilityStatus.UNKNOWN -> R.string.profiles_unknown
}
