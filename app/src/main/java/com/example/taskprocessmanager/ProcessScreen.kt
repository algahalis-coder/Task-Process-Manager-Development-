package com.example.taskprocessmanager

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Halaman Process: bar Penggunaan Total, lalu pohon proses (CPU dan RAM milik proses sendiri). */
@Composable
fun ProcessScreen(ui: UiState, vm: MonitorViewModel, actions: ProcessActionState) {
    ShizukuGate(ui.shizuku, vm) {
        val ctx = LocalContext.current
        val colDisk = ui.settings.effDisk
        val colNet = ui.settings.effNet
        val colPss = ui.settings.effPss
        val columns = remember(ctx, colDisk, colNet, colPss) {
            listOf(
                TableColumn(ctx.getString(R.string.col_cpu), 80.dp, alignEnd = true, pill = { cpuPill(it.cpuPercent) }) { "%.1f %%".format(it.cpuPercent) },
                TableColumn(ctx.getString(R.string.col_ram), 90.dp, alignEnd = true, pill = { ramPill(it.rssKb) }) { formatBytes(it.rssKb * 1024) },
            ) + extraColumns(ctx, colDisk, colNet, colPss).map { it.second } + listOf(
                TableColumn(ctx.getString(R.string.col_pid), 80.dp, alignEnd = true) { it.pid.toString() },
            )
        }
        val all = remember(ui.processes, ui.kills) { withKillGhosts(ui.processes, ui.kills) }
        val systemLabel = stringResource(R.string.group_system)
        val appTree = ui.settings.treeMode == 0
        val lite = ui.settings.lite
        val services = if (lite) emptyList() else ui.services
        val rows = remember(all, ui.expanded, appTree, systemLabel, services) {
            val tree = if (appTree) {
                buildAppTreeRows(all, ui.expanded, systemLabel, services)
            } else {
                buildTreeRows(all, ui.expanded)
            }
            tree.map { TableRow(it.p, it.depth, it.hasChildren, it.expanded, it.descendants) }
        }

        // Layanan diambil tiap 10 detik, hanya saat halaman ini tampil dan aplikasi di depan.
        val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        var resumed by remember { mutableStateOf(true) }
        DisposableEffect(owner) {
            val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed = true
                if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) resumed = false
            }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs) }
        }
        LaunchedEffect(appTree, resumed, lite) {
            if (!appTree || !resumed || lite) return@LaunchedEffect
            while (true) {
                vm.refreshServicesQuiet()
                kotlinx.coroutines.delay(10_000)
            }
        }
        var showGpu by remember { mutableStateOf(false) }

        Column(Modifier.fillMaxSize()) {
            UsageBar(ui, onGpuClick = { showGpu = true })
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = { vm.expandAll() }) { Text(stringResource(R.string.expand_all)) }
                OutlinedButton(onClick = { vm.collapseAll() }) { Text(stringResource(R.string.collapse_all)) }
                OutlinedButton(onClick = { actions.newTask = true }) { Text(stringResource(R.string.new_task)) }
            }
            Text(
                if (ui.processes.isEmpty()) {
                    stringResource(R.string.loading_data)
                } else {
                    stringResource(R.string.process_hint, ui.processes.size)
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            ProcessTable(
                rows = rows,
                columns = columns,
                tree = true,
                kills = ui.kills,
                resolver = vm.resolver,
                sortIndex = null,
                sortDesc = false,
                onSort = null,
                onToggle = vm::toggleExpand,
                onOpenMenu = { actions.openMenu(it, withMode = false) },
                modes = ui.modes,
                modifier = Modifier.weight(1f),
            )
        }

        if (showGpu) GpuDialog(ui.gpu, onDismiss = { showGpu = false })
    }
}
