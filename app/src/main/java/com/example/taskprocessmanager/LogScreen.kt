package com.example.taskprocessmanager

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

private val GREEN = Color(0xFF2E7D32)

/** Halaman Log: riwayat aksi kill, kejadian Shizuku, dan galat. */
@Composable
fun LogScreen(ui: UiState, vm: MonitorViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var filter by rememberSaveable { mutableIntStateOf(0) } // 0 semua, 1 berhasil, 2 gagal
    var confirmClear by remember { mutableStateOf(false) }

    val shown = remember(ui.logs, filter) {
        when (filter) {
            1 -> ui.logs.filter { it.level == "OK" }
            2 -> ui.logs.filter { it.level == "FAIL" }
            else -> ui.logs
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (!ui.logPermission) {
            Card(
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.log_permission_note),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = { openAllFilesAccess(context) }) {
                        Text(stringResource(R.string.perm_enable))
                    }
                }
            }
        }
        if (!ui.settings.logEnabled) {
            Text(
                stringResource(R.string.log_disabled_note),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }

        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(selected = filter == 0, onClick = { filter = 0 }, label = { Text(stringResource(R.string.filter_all)) })
            FilterChip(selected = filter == 1, onClick = { filter = 1 }, label = { Text(stringResource(R.string.filter_ok)) })
            FilterChip(selected = filter == 2, onClick = { filter = 2 }, label = { Text(stringResource(R.string.filter_fail)) })
        }
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(shown.joinToString("\n") { formatLog(it) }))
                Toast.makeText(context, context.getString(R.string.log_copied), Toast.LENGTH_SHORT).show()
            }, enabled = shown.isNotEmpty()) { Text(stringResource(R.string.copy)) }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.share_subject))
                    putExtra(Intent.EXTRA_TEXT, shown.joinToString("\n") { formatLog(it) })
                }
                context.startActivity(Intent.createChooser(send, context.getString(R.string.share_chooser)))
            }, enabled = shown.isNotEmpty()) { Text(stringResource(R.string.share)) }
            OutlinedButton(
                onClick = { confirmClear = true },
                enabled = ui.logs.isNotEmpty(),
            ) { Text(stringResource(R.string.delete_all)) }
        }

        if (shown.isEmpty()) {
            Text(
                stringResource(R.string.no_logs),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }

        LazyColumn(
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(shown) { e ->
                val color = when (e.level) {
                    "OK" -> GREEN
                    "FAIL" -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text(
                            "${logTime(e.time)} · ${e.type} · ${e.level}",
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                        )
                        Text(e.message, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.clear_title)) },
            text = { Text(stringResource(R.string.clear_message)) },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; vm.clearLogs() }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.confirm_no)) }
            },
        )
    }
}

private fun logTime(t: Long): String =
    java.text.SimpleDateFormat("dd MMM HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(t))

fun openAllFilesAccess(context: android.content.Context) {
    val uri = Uri.parse("package:${context.packageName}")
    try {
        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri))
    } catch (e: Exception) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}
