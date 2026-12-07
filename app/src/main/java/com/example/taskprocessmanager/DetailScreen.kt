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

private fun detailComparator(id: String): Comparator<ProcessInfo> = when (id) {
    "name" -> compareBy<ProcessInfo> { it.displayName.lowercase() }
    "pid" -> compareBy<ProcessInfo> { it.pid }
    "status" -> compareBy<ProcessInfo> { it.state }
    "cpu" -> compareBy<ProcessInfo> { it.cpuPercent }
    "ram" -> compareBy<ProcessInfo> { it.rssKb }
    "pss" -> compareBy<ProcessInfo> { it.pssKb }
    "read" -> compareBy<ProcessInfo> { it.readBps }
    "write" -> compareBy<ProcessInfo> { it.writeBps }
    "down" -> compareBy<ProcessInfo> { it.netDownBps }
    "up" -> compareBy<ProcessInfo> { it.netUpBps }
    "threads" -> compareBy<ProcessInfo> { it.threads }
    "owner" -> compareBy<ProcessInfo> { uidToName(it.uid) }
    else -> compareBy<ProcessInfo> { it.ppid }
}

/** Kolom angka pertama kali diurutkan menurun, sisanya menaik. */
private fun defaultDesc(id: String) = id in setOf("cpu", "ram", "pss", "read", "write", "down", "up", "threads")

/** Halaman Detail Process: tabel datar semua proses seperti tab Details di Task Manager. */
@Composable
fun DetailScreen(ui: UiState, vm: MonitorViewModel, actions: ProcessActionState) {
    ShizukuGate(ui.shizuku, vm) {
        val ctx = LocalContext.current
        val colDisk = ui.settings.effDisk
        val colNet = ui.settings.effNet
        val colPss = ui.settings.effPss
        val cols = remember(ctx, colDisk, colNet, colPss) {
            listOf(
                "pid" to TableColumn(ctx.getString(R.string.col_pid), 70.dp, alignEnd = true) { it.pid.toString() },
                "status" to TableColumn(ctx.getString(R.string.col_status), 120.dp) { stateText(ctx, it.state) },
                "cpu" to TableColumn(ctx.getString(R.string.col_cpu), 80.dp, alignEnd = true, pill = { cpuPill(it.cpuPercent) }) { "%.1f %%".format(it.cpuPercent) },
                "ram" to TableColumn(ctx.getString(R.string.col_ram), 90.dp, alignEnd = true, pill = { ramPill(it.rssKb) }) { formatBytes(it.rssKb * 1024) },
            ) + extraColumns(ctx, colDisk, colNet, colPss) + listOf(
                "threads" to TableColumn(ctx.getString(R.string.col_threads), 80.dp, alignEnd = true) { it.threads.toString() },
                "owner" to TableColumn(ctx.getString(R.string.col_owner), 100.dp) { uidToName(it.uid) },
                "ppid" to TableColumn(ctx.getString(R.string.col_ppid), 80.dp, alignEnd = true) { it.ppid.toString() },
            )
        }
        val columns = remember(cols) { cols.map { it.second } }

        var sortId by rememberSaveable { mutableStateOf("cpu") }
        var sortDesc by rememberSaveable { mutableStateOf(true) }
        val sortIndex = cols.indexOfFirst { it.first == sortId }.let { if (it < 0 && sortId != "name") 2 else it }
        val activeId = if (sortId == "name") "name" else cols.getOrNull(sortIndex)?.first ?: "cpu"

        val all = remember(ui.processes, ui.kills) { withKillGhosts(ui.processes, ui.kills) }
        val rows = remember(all, activeId, sortDesc) {
            val cmp = detailComparator(activeId).let { if (sortDesc) it.reversed() else it }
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
                    val id = if (i < 0) "name" else cols.getOrNull(i)?.first ?: "cpu"
                    if (id == activeId) {
                        sortDesc = !sortDesc
                    } else {
                        sortId = id
                        sortDesc = defaultDesc(id)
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
