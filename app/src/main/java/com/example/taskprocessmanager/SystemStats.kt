package com.example.taskprocessmanager

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import java.io.File

data class SystemSnapshot(
    val ramTotal: Long,
    val ramAvailable: Long,
    val lowMemory: Boolean,
    val storageTotal: Long,
    val storageFree: Long,
    val batteryPercent: Int,
    val batteryTempC: Float,
    val charging: Boolean,
    val appCpuPercent: Float,
    val appPssKb: Long,
    val appThreads: Int,
    val appUptimeSec: Long,
    val cores: Int,
) {
    val ramUsedPercent: Float
        get() = if (ramTotal > 0) (ramTotal - ramAvailable) * 100f / ramTotal else 0f

    val storageUsedPercent: Float
        get() = if (storageTotal > 0) (storageTotal - storageFree) * 100f / storageTotal else 0f
}

data class RecentApp(
    val label: String,
    val packageName: String,
    val lastUsed: Long,
    val foregroundMs: Long,
)

/**
 * Mengumpulkan statistik sistem yang masih boleh dibaca aplikasi biasa
 * (tanpa root) di Android modern.
 */
class StatsCollector(private val context: Context) {

    private val activityManager =
        context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private var lastCpuMs = Process.getElapsedCpuTime()
    private var lastWallMs = SystemClock.elapsedRealtime()

    fun collect(): SystemSnapshot {
        // RAM sistem
        val mi = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(mi)

        // Penyimpanan
        val stat = StatFs(Environment.getDataDirectory().path)

        // Baterai (sticky broadcast, tidak perlu receiver)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val temp = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        // CPU proses aplikasi ini: selisih waktu CPU / selisih waktu nyata / jumlah core
        val nowCpu = Process.getElapsedCpuTime()
        val nowWall = SystemClock.elapsedRealtime()
        val dWall = (nowWall - lastWallMs).coerceAtLeast(1L)
        val cpuPercent = ((nowCpu - lastCpuMs).toFloat() / dWall / cores * 100f).coerceIn(0f, 100f)
        lastCpuMs = nowCpu
        lastWallMs = nowWall

        // Memori proses aplikasi ini (PSS, KB)
        val pss = try {
            activityManager.getProcessMemoryInfo(intArrayOf(Process.myPid()))
                .firstOrNull()?.totalPss?.toLong() ?: 0L
        } catch (e: Exception) {
            0L
        }

        return SystemSnapshot(
            ramTotal = mi.totalMem,
            ramAvailable = mi.availMem,
            lowMemory = mi.lowMemory,
            storageTotal = stat.totalBytes,
            storageFree = stat.availableBytes,
            batteryPercent = percent,
            batteryTempC = temp,
            charging = charging,
            appCpuPercent = cpuPercent,
            appPssKb = pss,
            appThreads = readThreadCount(),
            appUptimeSec = (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000,
            cores = cores,
        )
    }

    private fun readThreadCount(): Int = try {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Threads:") }
                ?.substringAfter(":")?.trim()?.toIntOrNull()
        } ?: Thread.getAllStackTraces().size
    } catch (e: Exception) {
        Thread.getAllStackTraces().size
    }
}

/** Apakah pengguna sudah memberi "Akses penggunaan" untuk aplikasi ini? */
@Suppress("DEPRECATION")
fun hasUsageAccess(context: Context): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    val mode = appOps.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        context.packageName,
    )
    return mode == AppOpsManager.MODE_ALLOWED
}

/** Daftar aplikasi yang dipakai dalam 24 jam terakhir (butuh Akses penggunaan). */
fun loadRecentApps(context: Context, limit: Int = 15): List<RecentApp> {
    val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    val end = System.currentTimeMillis()
    val start = end - 24L * 60 * 60 * 1000
    val pm = context.packageManager

    return usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end)
        .orEmpty()
        .filter { it.totalTimeInForeground > 0 }
        .groupBy { it.packageName }
        .map { (pkg, list) ->
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Exception) {
                pkg
            }
            RecentApp(
                label = label,
                packageName = pkg,
                lastUsed = list.maxOf { it.lastTimeUsed },
                foregroundMs = list.sumOf { it.totalTimeInForeground },
            )
        }
        .sortedByDescending { it.lastUsed }
        .take(limit)
}
