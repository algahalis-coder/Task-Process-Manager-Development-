package com.example.taskprocessmanager

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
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

/** Halaman Settings. */
@Composable
fun SettingsScreen(ui: UiState, vm: MonitorViewModel) {
    val context = LocalContext.current
    val s = ui.settings

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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

        Header(stringResource(R.string.set_update_speed))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(1000L, 2000L, 5000L).forEach { ms ->
                FilterChip(
                    selected = s.intervalMs == ms,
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
