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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

/**
 * Halaman Performa HP: Kinerja (ringkasan), dan menu Lainnya berisi Audio Keluaran,
 * Audio Masukan, serta Tentang Ponsel.
 */
@Composable
fun PerformanceScreen(ui: UiState, vm: MonitorViewModel) {
    // 0 Kinerja, 1 Audio Keluaran, 2 Audio Masukan, 3 Tentang Ponsel, 4 Aplikasi Startup
    var page by rememberSaveable { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = page == 0,
                onClick = { page = 0 },
                label = { Text(stringResource(R.string.perf_kinerja)) },
            )
            Box {
                FilterChip(
                    selected = page != 0,
                    onClick = { menu = true },
                    label = { Text(stringResource(R.string.perf_more) + " ▾") },
                )
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    Text(
                        stringResource(R.string.audio_io_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    DropdownMenuItem(
                        text = { Text("   " + stringResource(R.string.audio_out)) },
                        onClick = { page = 1; menu = false },
                    )
                    DropdownMenuItem(
                        text = { Text("   " + stringResource(R.string.audio_in)) },
                        onClick = { page = 2; menu = false },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.startup_title)) },
                        onClick = { page = 4; menu = false },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.about_title)) },
                        onClick = { page = 3; menu = false },
                    )
                }
            }
        }
        if (page != 0) {
            Text(
                when (page) {
                    1 -> stringResource(R.string.audio_io_title) + " › " + stringResource(R.string.audio_out)
                    2 -> stringResource(R.string.audio_io_title) + " › " + stringResource(R.string.audio_in)
                    4 -> stringResource(R.string.startup_title)
                    else -> stringResource(R.string.about_title)
                },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        when (page) {
            0 -> PerformanceOverview(ui)
            1 -> AudioScreen(ui, vm)
            2 -> AudioInputScreen(ui, vm)
            4 -> StartupScreen(ui, vm)
            else -> AboutPhoneScreen()
        }
    }
}

/** Isi Kinerja. Tidak butuh Shizuku. */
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
