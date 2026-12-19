package com.example.taskprocessmanager

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class MiniItem(val app: MiniApp, val icon: android.graphics.Bitmap, val perms: Map<String, String>, val cache: Long, val bg: Boolean, val conns: List<Apc.Conn>)

/** Daftar Aplikasi Mini: Buka, Ubah nama, Hapus (dipindah ke TMP, bisa dipulihkan). */
@Composable
fun MiniAppsScreen() {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val items by produceState<List<MiniItem>?>(null, refresh) {
        value = withContext(Dispatchers.IO) {
            MiniApps.syncShortcuts(ctx)
            MiniApps.list().map { MiniItem(it, MiniApps.icon(ctx, it.code), PermStore.granted(it.code), MiniApps.cacheSize(it.code), MiniApps.isBackground(it.code), Apc.conns(it.code)) }
        }
    }
    var renaming by remember { mutableStateOf<MiniApp?>(null) }
    var deleting by remember { mutableStateOf<MiniApp?>(null) }
    var permFor by remember { mutableStateOf<MiniApp?>(null) }
    var taskCode by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var eventsFor by remember { mutableStateOf<MiniApp?>(null) }
    var versionsFor by remember { mutableStateOf<MiniApp?>(null) }
    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { taskCode = Apc.newCode(ctx) }
    val list = items

    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.mini_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        var seg by remember { mutableIntStateOf(Downloader.segments(ctx)) }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.dl_seg_label, seg), modifier = Modifier.weight(1f))
            TextButton(onClick = { seg = (seg - 1).coerceAtLeast(1); Downloader.setSegments(ctx, seg) }) { Text("−") }
            TextButton(onClick = { seg = (seg + 1).coerceAtMost(16); Downloader.setSegments(ctx, seg) }) { Text("+") }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedButton(onClick = {
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    taskCode = Apc.newCode(ctx)
                }
            }) { Text(stringResource(R.string.apc_make)) }
            Text(
                stringResource(R.string.apc_make_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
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

    taskCode?.let { (c, exp) ->
        var left by remember(c) { mutableIntStateOf(((exp - System.currentTimeMillis()) / 1000).toInt()) }
        androidx.compose.runtime.LaunchedEffect(c) {
            while (left > 0) {
                kotlinx.coroutines.delay(1000)
                left = ((exp - System.currentTimeMillis()) / 1000).toInt()
            }
            Apc.cancelCode(ctx)
            taskCode = null
        }
        AlertDialog(
            onDismissRequest = { Apc.cancelCode(ctx); taskCode = null },
            title = { Text(stringResource(R.string.apc_make)) },
            text = {
                Column {
                    Text(c, style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.apc_code_left, left.coerceAtLeast(0)), modifier = Modifier.padding(top = 8.dp))
                    Text(
                        stringResource(R.string.apc_code_how),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { Apc.cancelCode(ctx); taskCode = null }) { Text(stringResource(R.string.close)) } },
        )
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
            onEvents = { eventsFor = app },
            onVersions = { versionsFor = app },
            conns = list?.firstOrNull { it.app.code == app.code }?.conns ?: emptyList(),
            onRevokeConn = { Apc.removeConn(app.code, it); Thread { MiniApps.syncShortcuts(ctx) }.start(); refresh++ },
            onRevoke = { PermStore.revoke(app.code, it); MiniNotify.onRevoked(ctx, app.code, it); refresh++ },
            bg = list?.firstOrNull { it.app.code == app.code }?.bg ?: false,
            onBg = { MiniApps.setBackground(app.code, it); refresh++ },
            onClearCache = { MiniApps.clearCache(app.code); MiniApps.requestWebCacheClear(ctx); refresh++ },
            onPin = {
                if (!MiniApps.pinShortcut(ctx, app)) {
                    Toast.makeText(ctx, ctx.getString(R.string.mini_pin_unsupported), Toast.LENGTH_LONG).show()
                }
            },
            onClose = { permFor = null },
        )
    }
    eventsFor?.let { app -> EventsDialog(app) { eventsFor = null } }
    versionsFor?.let { app ->
        var picked by remember(app.code) { mutableStateOf<String?>(null) }
        val vs = remember(app.code, refresh) { MiniApps.versions(app.code) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val p = picked
        if (p != null) {
            AlertDialog(
                onDismissRequest = { picked = null },
                title = { Text(stringResource(R.string.mini_versions)) },
                text = { Text(stringResource(R.string.mini_versions_q, p)) },
                confirmButton = {
                    TextButton(onClick = {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { MiniApps.rollback(ctx, app.code, p) }
                            Toast.makeText(ctx, if (ok) ctx.getString(R.string.mini_versions_done, p) else ctx.getString(R.string.mini_update_fail), Toast.LENGTH_LONG).show()
                            picked = null
                            refresh++
                        }
                    }) { Text(stringResource(R.string.mini_versions_go)) }
                },
                dismissButton = { TextButton(onClick = { picked = null }) { Text(stringResource(R.string.close)) } },
            )
        } else {
            AlertDialog(
                onDismissRequest = { versionsFor = null },
                title = { Text(stringResource(R.string.mini_versions) + " – " + app.name) },
                text = {
                    Column {
                        if (vs.isEmpty()) Text(stringResource(R.string.mini_versions_none))
                        for (v in vs) TextButton(onClick = { picked = v }) { Text(v) }
                    }
                },
                confirmButton = { TextButton(onClick = { versionsFor = null }) { Text(stringResource(R.string.close)) } },
            )
        }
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
    conns: List<Apc.Conn>,
    onRevokeConn: (String) -> Unit,
    onEvents: () -> Unit,
    onVersions: () -> Unit,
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
                                PermStore.DOWNLOAD -> stringResource(R.string.mini_perm_download)
                                PermStore.NOTIFY -> stringResource(R.string.mini_perm_notify)
                                PermStore.NOTIFY_STICKY -> stringResource(R.string.mini_perm_notify_sticky)
                                PermStore.SYSINFO -> stringResource(R.string.mini_perm_sysinfo)
                                PermStore.MABAR -> stringResource(R.string.mini_perm_mabar)
                                PermStore.LOCATION -> stringResource(R.string.mini_perm_location)
                                PermStore.CAMERA -> stringResource(R.string.mini_perm_camera)
                                PermStore.VIBRATE -> stringResource(R.string.mini_perm_vibrate)
                                else -> stringResource(R.string.mini_perm_media)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onRevoke(type) }) { Text(stringResource(R.string.mini_revoke)) }
                    }
                }
                Text(
                    stringResource(R.string.apc_title),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
                for (c in conns) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            c.label.ifEmpty { c.pkg } + " – " + stringResource(
                                when (c.dir) { Apc.IN -> R.string.apc_dir_in; Apc.OUT -> R.string.apc_dir_out; else -> R.string.apc_dir_both },
                            ) + " – " + c.types.joinToString(", ") {
                                ctx.getString(when (it) { Apc.TEXT -> R.string.apc_type_text; Apc.LINK -> R.string.apc_type_link; else -> R.string.apc_type_file })
                            },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { onRevokeConn(c.pkg) }) { Text(stringResource(R.string.mini_revoke)) }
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
                    Text(stringResource(R.string.ev_title), modifier = Modifier.weight(1f))
                    TextButton(onClick = onEvents) { Text(stringResource(R.string.ev_open)) }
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.mini_versions), modifier = Modifier.weight(1f))
                    TextButton(onClick = onVersions) { Text(stringResource(R.string.ev_open)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

/** Kejadian Mini Aplikasi (terdekripsi): Semua / Besar / Kecil, dengan Salin dan Bagikan. */
@Composable
private fun EventsDialog(app: MiniApp, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var filter by remember { mutableIntStateOf(0) }
    val all by produceState<List<MiniEvents.Ev>?>(null) { value = withContext(Dispatchers.IO) { MiniEvents.read(app.code) } }
    val list = all?.filter { filter == 0 || (filter == 1) == it.major }
    fun textOf(): String = list.orEmpty().joinToString("\n") { "${it.day} ${it.time} [${if (it.major) "B" else "K"}] ${it.msg}" }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.ev_title) + " – " + app.name) },
        text = {
            Column {
                Row {
                    TextButton(onClick = { filter = 0 }) { Text(stringResource(R.string.ev_all) + if (filter == 0) " •" else "") }
                    TextButton(onClick = { filter = 1 }) { Text(stringResource(R.string.ev_major) + if (filter == 1) " •" else "") }
                    TextButton(onClick = { filter = 2 }) { Text(stringResource(R.string.ev_minor) + if (filter == 2) " •" else "") }
                }
                when {
                    list == null -> Text(stringResource(R.string.loading_data))
                    list.isEmpty() -> Text(stringResource(R.string.ev_empty))
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(list.take(300)) { e ->
                            Text(
                                "${e.day} ${e.time} [${if (e.major) "B" else "K"}] ${e.msg}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("kejadian", textOf()))
                    Toast.makeText(ctx, ctx.getString(R.string.ev_copied), Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.ev_copy)) }
                TextButton(onClick = {
                    val i = android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, textOf().take(100_000))
                    ctx.startActivity(android.content.Intent.createChooser(i, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text(stringResource(R.string.ev_share)) }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}
