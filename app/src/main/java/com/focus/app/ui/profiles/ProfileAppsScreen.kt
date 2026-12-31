package com.focus.app.ui.profiles

import android.graphics.BitmapFactory
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/** The apps of one user. Changes are offered only where fOCUS owns that user, opening only in this profile group. */
@Composable
fun ProfileAppsScreen(
    userId: Int,
    profileApps: ProfileApps,
    shortcuts: ProfileShortcuts,
    sessionIdle: Boolean,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf<AppList?>(null) }
    var candidates by remember { mutableStateOf(emptyList<ProfileApp>()) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(AppFilter.All) }
    // True only while an action the person asked for is running.
    var busy by remember { mutableStateOf(false) }
    // Which view (installed or addable) has been read. A reload of the same view stays silent.
    var loadedFor by remember { mutableStateOf<Boolean?>(null) }
    var result by remember { mutableStateOf<ActionResult?>(null) }
    var launchFailure by remember { mutableStateOf<Pair<String, LaunchResult>?>(null) }
    var opening by remember { mutableStateOf(false) }
    var pinned by remember { mutableStateOf<Pair<String, PinResult>?>(null) }
    val canPin = remember { shortcuts.supported }
    var pending by remember { mutableStateOf<Pair<ProfileApp, ProfileAppAction>?>(null) }

    DisposableEffect(Unit) { onDispose { profileApps.close() } }
    // A profile may have been unlocked, or an app cloned, while this screen was not in front.
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    // Several events arrive for one install: wait for them to settle.
    LaunchedEffect(Unit) {
        profileApps.changes().conflate().collect {
            delay(500)
            tick++
        }
    }
    LaunchedEffect(tick, adding) {
        list = guarded({ AppList(emptyList(), false, AppsProblem.Unreadable) }) { profileApps.list(userId) }
        candidates = if (adding) guarded({ emptyList<ProfileApp>() }) { profileApps.installable(userId) } else emptyList()
        loadedFor = adding
    }

    val manageable = list?.manageable == true
    val shown = (if (adding) candidates else list?.apps.orEmpty()).matching(query, filter)
    val working = busy || loadedFor != adding
    val canChange = sessionIdle && !working

    FocusScreen(title = stringResource(R.string.profile_apps_title, userId), onBack = onBack, scrollable = false) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.profile_apps_search)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppFilter.entries.forEach {
                FilterChip(selected = filter == it, onClick = { filter = it }, label = { Text(stringResource(filterName(it))) })
            }
        }
        Row {
            TextButton(onClick = { result = null; launchFailure = null; pinned = null; tick++ }, enabled = !working) { Text(stringResource(R.string.profiles_refresh)) }
            if (manageable) {
                TextButton(onClick = { adding = !adding }, enabled = !working) {
                    Text(stringResource(if (adding) R.string.profile_apps_installed else R.string.profile_apps_add))
                }
            }
        }
        if (working) NoteText(stringResource(R.string.profiles_working))
        if (!sessionIdle) NoteText(stringResource(R.string.profile_apps_session))
        result?.let { NoteText(stringResource(resultName(it))) }
        launchFailure?.let { (label, reason) ->
            NoteText(stringResource(R.string.profile_apps_launch_failed, label, stringResource(launchName(reason))))
        }
        pinned?.let { (label, outcome) ->
            NoteText(stringResource(R.string.shortcut_app_result, label, stringResource(pinName(outcome))))
        }
        list?.let { current ->
            if (current.clone) {
                CloneBadge()
                NoteText(stringResource(R.string.profile_apps_clone_note))
            }
            val problem = current.problem
            if (problem != null) {
                NoteText(stringResource(problemName(problem)))
            } else {
                if (!current.manageable) {
                    NoteText(
                        stringResource(
                            if (current.launchable) R.string.profile_apps_open_only else R.string.profile_apps_read_only,
                        ),
                    )
                }
                if (!current.launchable) NoteText(stringResource(R.string.profile_apps_launch_separate))
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(shown, key = { it.key }) { item ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppPicture(profileApps, userId, item.packageName)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.label, style = MaterialTheme.typography.titleMedium)
                            if (list?.clone == true) {
                                CloneBadge()
                                if (item.packageName in list?.alsoHere.orEmpty()) {
                                    Text(
                                        stringResource(R.string.profile_apps_also_here),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            Text(item.packageName, style = MaterialTheme.typography.bodySmall)
                            Text(
                                stringResource(
                                    R.string.profile_apps_meta,
                                    userId,
                                    stringResource(if (item.enabled) R.string.profile_apps_enabled else R.string.profile_apps_disabled),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (adding) {
                        TextButton(onClick = { pending = item to ProfileAppAction.Install }, enabled = canChange) {
                            Text(stringResource(R.string.profile_apps_install))
                        }
                    } else {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            if (list?.launchable == true && item.hasLauncher) {
                                TextButton(
                                    onClick = {
                                        opening = true
                                        launchFailure = null
                                        scope.launch {
                                            val outcome = guarded({ LaunchResult.Failed }) { profileApps.launch(userId, item.packageName, item.activity) }
                                            if (outcome != LaunchResult.Started) launchFailure = item.label to outcome
                                            opening = false
                                        }
                                    },
                                    enabled = !working && !opening,
                                ) { Text(stringResource(R.string.profile_apps_launch)) }
                                if (canPin) {
                                    val label = stringResource(R.string.shortcut_app_label, item.label, userId)
                                    val longLabel = stringResource(R.string.shortcut_app_long, item.label, userId)
                                    TextButton(
                                        onClick = {
                                            pinned = null
                                            scope.launch {
                                                pinned = item.label to guarded({ PinResult.Failed }) { shortcuts.pin(
                                                    ShortcutKind.App, userId, null, label, longLabel,
                                                    item.packageName, item.activity,
                                                    profileApps.icon(userId, item.packageName),
                                                ) }
                                            }
                                        },
                                        enabled = !working,
                                    ) { Text(stringResource(R.string.shortcut_add_short)) }
                                }
                            }
                            if (manageable && !item.protected) {
                                val toggle = if (item.enabled) ProfileAppAction.Disable else ProfileAppAction.Enable
                                TextButton(onClick = { pending = item to toggle }, enabled = canChange) {
                                    Text(stringResource(actionName(toggle)))
                                }
                                if (!item.system) {
                                    TextButton(
                                        onClick = { pending = item to ProfileAppAction.Uninstall },
                                        enabled = canChange,
                                    ) { Text(stringResource(R.string.profile_apps_uninstall)) }
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    pending?.let { (item, action) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(actionName(action))) },
            text = { Text(stringResource(R.string.profile_apps_confirm, item.label, item.packageName, userId)) },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    busy = true
                    result = null
                    scope.launch {
                        result = guarded({ ActionResult.Failed }) { profileApps.act(userId, item.packageName, action) }
                        busy = false
                        tick++
                    }
                }) { Text(stringResource(actionName(action))) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }
}

@Composable
private fun AppPicture(profileApps: ProfileApps, userId: Int, packageName: String) {
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, userId, packageName) {
        value = profileApps.icon(userId, packageName)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }
    val shown = image
    if (shown != null) Image(shown, contentDescription = null, Modifier.size(40.dp)) else Spacer(Modifier.size(40.dp))
}

@StringRes
private fun filterName(filter: AppFilter) = when (filter) {
    AppFilter.All -> R.string.profile_apps_all
    AppFilter.User -> R.string.profile_apps_user
    AppFilter.System -> R.string.profile_apps_system
    AppFilter.Disabled -> R.string.profile_apps_disabled
}

@StringRes
private fun actionName(action: ProfileAppAction) = when (action) {
    ProfileAppAction.Install -> R.string.profile_apps_install
    ProfileAppAction.Uninstall -> R.string.profile_apps_uninstall
    ProfileAppAction.Enable -> R.string.profile_apps_enable
    ProfileAppAction.Disable -> R.string.profile_apps_disable
}

@StringRes
private fun resultName(result: ActionResult) = when (result) {
    ActionResult.Done -> R.string.profiles_done
    ActionResult.SessionRunning -> R.string.profile_apps_session
    ActionResult.NotConnected -> R.string.profile_apps_not_connected
    ActionResult.Protected -> R.string.profile_apps_protected
    ActionResult.Failed -> R.string.profile_apps_failed
}

@StringRes
internal fun launchName(result: LaunchResult) = when (result) {
    // Never shown: a launch that started has nothing to explain.
    LaunchResult.Started -> R.string.profiles_done
    LaunchResult.SessionRunning -> R.string.profile_apps_launch_session
    LaunchResult.LimitReached -> R.string.profile_apps_launch_limit
    LaunchResult.SeparateUser -> R.string.profile_apps_launch_separate
    LaunchResult.ProfilePaused -> R.string.profile_apps_launch_paused
    LaunchResult.ProfileStopped -> R.string.profile_apps_launch_stopped
    LaunchResult.ProfileLocked -> R.string.profile_apps_launch_locked
    LaunchResult.NotInstalled -> R.string.profile_apps_launch_missing
    LaunchResult.Disabled -> R.string.profile_apps_launch_disabled
    LaunchResult.NoActivity -> R.string.profile_apps_launch_no_activity
    LaunchResult.NotAllowed -> R.string.profile_apps_launch_not_allowed
    LaunchResult.Failed -> R.string.profile_apps_failed
}

@StringRes
internal fun problemName(problem: AppsProblem) = when (problem) {
    AppsProblem.NeedsDeviceOwner -> R.string.profile_apps_need_owner
    AppsProblem.NotConnected -> R.string.profile_apps_not_connected
    AppsProblem.Unreadable -> R.string.profile_apps_failed
    AppsProblem.ProfileStopped -> R.string.profile_apps_launch_stopped
    AppsProblem.ProfileLocked -> R.string.profile_apps_launch_locked
}
