package com.example.taskprocessmanager

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** Muncul setelah pasang ulang bila salinan data ditemukan di .lib32/Database. */
@Composable
fun RestoreDialog(vm: MonitorViewModel) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.restore_title)) },
        text = { Text(stringResource(R.string.restore_body)) },
        confirmButton = { TextButton(onClick = { vm.resolveRestore(true) }) { Text(stringResource(R.string.restore_yes)) } },
        dismissButton = { TextButton(onClick = { vm.resolveRestore(false) }) { Text(stringResource(R.string.restore_no)) } },
    )
}
