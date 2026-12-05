package com.example.taskprocessmanager

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File

private class InfoRow(val label: String, val value: String)

private fun maxCpuGhz(): String? {
    var best = 0L
    try {
        File("/sys/devices/system/cpu").listFiles()?.forEach { d ->
            if (d.name.startsWith("cpu") && d.name.drop(3).all { it.isDigit() }) {
                val f = File(d, "cpufreq/cpuinfo_max_freq")
                if (f.canRead()) best = maxOf(best, f.readText().trim().toLongOrNull() ?: 0L)
            }
        }
    } catch (e: Exception) {
        // tidak terbaca di HP ini
    }
    return if (best > 0L) "%.2f GHz".format(best / 1_000_000.0) else null
}

private fun loadAbout(ctx: Context): List<InfoRow> {
    val rows = ArrayList<InfoRow>()

    val phoneName = try {
        Settings.Global.getString(ctx.contentResolver, "device_name")
    } catch (e: Exception) {
        null
    }
    rows.add(InfoRow(ctx.getString(R.string.about_phone_name), phoneName?.takeIf { it.isNotBlank() } ?: Build.MODEL))

    val maker = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
    rows.add(InfoRow(ctx.getString(R.string.about_model), "$maker ${Build.MODEL}"))
    rows.add(InfoRow(ctx.getString(R.string.about_android), "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"))
    if (Build.VERSION.SECURITY_PATCH.isNotBlank()) {
        rows.add(InfoRow(ctx.getString(R.string.about_patch), Build.VERSION.SECURITY_PATCH))
    }
    rows.add(InfoRow(ctx.getString(R.string.about_build_number), Build.DISPLAY))
    System.getProperty("os.version")?.takeIf { it.isNotBlank() }?.let {
        rows.add(InfoRow(ctx.getString(R.string.about_kernel), it))
    }

    val cpu = ArrayList<String>()
    cpu.add(ctx.getString(R.string.about_cores, Runtime.getRuntime().availableProcessors()))
    Build.SUPPORTED_ABIS.firstOrNull()?.let { cpu.add(it) }
    if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL.isNotBlank() && Build.SOC_MODEL != "unknown") {
        cpu.add((Build.SOC_MANUFACTURER.takeIf { it != "unknown" }?.plus(" ") ?: "") + Build.SOC_MODEL)
    } else if (Build.HARDWARE.isNotBlank()) {
        cpu.add(Build.HARDWARE)
    }
    maxCpuGhz()?.let { cpu.add(it) }
    rows.add(InfoRow(ctx.getString(R.string.about_cpu), cpu.joinToString(" · ")))

    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo()
    am.getMemoryInfo(mi)
    rows.add(InfoRow(ctx.getString(R.string.about_memory), formatBytes(mi.totalMem)))

    try {
        val st = StatFs(Environment.getDataDirectory().path)
        val total = st.totalBytes
        val used = total - st.availableBytes
        rows.add(InfoRow(ctx.getString(R.string.about_storage), ctx.getString(R.string.about_storage_value, formatBytes(total), formatBytes(used))))
    } catch (e: Exception) {
        // abaikan
    }

    try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        rows.add(InfoRow(ctx.getString(R.string.about_app), "${pi.versionName} · build ${pi.longVersionCode}"))
    } catch (e: Exception) {
        // abaikan
    }
    return rows
}

/** Tentang Ponsel: informasi perangkat. Hanya-baca, tanpa izin khusus. */
@Composable
fun AboutPhoneScreen() {
    val ctx = LocalContext.current
    val rows = remember(ctx) { loadAbout(ctx) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { r ->
                    Row {
                        Text(
                            r.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(0.4f),
                        )
                        Text(r.value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.6f))
                    }
                }
            }
        }
        Text(
            stringResource(R.string.about_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
