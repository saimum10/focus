package com.focus.app.ui.device

import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.focus.app.R
import com.focus.app.domain.*
import com.focus.app.ui.components.*
import com.focus.app.ui.format.formatDurationMillis
import com.focus.app.ui.recovery.PinField
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class PinAction { Pause, EndLock }

private fun WebProblem.textRes() = when (this) {
    WebProblem.DnsHostNotServing -> R.string.web_problem_host
    WebProblem.DnsFailed -> R.string.web_problem_dns
    WebProblem.DnsChangedOutside -> R.string.web_problem_changed
    WebProblem.Restriction -> R.string.web_problem_restriction
    WebProblem.ChromeMissing -> R.string.web_problem_chrome_missing
    WebProblem.ChromeUnsupported -> R.string.web_problem_chrome_unsupported
    WebProblem.ChromeFailed -> R.string.web_problem_chrome_failed
}

private fun WebResult.textRes() = when (this) {
    WebResult.Done -> null
    WebResult.Unsupported -> R.string.web_unsupported
    WebResult.InvalidHost -> R.string.web_invalid_host
    WebResult.Locked -> R.string.web_locked
    WebResult.NeedsPin, WebResult.PinRejected -> R.string.web_pin_rejected
    WebResult.PinNotSetUp -> R.string.web_pin_missing
    WebResult.SessionRunning -> R.string.web_pin_session
    WebResult.StorageError -> R.string.web_storage_error
}

/** Re-reads while the screen is visible; [version] forces it after an action. */
@Composable
private fun webStatus(filter: WebFilter, version: Int): State<WebStatus?> {
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    return produceState<WebStatus?>(null, version, resumed) {
        while (resumed) {
            value = runCatching { filter.reconcile() }.getOrNull()
            delay(15_000)
        }
    }
}

/** Home and Device tab: the entry row, with what is running. */
@Composable
fun WebEntry(filter: WebFilter, onOpen: () -> Unit) {
    val s = webStatus(filter, 0).value
    val line = when {
        s == null || !s.enabled -> null
        !s.supported -> stringResource(R.string.web_lost)
        s.lockMillis > 0 -> stringResource(R.string.web_quick_locked, formatDurationMillis(s.lockMillis))
        s.dnsActive -> stringResource(R.string.web_quick_on)
        else -> stringResource(R.string.web_quick_not_active)
    }
    NavRow(stringResource(R.string.web_title), line, onOpen)
}

@Composable
fun WebStatusRow(filter: WebFilter) {
    val s = webStatus(filter, 0).value
    val value = when {
        s == null -> stringResource(R.string.home_loading)
        !s.enabled -> stringResource(R.string.state_off)
        !s.supported -> stringResource(R.string.web_lost)
        s.lockMillis > 0 -> stringResource(R.string.web_quick_locked, formatDurationMillis(s.lockMillis))
        s.dnsActive -> stringResource(R.string.web_quick_on)
        else -> stringResource(R.string.web_quick_not_active)
    }
    InfoRow(stringResource(R.string.web_title), value)
}

@Composable
fun WebFilterScreen(filter: WebFilter, recovery: RecoveryController, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val status = webStatus(filter, version).value
    var draft by remember { mutableStateOf<WebConfig?>(null) }
    var site by remember { mutableStateOf("") }
    var lockMinutes by remember { mutableIntStateOf(0) }
    var customDays by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var pinAction by remember { mutableStateOf<PinAction?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var hasPin by remember { mutableStateOf(false) }

    LaunchedEffect(status != null) { if (draft == null) draft = status?.config }
    LaunchedEffect(confirm) {
        hasPin = (recovery.status() as? RecoveryStatus.SetUp)?.hasPin == true
    }

    fun act(action: suspend () -> WebResult) {
        busy = true
        scope.launch {
            val result = runCatching { action() }.getOrDefault(WebResult.StorageError)
            message = result.textRes()
            version++
            busy = false
        }
    }

    FocusScreen(title = stringResource(R.string.web_title), onBack = onBack) {
        val config = draft
        if (status == null || config == null) {
            LoadingSkeleton(4)
            return@FocusScreen
        }
        val locked = status.lockMillis > 0
        val days = customDays.toIntOrNull()?.coerceIn(1, 30)
        val minutes = days?.times(24 * 60) ?: lockMinutes

        if (!status.supported) {
            NoteText(stringResource(if (status.enabled) R.string.web_lost else R.string.web_unsupported))
        }
        InfoRow(
            stringResource(R.string.web_state),
            stringResource(
                when {
                    !status.enabled -> R.string.web_off
                    status.pauseMillis > 0 -> R.string.web_paused
                    status.dnsActive -> R.string.web_on
                    else -> R.string.web_quick_not_active
                },
            ),
        )
        if (locked) InfoRow(stringResource(R.string.web_lock_left), formatDurationMillis(status.lockMillis))
        if (status.pauseMillis > 0) InfoRow(stringResource(R.string.web_pause_left), formatDurationMillis(status.pauseMillis))
        status.problems.forEach { NoteText(stringResource(it.textRes())) }
        if (status.restorePending) NoteText(stringResource(R.string.web_restore_pending))
        if (status.previousWasOff) NoteText(stringResource(R.string.web_previous_off))
        if (!status.enabled && status.heldBrowsers > 0) NoteText(stringResource(R.string.web_browsers_held))
        message?.let { NoteText(stringResource(it)) }

        SectionLabel(stringResource(R.string.web_dns))
        ChipFlow {
            DnsPreset.entries.forEach { preset ->
                FocusChip(preset.label, config.preset == preset) {
                    if (!locked) draft = config.copy(preset = preset)
                }
            }
        }
        if (config.preset == DnsPreset.Custom) {
            OutlinedTextField(
                config.customHost, { draft = config.copy(customHost = it) },
                label = { Text(stringResource(R.string.web_custom_host)) }, singleLine = true, enabled = !locked,
            )
        }

        SectionLabel(stringResource(R.string.web_sites))
        OutlinedTextField(site, { site = it }, label = { Text(stringResource(R.string.web_site_hint)) }, singleLine = true)
        SecondaryButton(stringResource(R.string.web_add_site), {
            val normal = normalizeSite(site)
            if (normal == null) {
                message = R.string.web_invalid_site
            } else if (config.sites.size < MAX_BLOCKED_SITES) {
                draft = config.copy(sites = config.sites + normal)
                site = ""
                message = R.string.web_unsaved
            }
        }, enabled = site.isNotBlank())
        config.sites.sorted().forEach { entry ->
            val fixed = locked && entry in status.config.sites
            ActionRow(
                title = entry,
                supporting = stringResource(R.string.web_site_locked).takeIf { fixed },
                action = if (fixed) null else stringResource(R.string.web_site_remove),
                onAction = {
                    draft = config.copy(sites = config.sites - entry)
                    message = R.string.web_unsaved
                },
            )
        }

        SectionLabel(stringResource(R.string.web_options))
        var learn by remember { mutableStateOf(false) }
        if (learn) LearnMoreSheet(stringResource(R.string.web_title), stringResource(R.string.web_learn)) { learn = false }
        SwitchRow(
            stringResource(R.string.web_lock_dns), stringResource(R.string.web_lock_dns_sub), config.lockDns,
            { if (!locked || it) draft = config.copy(lockDns = it) }, { learn = true },
        )
        SwitchRow(
            stringResource(R.string.web_browsers), stringResource(R.string.web_browsers_sub), config.blockBrowsers,
            { if (!locked || it) draft = config.copy(blockBrowsers = it) }, { learn = true },
        )
        SwitchRow(
            stringResource(R.string.web_vpn), stringResource(R.string.web_vpn_sub), config.lockVpn,
            { if (!locked || it) draft = config.copy(lockVpn = it) }, { learn = true },
        )

        SectionLabel(stringResource(R.string.web_strict))
        ChipFlow {
            listOf(0 to stringResource(R.string.web_no_lock), 60 to "1h", 24 * 60 to "1d", 7 * 24 * 60 to "7d",
                30 * 24 * 60 to "30d").forEach { (value, label) ->
                FocusChip(label, customDays.isEmpty() && lockMinutes == value) {
                    lockMinutes = value
                    customDays = ""
                }
            }
        }
        OutlinedTextField(
            customDays, { customDays = it.filter(Char::isDigit).take(2) },
            label = { Text(stringResource(R.string.web_custom_days)) }, singleLine = true,
        )

        PrimaryButton(
            stringResource(if (status.enabled) R.string.web_save else R.string.web_turn_on),
            { confirm = true },
            enabled = status.supported && !busy && config.host != null,
        )
        if (status.enabled && status.pauseMillis == 0L) {
            SecondaryButton(stringResource(R.string.web_pause, WEB_PAUSE_MINUTES), {
                if (locked) pinAction = PinAction.Pause else act { filter.pause(null) }
            }, enabled = !busy)
        }
        if (locked) {
            SecondaryButton(stringResource(R.string.web_end_lock), { pinAction = PinAction.EndLock }, enabled = !busy)
        } else if (status.enabled || status.restorePending) {
            SecondaryButton(stringResource(R.string.web_turn_off), {
                lockMinutes = 0
                act { filter.disable() }
            }, enabled = !busy)
        }
        NoteText(stringResource(R.string.web_not_perfect))

        if (confirm) {
            val end = maxOf(status.lockMillis, minutes * 60_000L)
            val block = stringResource(R.string.web_confirm_block, config.host.orEmpty(), config.sites.size)
            val body = if (end > 0) {
                val at = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(System.currentTimeMillis() + end))
                listOf(
                    block,
                    stringResource(R.string.web_confirm_lock, formatDurationMillis(end), at),
                    stringResource(if (hasPin) R.string.web_confirm_pin else R.string.web_confirm_no_pin),
                )
            } else {
                listOf(block, stringResource(R.string.web_confirm_unlocked))
            }.joinToString("\n\n")
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text(stringResource(R.string.web_title)) },
                text = { Text(body) },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        lockMinutes = 0
                        customDays = ""
                        act { filter.apply(config, minutes) }
                    }) { Text(stringResource(R.string.kill_turn_on)) }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.kill_cancel)) } },
            )
        }

        pinAction?.let { action ->
            var pin by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { pinAction = null },
                title = { Text(stringResource(R.string.web_pin_title)) },
                text = { PinField(pin, { pin = it }, stringResource(R.string.web_pin_label)) },
                confirmButton = {
                    TextButton(onClick = {
                        pinAction = null
                        val typed = pin
                        act { if (action == PinAction.Pause) filter.pause(typed) else filter.endLock(typed) }
                    }, enabled = pin.isNotEmpty()) { Text(stringResource(R.string.web_pin_ok)) }
                },
                dismissButton = { TextButton(onClick = { pinAction = null }) { Text(stringResource(R.string.kill_cancel)) } },
            )
        }
    }
}
