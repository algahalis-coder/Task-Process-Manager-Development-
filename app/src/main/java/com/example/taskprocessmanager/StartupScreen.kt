package com.example.taskprocessmanager

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class StartupApp(
    val pkg: String,
    val label: String,
    val receivers: List<String>, // "paket/kelas"
    val enabledCount: Int,
    val locked: Boolean,
) {
    val disabled get() = enabledCount == 0
}

private fun loadStartup(ctx: Context, vm: MonitorViewModel): List<StartupApp> {
    val pm = ctx.packageManager
    val protectedSet = protectedPackages(ctx)
    val flags = PackageManager.MATCH_DISABLED_COMPONENTS or
        PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
    val byPkg = LinkedHashMap<String, MutableMap<String, Boolean>>()
    for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED)) {
        val list = try {
            pm.queryBroadcastReceivers(Intent(action), PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } catch (e: Exception) {
            emptyList()
        }
        for (ri in list) {
            val ai = ri.activityInfo ?: continue
            val cn = ComponentName(ai.packageName, ai.name)
            val on = try {
                when (pm.getComponentEnabledSetting(cn)) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> ai.enabled
                    else -> false
                }
            } catch (e: Exception) {
                ai.enabled
            }
            byPkg.getOrPut(ai.packageName) { LinkedHashMap() }[ai.name] = on
        }
    }
    val out = ArrayList<StartupApp>()
    for ((pkg, comps) in byPkg) {
        val appInfo = try {
            pm.getApplicationInfo(pkg, 0)
        } catch (e: Exception) {
            continue
        }
        if ((appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
        out.add(
            StartupApp(
                pkg = pkg,
                label = vm.resolver.label(pkg),
                receivers = comps.keys.map { "$pkg/$it" },
                enabledCount = comps.values.count { it },
                locked = pkg in protectedSet,
            ),
        )
    }
    return out.sortedBy { it.label.lowercase() }
}

/** Aplikasi Startup: aplikasi yang mendaftar jalan otomatis saat HP menyala. */
@Composable
fun StartupScreen(ui: UiState, vm: MonitorViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<StartupApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var filter by remember { mutableIntStateOf(0) } // 0 Semua, 1 Aktif, 2 Dinonaktifkan
    var confirm by remember { mutableStateOf<StartupApp?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val ready = ui.shizuku == ShizukuStatus.READY

    LaunchedEffect(tick) {
        apps = withContext(Dispatchers.Default) { loadStartup(ctx, vm) }
        loading = false
    }

    fun run(targets: List<StartupApp>, enable: Boolean) {
        if (busy || targets.isEmpty()) return
        busy = true
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                vm.setComponentsRaw(targets.flatMap { it.receivers }.joinToString(","), enable)
            }
            busy = false
            val head = raw?.lineSequence()?.firstOrNull().orEmpty()
            val okN = head.substringBefore('/').toIntOrNull() ?: 0
            val total = head.substringAfter('/', "0").toIntOrNull() ?: 0
            message = when {
                raw == null -> ctx.getString(R.string.startup_no_service)
                okN == total && total > 0 -> ctx.getString(R.string.startup_done, okN)
                else -> ctx.getString(R.string.startup_partial, okN, total) +
                    (raw.lineSequence().drop(1).firstOrNull()?.let { "\n" + it.substringAfterLast('/').take(160) } ?: "")
            }
            tick++
        }
    }

    val shown = apps.filter {
        when (filter) {
            1 -> !it.disabled
            2 -> it.disabled
            else -> true
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(R.string.startup_all, R.string.startup_on, R.string.startup_off).forEachIndexed { i, r ->
                FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(stringResource(r)) })
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = { run(apps.filter { it.disabled && !it.locked }, true) },
                enabled = ready && !busy && apps.any { it.disabled && !it.locked },
            ) { Text(stringResource(R.string.startup_enable_all)) }
        }
        if (!ready) {
            Text(
                stringResource(R.string.startup_need_shizuku),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (!loading && shown.isEmpty()) {
            Text(
                stringResource(R.string.startup_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(shown, key = { it.pkg }) { a ->
                val running = ui.processes.any { it.pkg == a.pkg }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AppIcon(a.pkg, vm.resolver, 36.dp)
                    Column(Modifier.weight(1f)) {
                        Text(a.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                        Text(
                            buildString {
                                append(stringResource(if (a.disabled) R.string.startup_state_off else R.string.startup_state_on))
                                if (running) append(" · ").append(stringResource(R.string.startup_running))
                                if (a.locked) append(" · ").append(stringResource(R.string.startup_locked))
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (a.locked) {
                        Text("🔒")
                    } else if (a.disabled) {
                        Button(onClick = { run(listOf(a), true) }, enabled = ready && !busy) {
                            Text(stringResource(R.string.startup_enable))
                        }
                    } else {
                        OutlinedButton(onClick = { confirm = a }, enabled = ready && !busy) {
                            Text(stringResource(R.string.startup_disable))
                        }
                    }
                }
            }
        }
    }

    confirm?.let { a ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.startup_confirm_title, a.label)) },
            text = { Text(stringResource(R.string.startup_confirm_body)) },
            confirmButton = {
                TextButton(onClick = { confirm = null; run(listOf(a), false) }) {
                    Text(stringResource(R.string.startup_disable))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.menu_cancel)) }
            },
        )
    }
}
