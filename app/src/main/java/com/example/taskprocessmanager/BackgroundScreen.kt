package com.example.taskprocessmanager

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

private fun bgComparator(index: Int): Comparator<ProcessInfo> = when (index) {
    -1 -> compareBy<ProcessInfo> { it.displayName.lowercase() }
    0 -> compareBy<ProcessInfo> { it.oomAdj }
    1 -> compareBy<ProcessInfo> { it.cpuPercent }
    2 -> compareBy<ProcessInfo> { it.rssKb }
    3 -> compareBy<ProcessInfo> { it.pid }
    else -> compareBy<ProcessInfo> { it.oomAdj }
}

/**
 * Halaman Background Process: proses yang tidak sedang dipakai di layar,
 * dikelompokkan dari nilai prioritas (oom_score_adj).
 */
@Composable
fun BackgroundScreen(ui: UiState, vm: MonitorViewModel, actions: ProcessActionState) {
    ShizukuGate(ui.shizuku, vm) {
        val ctx = LocalContext.current
        val columns = remember(ctx) {
            listOf(
                TableColumn(ctx.getString(R.string.col_priority), 150.dp) { ctx.getString(oomGroup(it.oomAdj).titleRes) },
                TableColumn(ctx.getString(R.string.col_cpu), 80.dp, alignEnd = true, pill = { cpuPill(it.cpuPercent) }) { "%.1f %%".format(it.cpuPercent) },
                TableColumn(ctx.getString(R.string.col_ram), 90.dp, alignEnd = true, pill = { ramPill(it.rssKb) }) { formatBytes(it.rssKb * 1024) },
                TableColumn(ctx.getString(R.string.col_pid), 80.dp, alignEnd = true) { it.pid.toString() },
                TableColumn(ctx.getString(R.string.col_oom_adj), 80.dp, alignEnd = true) { it.oomAdj.toString() },
            )
        }

        var showVisible by rememberSaveable { mutableStateOf(false) }
        var showService by rememberSaveable { mutableStateOf(true) }
        var showCached by rememberSaveable { mutableStateOf(true) }
        var appsOnly by rememberSaveable { mutableStateOf(true) }
        var sortIndex by rememberSaveable { mutableIntStateOf(2) }
        var sortDesc by rememberSaveable { mutableStateOf(true) }

        val all = remember(ui.processes, ui.kills) { withKillGhosts(ui.processes, ui.kills) }
        val rows = remember(all, showVisible, showService, showCached, appsOnly, sortIndex, sortDesc) {
            val cmp = bgComparator(sortIndex).let { if (sortDesc) it.reversed() else it }
            all.asSequence()
                .filter { !appsOnly || it.isApp }
                .filter {
                    when (oomGroup(it.oomAdj)) {
                        OomGroup.VISIBLE -> showVisible
                        OomGroup.SERVICE -> showService
                        OomGroup.CACHED -> showCached
                        else -> false
                    }
                }
                .sortedWith(cmp)
                .map { TableRow(it) }
                .toList()
        }

        Column(Modifier.fillMaxSize()) {
            ModeAppsSection(ui, vm)
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = showService,
                    onClick = { showService = !showService },
                    label = { Text(stringResource(R.string.chip_service)) },
                )
                FilterChip(
                    selected = showCached,
                    onClick = { showCached = !showCached },
                    label = { Text(stringResource(R.string.chip_cache)) },
                )
                FilterChip(
                    selected = showVisible,
                    onClick = { showVisible = !showVisible },
                    label = { Text(stringResource(R.string.chip_visible)) },
                )
                FilterChip(
                    selected = appsOnly,
                    onClick = { appsOnly = !appsOnly },
                    label = { Text(stringResource(R.string.chip_apps_only)) },
                )
            }
            Text(
                if (ui.processes.isEmpty()) {
                    stringResource(R.string.loading_data)
                } else {
                    stringResource(R.string.bg_count, rows.size)
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            ProcessTable(
                rows = rows,
                columns = columns,
                tree = false,
                kills = ui.kills,
                resolver = vm.resolver,
                sortIndex = sortIndex,
                sortDesc = sortDesc,
                onSort = { i ->
                    if (i == sortIndex) {
                        sortDesc = !sortDesc
                    } else {
                        sortIndex = i
                        sortDesc = i == 1 || i == 2
                    }
                },
                onToggle = {},
                onOpenMenu = { actions.openMenu(it, withMode = true) },
                modes = ui.modes,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Daftar aplikasi yang sedang diberi mode (termasuk yang beku dan tidak jalan), dengan tombol pemulihan. */
@Composable
private fun ModeAppsSection(ui: UiState, vm: MonitorViewModel) {
    if (ui.modes.isEmpty()) return
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(
            stringResource(R.string.modes_section_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 168.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            ui.modes.entries.sortedBy { vm.resolver.label(it.key).lowercase() }.forEach { (pkg, mode) ->
                key(pkg) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(pkg, vm.resolver, 28.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(
                            vm.resolver.label(pkg),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                        Text(
                            "[" + ctx.getString(Modes.shortRes(mode)) + "]",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = { vm.restoreMode(pkg) }) {
                        Text(stringResource(R.string.btn_restore_normal), maxLines = 1)
                    }
                }
                }
            }
        }
    }
}
