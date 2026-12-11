package com.example.taskprocessmanager

import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Menyimpan permintaan koneksi yang sedang dibuka dari notifikasi. */
object ApcUi {
    val pending = mutableStateOf<String?>(null)

    fun fromIntent(i: Intent?) {
        val id = i?.getStringExtra(Apc.EXTRA_REQ) ?: return
        pending.value = id
        i.removeExtra(Apc.EXTRA_REQ)
    }
}

private class PickApp(val pkg: String, val label: String, val icon: Bitmap?)

/** "Izinkan Aplikasi HTML?" — pilih aplikasi tujuan, arah, dan jenis data. Task Process Manager sebagai perantara. */
@Composable
fun ApcApproveDialog(id: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val req = remember(id) { Apc.request(ctx, id) }
    if (req == null) {
        Toast.makeText(ctx, ctx.getString(R.string.apc_req_expired), Toast.LENGTH_LONG).show()
        onClose()
        return
    }
    val miniName = remember(req.mini) { MiniApps.get(req.mini)?.name ?: req.mini }
    val apps by produceState<List<PickApp>?>(null) {
        value = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(q, 0)
                .map { it.activityInfo.packageName to it }
                .filter { it.first != ctx.packageName }
                .distinctBy { it.first }
                .map { (pkg, ri) ->
                    PickApp(
                        pkg,
                        ri.loadLabel(pm).toString(),
                        try { ri.loadIcon(pm).toBitmap(48, 48) } catch (e: Exception) { null },
                    )
                }
                .sortedBy { it.label.lowercase() }
        }
    }
    var selected by remember { mutableStateOf<String?>(null) }
    var dir by remember { mutableStateOf(Apc.BOTH) }
    val types: SnapshotStateList<String> = remember { mutableStateListOf(*Apc.TYPES.toTypedArray()) }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.apc_notif_title)) },
        text = {
            Column {
                Text(stringResource(R.string.apc_dialog_msg, miniName))
                Text(
                    stringResource(R.string.apc_pick_app),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
                val list = apps
                if (list == null) {
                    Text(stringResource(R.string.loading_data))
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                        items(list, key = { it.pkg }) { a ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().clickable { selected = a.pkg },
                            ) {
                                RadioButton(selected = selected == a.pkg, onClick = { selected = a.pkg })
                                a.icon?.let { Image(it.asImageBitmap(), null, Modifier.size(28.dp)) }
                                Spacer(Modifier.width(8.dp))
                                Text(a.label, maxLines = 1)
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.apc_direction),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    for ((d, r) in listOf(Apc.IN to R.string.apc_dir_in, Apc.OUT to R.string.apc_dir_out, Apc.BOTH to R.string.apc_dir_both)) {
                        RadioButton(selected = dir == d, onClick = { dir = d })
                        Text(stringResource(r), modifier = Modifier.clickable { dir = d }.padding(end = 8.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(
                    stringResource(R.string.apc_types),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    for ((t, r) in listOf(Apc.TEXT to R.string.apc_type_text, Apc.LINK to R.string.apc_type_link, Apc.FILE to R.string.apc_type_file)) {
                        Checkbox(checked = t in types, onCheckedChange = { if (it) types.add(t) else types.remove(t) })
                        Text(stringResource(r), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 4.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selected != null && types.isNotEmpty(),
                onClick = {
                    val pkg = selected ?: return@TextButton
                    val label = apps?.firstOrNull { it.pkg == pkg }?.label ?: pkg
                    val ok = Apc.addConn(req.mini, Apc.Conn(pkg, label, dir, types.toSet()))
                    Apc.resolveReq(ctx, id)
                    TechLog.write("APC: aplikasi mini ${req.mini} disambungkan ke $pkg ($dir, ${types.joinToString(",")}) ok=$ok")
                    Thread { MiniApps.syncShortcuts(ctx) }.start()
                    Toast.makeText(ctx, ctx.getString(if (ok) R.string.apc_done else R.string.apc_fail), Toast.LENGTH_LONG).show()
                    onClose()
                },
            ) { Text(stringResource(R.string.apc_allow)) }
        },
        dismissButton = {
            TextButton(onClick = {
                Apc.resolveReq(ctx, id)
                TechLog.write("APC: permintaan aplikasi mini ${req.mini} ditolak")
                onClose()
            }) { Text(stringResource(R.string.apc_deny)) }
        },
    )
}
