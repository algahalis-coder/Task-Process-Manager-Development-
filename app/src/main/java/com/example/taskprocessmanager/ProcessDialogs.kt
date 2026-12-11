package com.example.taskprocessmanager

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Status dialog yang dipakai bersama oleh semua halaman proses. */
class ProcessActionState {
    var menu by mutableStateOf<ProcessInfo?>(null)
    var confirmKill by mutableStateOf<ProcessInfo?>(null)
    var confirmTree by mutableStateOf<ProcessInfo?>(null)
    var props by mutableStateOf<ProcessInfo?>(null)

    /** Menu Mode hanya muncul jika menu dibuka dari halaman Background Process. */
    var modeAllowed by mutableStateOf(false)
    var newTask by mutableStateOf(false)
    var modePicker by mutableStateOf<ProcessInfo?>(null)
    var confirmMode by mutableStateOf<Pair<ProcessInfo, Int>?>(null)

    fun openMenu(p: ProcessInfo, withMode: Boolean) {
        modeAllowed = withMode
        menu = p
    }
}

@Composable
fun ProcessDialogs(state: ProcessActionState, ui: UiState, vm: MonitorViewModel, auth: AuthController) {
    state.menu?.let { p ->
        ActionMenuDialog(
            p = p,
            onKill = { state.menu = null; state.confirmKill = p },
            onKillTree = { state.menu = null; auth.guard(LockKind.TREE) { state.confirmTree = p } },
            onProps = { state.menu = null; state.props = p },
            onCancel = { state.menu = null },
            showMode = state.modeAllowed,
            onMode = { state.menu = null; state.modePicker = p },
        )
    }

    if (state.newTask) {
        NewTaskDialog(ui, vm, auth) { state.newTask = false }
    }

    state.modePicker?.let { p ->
        val current = p.pkg?.let { ui.modes[it] } ?: Modes.NORMAL
        ModePickerDialog(
            p = p,
            current = current,
            isProtected = p.pkg?.let { vm.isModeProtected(it) } ?: false,
            onPick = { mode ->
                state.modePicker = null
                // Mengembalikan ke Normal tidak pernah dikunci; mengubah ke mode lain bisa dikunci.
                if (mode == Modes.NORMAL) {
                    state.confirmMode = p to mode
                } else {
                    auth.guard(LockKind.MODE) { state.confirmMode = p to mode }
                }
            },
            onCancel = { state.modePicker = null },
        )
    }

    state.confirmMode?.let { (p, mode) ->
        ConfirmDialog(
            title = stringResource(R.string.mode_confirm_title, stringResource(Modes.nameRes(mode))),
            message = stringResource(Modes.confirmRes(mode), p.displayName),
            onConfirm = { state.confirmMode = null; vm.setMode(p, mode) },
            onCancel = { state.confirmMode = null },
        )
    }

    state.confirmKill?.let { p ->
        ConfirmDialog(
            title = stringResource(R.string.confirm_kill_title),
            message = stringResource(R.string.confirm_kill_message),
            onConfirm = { state.confirmKill = null; vm.kill(p, tree = false) },
            onCancel = { state.confirmKill = null },
        )
    }

    state.confirmTree?.let { p ->
        ConfirmDialog(
            title = stringResource(R.string.confirm_tree_title),
            message = stringResource(R.string.confirm_tree_message),
            onConfirm = { state.confirmTree = null; vm.kill(p, tree = true) },
            onCancel = { state.confirmTree = null },
        )
    }

    state.props?.let { p ->
        PropertiesSheet(
            p = p,
            ui = ui,
            vm = vm,
            onKill = { state.props = null; state.confirmKill = it },
            onKillTree = { state.props = null; auth.guard(LockKind.TREE) { state.confirmTree = it } },
            onClose = { state.props = null },
        )
    }
}

@Composable
private fun ActionMenuDialog(
    p: ProcessInfo,
    onKill: () -> Unit,
    onKillTree: () -> Unit,
    onProps: () -> Unit,
    onCancel: () -> Unit,
    showMode: Boolean,
    onMode: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Column {
                Text(p.displayName)
                p.subText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        text = {
            Column {
                MenuItem(stringResource(R.string.menu_kill), p.killable, onKill)
                MenuItem(stringResource(R.string.menu_kill_tree), p.killable, onKillTree)
                if (showMode) {
                    MenuItem(stringResource(R.string.menu_mode), p.killable && !p.isSelf, onMode)
                }
                if (!p.killable) {
                    Text(
                        stringResource(if (p.isSelf) R.string.self_app_note else R.string.system_process_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
                MenuItem(stringResource(R.string.menu_properties), true, onProps)
                MenuItem(stringResource(R.string.menu_cancel), true, onCancel)
            }
        },
        confirmButton = {},
    )
}

@Composable
private fun ModePickerDialog(
    p: ProcessInfo,
    current: Int,
    isProtected: Boolean,
    onPick: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Column {
                Text(stringResource(R.string.mode_title))
                Text(p.displayName, style = MaterialTheme.typography.bodySmall)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Modes.all.forEach { mode ->
                    val selected = mode == current
                    val blocked = isProtected && (mode == Modes.SLEEPING || mode == Modes.FROZEN)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !selected && !blocked) { onPick(mode) }
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                    ) {
                        Text(
                            stringResource(Modes.nameRes(mode)) +
                                if (selected) "  ✓ " + stringResource(R.string.mode_current) else "",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = when {
                                selected -> MaterialTheme.colorScheme.primary
                                blocked -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                        )
                        Text(
                            stringResource(if (blocked) R.string.mode_protected_note else Modes.descRes(mode)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.menu_cancel)) } },
    )
}

@Composable
private fun MenuItem(text: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = if (enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 14.dp),
    )
}

@Composable
private fun ConfirmDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.confirm_yes)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.confirm_no)) } },
    )
}

@Composable
private fun RenameDialog(
    p: ProcessInfo,
    onSave: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(p.customLabel ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.rename_original, p.label ?: p.name),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= 40) text = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.rename_field)) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            Row {
                if (p.customLabel != null) {
                    TextButton(onClick = onReset) { Text(stringResource(R.string.rename_reset)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.menu_cancel)) }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun PropertiesSheet(
    p: ProcessInfo,
    ui: UiState,
    vm: MonitorViewModel,
    onKill: (ProcessInfo) -> Unit,
    onKillTree: (ProcessInfo) -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val live = ui.processes.firstOrNull { it.pid == p.pid && it.startTicks == p.startTicks }
    val cur = live ?: p
    val cmdline by produceState("", p.pid) {
        value = withContext(Dispatchers.IO) { vm.loadCmdline(p.pid) }
    }
    val exePath by produceState("", p.pid) {
        value = withContext(Dispatchers.IO) { vm.loadExePath(p.pid) }
    }
    val apkPath = remember(p.pkg) {
        p.pkg?.let {
            try {
                ctx.packageManager.getApplicationInfo(it, 0).sourceDir
            } catch (e: Exception) {
                null
            }
        }
    }
    var showRename by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(cur.pkg, vm.resolver, 40.dp)
                if (cur.pkg != null) Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        cur.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    cur.subText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (live == null) {
                Text(
                    stringResource(R.string.process_ended_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            cur.info?.let {
                Section(stringResource(R.string.prop_info_title))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }

            Section(stringResource(R.string.section_general))
            PropRow(stringResource(R.string.prop_pid), cur.pid.toString())
            PropRow(stringResource(R.string.prop_ppid), cur.ppid.toString())
            PropRow(stringResource(R.string.prop_status), stateText(ctx, cur.state))
            PropRow(stringResource(R.string.prop_owner), uidToName(cur.uid))
            PropRow(
                stringResource(R.string.prop_priority),
                "${cur.oomAdj} · ${stringResource(oomGroup(cur.oomAdj).titleRes)}",
            )
            if (cur.isApp) {
                PropRow(
                    stringResource(R.string.prop_mode),
                    stringResource(Modes.shortRes(cur.pkg?.let { ui.modes[it] } ?: Modes.NORMAL)),
                )
            }

            Section(stringResource(R.string.section_resources))
            PropRow(stringResource(R.string.prop_cpu), "%.1f %%".format(cur.cpuPercent))
            PropRow(stringResource(R.string.prop_ram), formatBytes(cur.rssKb * 1024))
            PropRow(stringResource(R.string.prop_threads), cur.threads.toString())
            PropRow(stringResource(R.string.prop_start), startTimeText(cur.startTicks))
            PropRow(stringResource(R.string.prop_cpu_time), formatDuration(ctx, cur.cpuTicks / CLOCK_HZ))

            Section(stringResource(R.string.section_command))
            CopyText(cmdline.ifEmpty { cur.name })

            Section(stringResource(R.string.section_file))
            Text(stringResource(R.string.prop_path), style = MaterialTheme.typography.labelMedium)
            CopyText(exePath.ifEmpty { stringResource(R.string.prop_unknown) })
            apkPath?.let {
                Text(stringResource(R.string.prop_apk), style = MaterialTheme.typography.labelMedium)
                CopyText(it)
            }

            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { showRename = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.rename_button))
            }
            Spacer(Modifier.height(8.dp))
            if (!cur.killable) {
                Text(
                    stringResource(if (cur.isSelf) R.string.self_app_note else R.string.system_process_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onKill(cur) },
                    enabled = cur.killable && live != null,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.btn_kill), maxLines = 1) }
                OutlinedButton(
                    onClick = { onKillTree(cur) },
                    enabled = cur.killable && live != null,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.btn_kill_tree), maxLines = 1) }
                OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.close), maxLines = 1)
                }
            }
        }
    }

    if (showRename) {
        RenameDialog(
            p = cur,
            onSave = { vm.setCustomLabel(cur.labelKey, it); showRename = false },
            onReset = { vm.setCustomLabel(cur.labelKey, ""); showRename = false },
            onDismiss = { showRename = false },
        )
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(16.dp))
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
    )
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PropRow(label: String, value: String) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    clipboard.setText(AnnotatedString(value))
                    Toast.makeText(context, context.getString(R.string.copied_value, value), Toast.LENGTH_SHORT).show()
                },
            )
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(16.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CopyText(text: String) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    clipboard.setText(AnnotatedString(text))
                    Toast.makeText(context, context.getString(R.string.copied), Toast.LENGTH_SHORT).show()
                },
            )
            .padding(vertical = 6.dp),
    )
    Text(
        stringResource(R.string.copy_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun startTimeText(startTicks: Long): String {
    val bootEpoch = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    val startEpoch = bootEpoch + startTicks * 1000L / CLOCK_HZ
    return SimpleDateFormat("HH:mm:ss, dd MMM yyyy", Locale.getDefault()).format(Date(startEpoch))
}
