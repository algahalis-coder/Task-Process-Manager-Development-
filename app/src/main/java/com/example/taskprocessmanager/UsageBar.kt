package com.example.taskprocessmanager

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val CARD_WIDTH = 150.dp

/**
 * Bar "Penggunaan Total" di atas halaman Process: CPU, Memori, Grafis, Memori Disk, Jaringan.
 * Bisa digeser ke samping. Kartu Grafis bisa diketuk untuk daftar lengkap aplikasi pemakai GPU.
 */
@Composable
fun UsageBar(ui: UiState, onGpuClick: () -> Unit) {
    Column(Modifier.padding(top = 8.dp)) {
        Text(
            stringResource(R.string.usage_total),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val cpu = ui.totalCpu
            UsageCard(
                title = stringResource(R.string.card_cpu),
                value = if (cpu != null) "%.0f %%".format(cpu) else "-",
                detail = ui.snapshot?.let { stringResource(R.string.cores_count, it.cores) } ?: "",
                progress = cpu?.div(100f),
            )

            val s = ui.snapshot
            UsageCard(
                title = stringResource(R.string.card_memory),
                value = if (s != null) "%.0f %%".format(s.ramUsedPercent) else "-",
                detail = if (s != null) {
                    "${formatBytes(s.ramTotal - s.ramAvailable)} / ${formatBytes(s.ramTotal)}"
                } else {
                    ""
                },
                progress = s?.let { it.ramUsedPercent / 100f },
            )

            val gpu = ui.gpu
            val top = gpu.apps.firstOrNull()
            UsageCard(
                title = stringResource(R.string.card_graphics),
                value = when {
                    !gpu.loaded -> "-"
                    gpu.mode == GpuMode.NONE -> stringResource(R.string.unavailable)
                    top == null -> stringResource(R.string.measuring)
                    else -> top.name
                },
                detail = when {
                    top == null -> ""
                    gpu.mode == GpuMode.MEMORY -> formatBytes(top.bytes)
                    else -> "~%.0f fps".format(top.fps ?: 0f)
                },
                progress = null,
                onClick = onGpuClick,
            )

            UsageCard(
                title = stringResource(R.string.card_disk),
                value = stringResource(R.string.disk_read) + " " + (ui.diskReadBps?.let { formatSpeed(it) } ?: "-"),
                detail = stringResource(R.string.disk_write) + " " + (ui.diskWriteBps?.let { formatSpeed(it) } ?: "-"),
                progress = null,
            )

            UsageCard(
                title = stringResource(R.string.card_network),
                value = "↓ " + (ui.netDownBps?.let { formatSpeed(it) } ?: "-"),
                detail = "↑ " + (ui.netUpBps?.let { formatSpeed(it) } ?: "-"),
                progress = null,
            )
        }
    }
}

@Composable
private fun UsageCard(
    title: String,
    value: String,
    detail: String,
    progress: Float?,
    onClick: (() -> Unit)? = null,
) {
    Card(
        Modifier
            .width(CARD_WIDTH)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                )
            }
        }
    }
}

/** Daftar lengkap aplikasi pemakai GPU, dari yang terbesar. */
@Composable
fun GpuDialog(gpu: GpuState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gpu_dialog_title)) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    !gpu.loaded -> Text(stringResource(R.string.measuring))
                    gpu.mode == GpuMode.NONE -> Text(stringResource(R.string.gpu_unavailable_explain))
                    gpu.apps.isEmpty() -> Text(stringResource(R.string.gpu_none_active))
                    else -> {
                        Text(
                            stringResource(
                                if (gpu.mode == GpuMode.MEMORY) R.string.gpu_mode_memory else R.string.gpu_mode_frames,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        gpu.apps.forEach { a ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    a.name,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (gpu.mode == GpuMode.MEMORY) formatBytes(a.bytes) else "~%.0f fps".format(a.fps ?: 0f),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
