package com.example.taskprocessmanager

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

private fun detailComparator(index: Int): Comparator<ProcessInfo> = when (index) {
    -1 -> compareBy<ProcessInfo> { it.displayName.lowercase() }
    0 -> compareBy<ProcessInfo> { it.pid }
    1 -> compareBy<ProcessInfo> { it.state }
    2 -> compareBy<ProcessInfo> { it.arch }
    3 -> compareBy<ProcessInfo> { it.cpuPercent }
    4 -> compareBy<ProcessInfo> { it.rssKb }
    5 -> compareBy<ProcessInfo> { it.threads }
    6 -> compareBy<ProcessInfo> { uidToName(it.uid) }
    else -> compareBy<ProcessInfo> { it.ppid }
}

/** Kolom angka (CPU, RAM, Thread) pertama kali diurutkan menurun, sisanya menaik. */
private fun defaultDesc(index: Int) = index == 3 || index == 4 || index == 5

/** Halaman Detail Process: tabel datar semua proses seperti tab Details di Task Manager. */
@Composable
fun DetailScreen(ui: UiState, vm: MonitorViewModel, actions: ProcessActionState) {
    ShizukuGate(ui.shizuku, vm) {
        val ctx = LocalContext.current
        val columns = remember(ctx) {
            listOf(
                TableColumn(ctx.getString(R.string.col_pid), 70.dp, alignEnd = true) { it.pid.toString() },
                TableColumn(ctx.getString(R.string.col_status), 120.dp) { stateText(ctx, it.state) },
                TableColumn(ctx.getString(R.string.col_arch), 110.dp) { it.arch },
                TableColumn(ctx.getString(R.string.col_cpu), 80.dp, alignEnd = true, pill = { cpuPill(it.cpuPercent) }) { "%.1f %%".format(it.cpuPercent) },
                TableColumn(ctx.getString(R.string.col_ram), 90.dp, alignEnd = true, pill = { ramPill(it.rssKb) }) { formatBytes(it.rssKb * 1024) },
                TableColumn(ctx.getString(R.string.col_threads), 80.dp, alignEnd = true) { it.threads.toString() },
                TableColumn(ctx.getString(R.string.col_owner), 100.dp) { uidToName(it.uid) },
                TableColumn(ctx.getString(R.string.col_ppid), 80.dp, alignEnd = true) { it.ppid.toString() },
            )
        }

        var sortIndex by rememberSaveable { mutableIntStateOf(3) }
        var sortDesc by rememberSaveable { mutableStateOf(true) }

        val all = remember(ui.processes, ui.kills) { withKillGhosts(ui.processes, ui.kills) }
        val rows = remember(all, sortIndex, sortDesc) {
            val cmp = detailComparator(sortIndex).let { if (sortDesc) it.reversed() else it }
            all.sortedWith(cmp).map { TableRow(it) }
        }

        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = { actions.newTask = true }) { Text(stringResource(R.string.new_task)) }
                Text(
                    if (ui.processes.isEmpty()) {
                        stringResource(R.string.loading_data)
                    } else {
                        stringResource(R.string.detail_hint, ui.processes.size)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
            }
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
                        sortDesc = defaultDesc(i)
                    }
                },
                onToggle = {},
                onOpenMenu = { actions.openMenu(it, withMode = false) },
                modes = ui.modes,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
