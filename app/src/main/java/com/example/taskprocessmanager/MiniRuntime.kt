package com.example.taskprocessmanager

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.io.File
import org.json.JSONObject

/** Info proses hanya baca untuk Mini Aplikasi: proses :mini sendiri dan proses utama TPM. Tidak ada kendali. */
object MiniRuntime {
    private val prev = HashMap<Int, Pair<Long, Long>>() // pid -> (ticks, waktu)

    private fun read(pid: Int, label: String): JSONObject {
        val j = JSONObject().put("pid", pid).put("role", label)
        try {
            val stat = File("/proc/$pid/stat").readText()
            val close = stat.lastIndexOf(')')
            val f = stat.substring(close + 2).split(' ')
            val ticks = (f[11].toLongOrNull() ?: 0L) + (f[12].toLongOrNull() ?: 0L)
            val now = SystemClock.elapsedRealtime()
            val before = synchronized(this) { prev.put(pid, ticks to now) }
            val cpu = if (before != null && now > before.second) {
                ((ticks - before.first) / 100.0) / ((now - before.second) / 1000.0) * 100.0
            } else {
                0.0
            }
            val pageKb = (android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) / 1024).coerceAtLeast(1)
            val rss = File("/proc/$pid/statm").readText().trim().split(' ').getOrNull(1)?.toLongOrNull()?.times(pageKb) ?: -1L
            val name = try { File("/proc/$pid/cmdline").readText().trim('\u0000').substringBefore('\u0000') } catch (e: Exception) { "" }
            j.put("name", name).put("state", f[0]).put("threads", f[17].toIntOrNull() ?: 0)
                .put("rssKb", rss).put("cpuPercent", Math.round(cpu * 10) / 10.0)
        } catch (e: Exception) {
            j.put("error", "tidak terbaca")
        }
        return j
    }

    fun own(): String = read(Process.myPid(), "mini").toString()

    fun main(ctx: Context): String {
        return try {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val pid = am.runningAppProcesses?.firstOrNull { it.processName == ctx.packageName }?.pid
            if (pid == null) JSONObject().put("error", "tidak ditemukan").toString() else read(pid, "main").toString()
        } catch (e: Exception) {
            JSONObject().put("error", "tidak terbaca").toString()
        }
    }
}
