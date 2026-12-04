package com.example.taskprocessmanager

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/** Halaman Performance Phone: tab Ringkasan (kinerja seluruh HP) dan tab Audio. */
@Composable
fun PerformanceScreen(ui: UiState, vm: MonitorViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.perf_tab_overview)) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.perf_tab_audio)) })
        }
        if (tab == 0) PerformanceOverview(ui) else AudioScreen(ui, vm)
    }
}

/** Isi tab Ringkasan. Tidak butuh Shizuku. */
@Composable
private fun PerformanceOverview(ui: UiState) {
    val context = LocalContext.current
    val s = ui.snapshot

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (s == null) {
            item { Text(stringResource(R.string.loading_data)) }
            return@LazyColumn
        }

        item {
            if (ui.totalCpu != null) {
                MetricCard(
                    title = stringResource(R.string.perf_cpu_total_title),
                    value = "%.1f %%".format(ui.totalCpu),
                    progress = ui.totalCpu / 100f,
                    history = ui.totalCpuHistory,
                    detail = stringResource(R.string.cores_count, s.cores),
                )
            } else {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.perf_cpu_total_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(
                                if (ui.shizuku == ShizukuStatus.READY) {
                                    R.string.perf_cpu_measuring
                                } else {
                                    R.string.perf_cpu_need_shizuku
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        item {
            MetricCard(
                title = stringResource(R.string.perf_ram_title),
                value = "${formatBytes(s.ramTotal - s.ramAvailable)} / ${formatBytes(s.ramTotal)}",
                progress = s.ramUsedPercent / 100f,
                history = ui.ramHistory,
                detail = stringResource(
                    R.string.perf_ram_detail,
                    formatBytes(s.ramAvailable),
                    stringResource(if (s.lowMemory) R.string.yes else R.string.no),
                ),
            )
        }
        item {
            MetricCard(
                title = stringResource(R.string.perf_app_cpu_title),
                value = "%.1f %%".format(s.appCpuPercent),
                progress = s.appCpuPercent / 100f,
                history = ui.cpuHistory,
                detail = stringResource(
                    R.string.perf_app_cpu_detail,
                    s.cores,
                    s.appThreads,
                    formatDuration(context, s.appUptimeSec),
                ),
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.perf_app_pss),
                value = formatBytes(s.appPssKb * 1024),
            )
        }
        item {
            MetricCard(
                title = stringResource(R.string.perf_storage),
                value = "${formatBytes(s.storageTotal - s.storageFree)} / ${formatBytes(s.storageTotal)}",
                progress = s.storageUsedPercent / 100f,
                history = emptyList(),
                detail = stringResource(R.string.perf_storage_free, formatBytes(s.storageFree)),
            )
        }
        item {
            MetricCard(
                title = stringResource(R.string.perf_battery),
                value = if (s.batteryPercent >= 0) "${s.batteryPercent} %" else "-",
                progress = if (s.batteryPercent >= 0) s.batteryPercent / 100f else 0f,
                history = emptyList(),
                detail = "%.1f °C · ".format(s.batteryTempC) +
                    stringResource(if (s.charging) R.string.charging else R.string.not_charging),
            )
        }

        item {
            Text(
                stringResource(R.string.perf_recent_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (!ui.usageAccess) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.perf_usage_prompt),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        }) { Text(stringResource(R.string.open_settings)) }
                    }
                }
            }
        } else if (ui.recentApps.isEmpty()) {
            item { Text(stringResource(R.string.no_usage_data)) }
        } else {
            items(ui.recentApps, key = { it.packageName }) { app ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(app.label, style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(
                                R.string.perf_last_used,
                                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(app.lastUsed)),
                                formatDuration(context, app.foregroundMs / 1000),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
