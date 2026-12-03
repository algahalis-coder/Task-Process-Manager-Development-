package com.example.taskprocessmanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * Membungkus halaman yang butuh Shizuku: jika belum siap, tampilkan petunjuk pengaktifan,
 * jika sudah siap, tampilkan isinya.
 */
@Composable
fun ShizukuGate(status: ShizukuStatus, vm: MonitorViewModel, content: @Composable () -> Unit) {
    if (status == ShizukuStatus.READY) {
        content()
    } else {
        ShizukuSetup(status, vm)
    }
}

@Composable
fun ShizukuSetup(status: ShizukuStatus, vm: MonitorViewModel) {
    val context = LocalContext.current
    val shizukuLaunch = remember {
        context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (status) {
            ShizukuStatus.NOT_RUNNING -> {
                Text(stringResource(R.string.shizuku_not_running_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.shizuku_not_running_body), style = MaterialTheme.typography.bodyMedium)
            }

            ShizukuStatus.NEED_PERMISSION -> {
                Text(stringResource(R.string.shizuku_need_permission_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.shizuku_need_permission_body), style = MaterialTheme.typography.bodyMedium)
            }

            ShizukuStatus.CONNECTING -> {
                Text(stringResource(R.string.shizuku_connecting_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.shizuku_connecting_body), style = MaterialTheme.typography.bodyMedium)
            }

            ShizukuStatus.FAILED -> {
                Text(stringResource(R.string.shizuku_failed_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.shizuku_failed_body), style = MaterialTheme.typography.bodyMedium)
            }

            ShizukuStatus.UNSUPPORTED -> {
                Text(stringResource(R.string.shizuku_unsupported_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.shizuku_unsupported_body), style = MaterialTheme.typography.bodyMedium)
            }

            ShizukuStatus.READY -> Unit
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (status == ShizukuStatus.NEED_PERMISSION) {
                Button(onClick = { vm.requestShizukuPermission() }) { Text(stringResource(R.string.grant_permission)) }
            }
            if (status == ShizukuStatus.NOT_RUNNING) {
                Button(onClick = {
                    val intent = shizukuLaunch
                        ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
                    context.startActivity(intent)
                }) {
                    Text(
                        stringResource(
                            if (shizukuLaunch != null) R.string.open_shizuku else R.string.download_shizuku,
                        ),
                    )
                }
            }
            OutlinedButton(onClick = { vm.refreshShizuku(force = true) }) {
                Text(stringResource(if (status == ShizukuStatus.FAILED) R.string.retry else R.string.check_again))
            }
        }

        val diag by vm.shizukuDiag.collectAsState()
        if (diag.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.diag_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("diagnosis", diag))
                }) { Text(stringResource(R.string.diag_copy)) }
            }
            SelectionContainer(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Text(diag, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}
