package com.focus.app.ui.device

import android.text.format.Formatter
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AppManagerScreen(manager: AppManagement, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var system by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<ManagedApp?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val apps by produceState(emptyList<ManagedApp>(), reload) { value = manager.apps() }
    val removed by produceState(emptyList<RemovedApp>(), reload) { value = manager.removed() }

    fun act(work: suspend () -> Boolean) {
        busy = true
        scope.launch {
            failed = !runCatching { work() }.getOrDefault(false)
            busy = false
            reload++
        }
    }

    ask?.let { app ->
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(app.label) },
            text = { Text(stringResource(if (app.system) R.string.apps_confirm_system else R.string.apps_confirm_user)) },
            confirmButton = {
                TextButton(onClick = { ask = null; act { manager.remove(app) } }) {
                    Text(stringResource(R.string.apps_remove))
                }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text(stringResource(R.string.kill_cancel)) } },
        )
    }

    FocusScreen(title = stringResource(R.string.manager_title), onBack = onBack, scrollable = false) {
        FocusSearchField(query, { query = it }, stringResource(R.string.manager_search))
        ChipFlow {
            FocusChip(stringResource(R.string.apps_user), !system) { system = false }
            FocusChip(stringResource(R.string.apps_system), system) { system = true }
        }
        if (failed) NoteText(stringResource(R.string.manager_failed))
        LazyColumn {
            items(removed, key = { "r:" + it.packageName }) { app ->
                NavRow(app.label, stringResource(R.string.apps_restore)) { if (!busy) act { manager.restore(app) } }
            }
            items(
                apps.filter { it.system == system && it.label.contains(query, ignoreCase = true) },
                key = { it.packageName },
            ) { app ->
                NavRow(app.label, if (app.locked) stringResource(R.string.apps_locked) else app.packageName) {
                    if (!app.locked && !busy) ask = app
                }
            }
        }
    }
}

@Composable
fun HealthScreen(manager: AppManagement, onBack: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    // Polls only while the screen is visible.
    val health by produceState<DeviceHealth?>(null, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = manager.health()
                delay(2_000)
            }
        }
    }
    fun size(bytes: Long) = Formatter.formatFileSize(context, bytes)
    FocusScreen(title = stringResource(R.string.health_title), onBack = onBack) {
        val h = health ?: return@FocusScreen LoadingSkeleton()
        val yes = stringResource(R.string.health_yes)
        val no = stringResource(R.string.health_no)
        InfoRow(stringResource(R.string.health_storage), "${size(h.storageFree)} / ${size(h.storageTotal)}")
        InfoRow(stringResource(R.string.health_ram), "${size(h.ramFree)} / ${size(h.ramTotal)}")
        InfoRow(stringResource(R.string.health_battery), "${h.batteryPercent}% · ${h.temperatureC} °C")
        InfoRow(stringResource(R.string.health_good), if (h.batteryHealthy) yes else no)
        InfoRow(stringResource(R.string.health_charging), if (h.charging) yes else no)
        InfoRow("Android", "${h.android} · ${h.patch}")
        InfoRow("Device Owner", if (h.owner) yes else no)
        InfoRow("Shizuku", if (h.shizuku) yes else no)
    }
}
