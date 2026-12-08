package com.example.taskprocessmanager

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Halaman Settings, dengan sub-halaman Kamus Aplikasi (0 = utama, 1 = Kamus Aplikasi, 2 = Deskripsi & Informasi). */
@Composable
fun SettingsScreen(ui: UiState, vm: MonitorViewModel, auth: AuthController) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = page > 0) { page -= 1 }
    when (page) {
        0 -> SettingsMain(ui, vm, auth) { page = 1 }
        1 -> DictionaryMenu(onOpen = { page = 2 })
        else -> DictionaryScreen(ui, vm)
    }
}

@Composable
private fun SettingsMain(ui: UiState, vm: MonitorViewModel, auth: AuthController, onOpenDict: () -> Unit) {
    val context = LocalContext.current
    val s = ui.settings

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Header(stringResource(R.string.set_dict))
        OutlinedButton(onClick = onOpenDict, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.set_dict))
        }
        LockSwitch(R.string.set_show_original, s.showOriginal) { vm.setShowOriginal(it) }
        Text(stringResource(R.string.set_show_original_note), style = MaterialTheme.typography.bodySmall)

        Header(stringResource(R.string.set_mode))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to R.string.set_mode_normal, true to R.string.set_mode_lite).forEach { (lite, label) ->
                FilterChip(
                    selected = s.lite == lite,
                    onClick = {
                        if (s.lite != lite) {
                            vm.setLite(lite)
                            if (lite) {
                                KeepAliveService.stop(context)
                            } else if (s.keepAlive) {
                                KeepAliveService.start(context)
                            }
                        }
                    },
                    label = { Text(stringResource(label)) },
                )
            }
        }
        Text(
            stringResource(if (s.lite) R.string.mode_lite_note else R.string.mode_normal_note),
            style = MaterialTheme.typography.bodySmall,
        )

        Header(stringResource(R.string.set_language))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                "" to stringResource(R.string.lang_system),
                "en" to stringResource(R.string.lang_en),
                "id" to stringResource(R.string.lang_id),
            ).forEach { (tag, label) ->
                FilterChip(
                    selected = s.language == tag,
                    onClick = {
                        if (s.language != tag) {
                            vm.setLanguage(tag)
                            context.findActivity()?.recreate()
                        }
                    },
                    label = { Text(label) },
                )
            }
        }

        Header(stringResource(R.string.set_tree_view))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                0 to stringResource(R.string.tree_app),
                1 to stringResource(R.string.tree_real),
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = s.treeMode == mode,
                    onClick = { vm.setTreeMode(mode) },
                    label = { Text(label) },
                )
            }
        }
        Text(
            stringResource(if (s.treeMode == 0) R.string.tree_app_note else R.string.tree_real_note),
            style = MaterialTheme.typography.bodySmall,
        )

        var audioDenied by remember { mutableStateOf(false) }
        val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            audioDenied = !granted
            vm.setAudioLevel(granted)
        }
        Header(stringResource(R.string.set_keepalive_title))
        LockSwitch(R.string.set_keepalive, s.keepAlive && !s.lite, enabled = !s.lite) { on ->
            vm.setKeepAlive(on)
            if (on) KeepAliveService.start(context) else KeepAliveService.stop(context)
        }
        Text(stringResource(R.string.set_keepalive_note), style = MaterialTheme.typography.bodySmall)

        Header(stringResource(R.string.set_audio))
        LockSwitch(R.string.set_audio_level, s.audioLevel && !s.lite, enabled = !s.lite) { on ->
            if (!on) {
                audioDenied = false
                vm.setAudioLevel(false)
            } else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                audioDenied = false
                vm.setAudioLevel(true)
            } else {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        Text(
            stringResource(if (audioDenied) R.string.set_audio_denied else R.string.set_audio_note),
            style = MaterialTheme.typography.bodySmall,
        )

        Header(stringResource(R.string.set_columns))
        LockSwitch(R.string.set_col_disk, s.colDisk && !s.lite, enabled = !s.lite) { vm.setColDisk(it) }
        LockSwitch(R.string.set_col_net, s.colNet && !s.lite, enabled = !s.lite) { vm.setColNet(it) }
        LockSwitch(R.string.set_col_pss, s.colPss && !s.lite, enabled = !s.lite) { vm.setColPss(it) }
        Text(stringResource(R.string.set_columns_note), style = MaterialTheme.typography.bodySmall)
        val selfCpu = ui.processes.filter { it.isSelf }.sumOf { it.cpuPercent.toDouble() }
        Text(
            stringResource(R.string.set_self_cpu, "%.1f".format(selfCpu)),
            style = MaterialTheme.typography.bodySmall,
        )

        Header(stringResource(R.string.set_snapshot))
        var snapMsg by remember { mutableStateOf<String?>(null) }
        val snapScope = androidx.compose.runtime.rememberCoroutineScope()
        OutlinedButton(
            onClick = {
                snapScope.launch {
                    val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.saveSnapshot() }
                    snapMsg = if (f != null) {
                        context.getString(R.string.snapshot_ok, f.name)
                    } else {
                        context.getString(R.string.folder_no_access)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.snapshot_button)) }
        snapMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        Header(stringResource(R.string.set_tmp))
        var tmpCount by remember { mutableStateOf(LogRetention.count()) }
        var tmpMsg by remember { mutableStateOf<String?>(null) }
        Text(stringResource(R.string.set_tmp_note), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.tmp_count, tmpCount), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(
            onClick = {
                val n = LogRetention.restoreAll()
                tmpCount = LogRetention.count()
                tmpMsg = context.getString(R.string.tmp_restored, n)
            },
            enabled = tmpCount > 0,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.tmp_restore)) }
        tmpMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        LockSection(ui, vm, auth)

        Header(stringResource(R.string.set_modes))
        Text(
            if (ui.modes.isEmpty()) {
                stringResource(R.string.set_modes_none)
            } else {
                stringResource(R.string.set_modes_count, ui.modes.size)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            onClick = { vm.restoreAllModes() },
            enabled = ui.modes.isNotEmpty() && ui.shizuku == ShizukuStatus.READY,
        ) { Text(stringResource(R.string.restore_all)) }

        if (ui.suspended.isNotEmpty()) {
            Text(
                stringResource(R.string.set_suspended_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(stringResource(R.string.set_suspended_note), style = MaterialTheme.typography.bodySmall)
            ui.suspended.forEach { pkg ->
                key(pkg) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(pkg, vm.resolver, 28.dp)
                    Text(
                        vm.resolver.label(pkg),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        maxLines = 1,
                    )
                    OutlinedButton(
                        onClick = { vm.restoreMode(pkg) },
                        enabled = ui.shizuku == ShizukuStatus.READY,
                    ) { Text(stringResource(R.string.btn_restore)) }
                }
                }
            }
        }

        Header(stringResource(R.string.set_update_speed))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(1000L, 2000L, 5000L).forEach { ms ->
                FilterChip(
                    selected = s.intervalMs == ms,
                    enabled = !s.lite,
                    onClick = { vm.setIntervalMs(ms) },
                    label = { Text(stringResource(R.string.set_seconds, (ms / 1000).toInt())) },
                )
            }
        }
        Text(stringResource(R.string.set_update_note), style = MaterialTheme.typography.bodySmall)

        Header(stringResource(R.string.set_theme))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                0 to stringResource(R.string.theme_system),
                1 to stringResource(R.string.theme_light),
                2 to stringResource(R.string.theme_dark),
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = s.themeMode == mode,
                    onClick = { vm.setThemeMode(mode) },
                    label = { Text(label) },
                )
            }
        }

        Header(stringResource(R.string.set_log))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.set_log_toggle), modifier = Modifier.weight(1f))
            Switch(checked = s.logEnabled, onCheckedChange = { vm.setLogEnabled(it) })
        }

        Header(stringResource(R.string.set_shizuku))
        Text(ui.shizuku.text(context), style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.shizuku == ShizukuStatus.NEED_PERMISSION) {
                OutlinedButton(onClick = { vm.requestShizukuPermission() }) {
                    Text(stringResource(R.string.grant_permission))
                }
            }
            OutlinedButton(onClick = { vm.refreshShizuku(force = true) }) {
                Text(stringResource(R.string.check_again))
            }
        }

        Header(stringResource(R.string.set_permissions))
        PermissionRow(
            title = stringResource(R.string.perm_all_files),
            note = stringResource(R.string.perm_all_files_note),
            granted = ui.logPermission,
            onOpen = { openAllFilesAccess(context) },
        )
        PermissionRow(
            title = stringResource(R.string.perm_usage),
            note = stringResource(R.string.perm_usage_note),
            granted = ui.usageAccess,
            onOpen = { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
        )
    }
}

/** Bagian Kunci Aplikasi: dua jalur kunci dan izin yang dikunci. */
@Composable
private fun LockSection(ui: UiState, vm: MonitorViewModel, auth: AuthController) {
    val s = ui.settings
    val phoneOk = auth.phoneSecure()
    val active = auth.isActive(s)

    Header(stringResource(R.string.lock_section))
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.lock_enable), modifier = Modifier.weight(1f))
        Switch(
            checked = s.lockEnabled,
            onCheckedChange = { on ->
                if (on) {
                    // Pilih jalur: kunci HP bila ada, kalau tidak PIN aplikasi.
                    val source = if (phoneOk) 0 else 1
                    val finish = {
                        vm.setLockConfig { it.copy(lockEnabled = true, lockSource = source) }
                        vm.setLocked(false)
                    }
                    if (source == 1 && !auth.pinStore.isSet()) {
                        auth.setupPin { ok -> if (ok) finish() }
                    } else {
                        // Buktikan dulu bahwa jalurnya berfungsi, supaya tidak terkunci di luar.
                        auth.verify(source) { finish() }
                    }
                } else {
                    auth.guard(LockKind.SETTINGS) { vm.setLockConfig { it.copy(lockEnabled = false) } }
                }
            },
        )
    }
    Text(stringResource(R.string.lock_enable_note), style = MaterialTheme.typography.bodySmall)

    if (s.lockEnabled && !active) {
        Text(
            stringResource(R.string.lock_inactive_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }

    Text(stringResource(R.string.lock_path), style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = s.lockSource == 0,
            enabled = phoneOk,
            onClick = {
                if (s.lockSource != 0) {
                    val change = { vm.setLockConfig { it.copy(lockSource = 0) } }
                    if (s.lockEnabled) auth.guard(LockKind.SETTINGS) { change() } else change()
                }
            },
            label = { Text(stringResource(R.string.lock_path_phone)) },
        )
        FilterChip(
            selected = s.lockSource == 1,
            onClick = {
                if (s.lockSource != 1) {
                    val switchTo = {
                        if (auth.pinStore.isSet()) {
                            vm.setLockConfig { it.copy(lockSource = 1) }
                        } else {
                            auth.setupPin { ok -> if (ok) vm.setLockConfig { it.copy(lockSource = 1) } }
                        }
                    }
                    if (s.lockEnabled) auth.guard(LockKind.SETTINGS) { switchTo() } else switchTo()
                }
            },
            label = { Text(stringResource(R.string.lock_path_pin)) },
        )
    }
    if (!phoneOk) {
        Text(stringResource(R.string.lock_phone_none), style = MaterialTheme.typography.bodySmall)
    }
    if (s.lockSource == 1 || auth.pinStore.isSet()) {
        OutlinedButton(onClick = {
            val change = { auth.setupPin { } }
            if (s.lockEnabled) auth.guard(LockKind.SETTINGS) { change() } else change()
        }) { Text(stringResource(R.string.lock_change_pin)) }
        Text(stringResource(R.string.lock_forgot_note), style = MaterialTheme.typography.bodySmall)
    }

    Text(stringResource(R.string.lock_perms), style = MaterialTheme.typography.titleSmall)
    LockSwitch(R.string.lock_perm_open, s.lockOpen) { v -> lockChange(s, auth) { vm.setLockConfig { it.copy(lockOpen = v) } } }
    LockSwitch(R.string.lock_perm_mode, s.lockMode) { v -> lockChange(s, auth) { vm.setLockConfig { it.copy(lockMode = v) } } }
    LockSwitch(R.string.lock_perm_tree, s.lockTree) { v -> lockChange(s, auth) { vm.setLockConfig { it.copy(lockTree = v) } } }
    LockSwitch(R.string.lock_perm_folder, s.lockFolder) { v -> lockChange(s, auth) { vm.setLockConfig { it.copy(lockFolder = v) } } }
    LockSwitch(R.string.lock_perm_system, s.lockSystem) { v -> lockChange(s, auth) { vm.setLockConfig { it.copy(lockSystem = v) } } }
    Text(stringResource(R.string.lock_perm_note), style = MaterialTheme.typography.bodySmall)
}

private fun lockChange(s: AppSettings, auth: AuthController, change: () -> Unit) {
    if (s.lockEnabled) auth.guard(LockKind.SETTINGS) { change() } else change()
}

@Composable
private fun LockSwitch(labelRes: Int, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(labelRes), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun Header(text: String) {
    Column(Modifier.padding(top = 12.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        HorizontalDivider(Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun PermissionRow(title: String, note: String, granted: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(note, style = MaterialTheme.typography.bodySmall)
            Text(
                stringResource(if (granted) R.string.perm_active else R.string.perm_inactive),
                style = MaterialTheme.typography.labelMedium,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
        OutlinedButton(onClick = onOpen) {
            Text(stringResource(if (granted) R.string.perm_change else R.string.perm_enable))
        }
    }
}
