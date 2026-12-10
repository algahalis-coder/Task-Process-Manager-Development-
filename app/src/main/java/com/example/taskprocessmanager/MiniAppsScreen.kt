package com.example.taskprocessmanager

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class MiniItem(val app: MiniApp, val icon: android.graphics.Bitmap, val perms: Map<String, String>, val cache: Long, val bg: Boolean)

/** Daftar Aplikasi Mini: Buka, Ubah nama, Hapus (dipindah ke TMP, bisa dipulihkan). */
@Composable
fun MiniAppsScreen() {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val items by produceState<List<MiniItem>?>(null, refresh) {
        value = withContext(Dispatchers.IO) {
            MiniApps.syncShortcuts(ctx)
            MiniApps.list().map { MiniItem(it, MiniApps.icon(ctx, it.code), PermStore.granted(it.code), MiniApps.cacheSize(it.code), MiniApps.isBackground(it.code)) }
        }
    }
    var renaming by remember { mutableStateOf<MiniApp?>(null) }
    var deleting by remember { mutableStateOf<MiniApp?>(null) }
    var permFor by remember { mutableStateOf<MiniApp?>(null) }
    val list = items

    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.mini_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        when {
            list == null -> Text(stringResource(R.string.loading_data), modifier = Modifier.padding(16.dp))
            list.isEmpty() -> Text(stringResource(R.string.mini_empty), modifier = Modifier.padding(16.dp))
            else -> LazyColumn(Modifier.fillMaxWidth()) {
                items(list, key = { it.app.code }) { it ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(it.icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(40.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(it.app.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                                Text(
                                    it.app.code,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                            Button(onClick = {
                                if (!MiniApps.launch(ctx, it.app)) {
                                    Toast.makeText(ctx, ctx.getString(R.string.mini_too_many), Toast.LENGTH_LONG).show()
                                }
                            }) { Text(stringResource(R.string.mini_open)) }
                            OutlinedButton(onClick = { renaming = it.app }) { Text(stringResource(R.string.mini_rename)) }
                            OutlinedButton(onClick = { permFor = it.app }) {
                                Text(stringResource(R.string.mini_info) + if (it.perms.isNotEmpty()) " (${it.perms.size})" else "")
                            }
                            OutlinedButton(onClick = { deleting = it.app }) { Text(stringResource(R.string.delete)) }
                        }
                    }
                }
            }
        }
    }

    renaming?.let { app ->
        var text by remember(app.code) { mutableStateOf(app.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.mini_rename)) },
            text = {
                OutlinedTextField(text, { text = it.take(40) }, singleLine = true, label = { Text(stringResource(R.string.mini_name)) })
            },
            confirmButton = {
                TextButton(onClick = {
                    MiniApps.rename(app.code, text)
                    renaming = null
                    refresh++
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.close)) } },
        )
    }
    permFor?.let { app ->
        val cur = list?.firstOrNull { it.app.code == app.code }?.perms ?: emptyMap()
        val cacheBytes = list?.firstOrNull { it.app.code == app.code }?.cache ?: 0L
        PermDialog(
            app, cur, cacheBytes,
            onRevoke = { PermStore.revoke(app.code, it); refresh++ },
            bg = list?.firstOrNull { it.app.code == app.code }?.bg ?: false,
            onBg = { MiniApps.setBackground(app.code, it); refresh++ },
            onClearCache = { MiniApps.clearCache(app.code); refresh++ },
            onPin = {
                if (!MiniApps.pinShortcut(ctx, app)) {
                    Toast.makeText(ctx, ctx.getString(R.string.mini_pin_unsupported), Toast.LENGTH_LONG).show()
                }
            },
            onClose = { permFor = null },
        )
    }
    deleting?.let { app ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.mini_delete_q, app.name)) },
            confirmButton = {
                TextButton(onClick = {
                    MiniApps.delete(app.code)
                    deleting = null
                    refresh++
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun PermDialog(
    app: MiniApp,
    perms: Map<String, String>,
    cacheBytes: Long,
    bg: Boolean,
    onBg: (Boolean) -> Unit,
    onRevoke: (String) -> Unit,
    onClearCache: () -> Unit,
    onPin: () -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.mini_info) + " – " + app.name) },
        text = {
            Column {
                if (perms.isEmpty()) Text(stringResource(R.string.mini_perm_none))
                for ((type, value) in perms) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when (type) {
                                PermStore.INTERNET -> stringResource(R.string.mini_perm_internet, value)
                                PermStore.STORAGE -> stringResource(R.string.mini_perm_storage)
                                else -> stringResource(R.string.mini_perm_media)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onRevoke(type) }) { Text(stringResource(R.string.mini_revoke)) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.mini_bg))
                        Text(
                            stringResource(R.string.mini_bg_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    androidx.compose.material3.Switch(checked = bg, onCheckedChange = onBg)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Text(stringResource(R.string.mini_pin), modifier = Modifier.weight(1f))
                    TextButton(onClick = onPin) { Text(stringResource(R.string.mini_pin_add)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.mini_cache, android.text.format.Formatter.formatShortFileSize(ctx, cacheBytes)),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClearCache, enabled = cacheBytes > 0) { Text(stringResource(R.string.mini_cache_clear)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}
