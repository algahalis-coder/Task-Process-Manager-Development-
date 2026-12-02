package com.example.taskprocessmanager

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Halaman Service: layanan Android yang sedang berjalan (dibaca lewat dumpsys). */
@Composable
fun ServiceScreen(ui: UiState, vm: MonitorViewModel) {
    ShizukuGate(ui.shizuku, vm) {
        val list = remember(ui.services) {
            ui.services.sortedWith(
                compareByDescending<ServiceInfo> { it.foreground }
                    .thenBy { (it.label ?: it.pkg).lowercase() },
            )
        }

        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (ui.servicesLoading) {
                        stringResource(R.string.services_loading)
                    } else {
                        stringResource(R.string.services_count, list.size)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = { vm.loadServices() }, enabled = !ui.servicesLoading) {
                    Text(stringResource(R.string.reload))
                }
            }

            if (ui.servicesError != null && list.isEmpty()) {
                Text(
                    stringResource(ui.servicesError),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }

            LazyColumn(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(list) { s ->
                    // Nama label buatan pengguna (kunci = nama paket) didahulukan.
                    val title = ui.customLabels[s.pkg] ?: s.label ?: s.pkg
                    Card(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (s.label != null) {
                                ServiceAppIcon(s.pkg, vm.resolver, 32.dp)
                            } else {
                                ServiceIcon(32.dp)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    s.component.substringAfter('/'),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    buildString {
                                        if (s.pid != null) append("PID ${s.pid} · ")
                                        append(s.processName.ifEmpty { s.pkg })
                                        if (s.foreground) append(" · Foreground")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
