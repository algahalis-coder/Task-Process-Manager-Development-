package com.example.taskprocessmanager

import android.app.ActivityManager
import android.content.Context
import android.net.TrafficStats
import org.json.JSONObject
import java.io.File

/**
 * Angka ringkasan seluruh HP untuk Mini Aplikasi (TPM.ReadMemory / ReadCPU / ReadNetwork). Hanya angka total, tanpa nama aplikasi.
 * CPU total dibaca proses utama TPM (lewat Shizuku) lalu dititipkan lewat berkas kecil; proses :mini tidak pernah menyentuh Shizuku.
 */
object SysInfo {
    private const val CPU_FILE = "sysinfo_cpu"
    private const val CPU_FRESH_MS = 15_000L

    /** Dipanggil proses utama setiap kali persen CPU total dihitung. */
    fun writeCpu(ctx: Context, pct: Float) {
        try {
            File(ctx.filesDir, CPU_FILE).writeText("$pct|${System.currentTimeMillis()}")
        } catch (e: Exception) {
            // titipan CPU gagal; ReadCPU akan mengembalikan null
        }
    }

    fun cpu(ctx: Context): JSONObject {
        val o = JSONObject()
        try {
            val parts = File(ctx.filesDir, CPU_FILE).takeIf { it.isFile }?.readText()?.split("|")
            val pct = parts?.getOrNull(0)?.toFloatOrNull()
            val t = parts?.getOrNull(1)?.toLongOrNull() ?: 0L
            if (pct != null && System.currentTimeMillis() - t <= CPU_FRESH_MS) {
                o.put("persen", Math.round(pct * 10) / 10.0)
            } else {
                o.put("persen", JSONObject.NULL).put("alasan", "pemantauan TPM tidak aktif")
            }
        } catch (e: Exception) {
            o.put("persen", JSONObject.NULL).put("alasan", "tidak terbaca")
        }
        o.put("inti", Runtime.getRuntime().availableProcessors())
        return o
    }

    fun memory(ctx: Context): JSONObject {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        val mb = 1024L * 1024L
        val total = mi.totalMem / mb
        val free = mi.availMem / mb
        val used = total - free
        return JSONObject().put("total", total).put("dipakai", used).put("bebas", free)
            .put("persen", if (total > 0) Math.round(used * 1000.0 / total) / 10.0 else 0.0)
    }

    /** Kecepatan dihitung dari dua pembacaan berselang ±500 ms, jadi memblokir sebentar (panggil dari thread latar). */
    fun network(): JSONObject {
        val rx0 = TrafficStats.getTotalRxBytes()
        val tx0 = TrafficStats.getTotalTxBytes()
        val t0 = System.nanoTime()
        Thread.sleep(500)
        val rx1 = TrafficStats.getTotalRxBytes()
        val tx1 = TrafficStats.getTotalTxBytes()
        val dt = (System.nanoTime() - t0) / 1e9
        val ok = rx0 != TrafficStats.UNSUPPORTED.toLong() && tx0 != TrafficStats.UNSUPPORTED.toLong() && dt > 0
        val o = JSONObject()
        if (ok) {
            o.put("unduhBps", Math.max(0.0, (rx1 - rx0) / dt).toLong()).put("unggahBps", Math.max(0.0, (tx1 - tx0) / dt).toLong())
                .put("totalUnduh", rx1).put("totalUnggah", tx1)
        } else {
            o.put("unduhBps", JSONObject.NULL).put("unggahBps", JSONObject.NULL).put("alasan", "tidak didukung HP ini")
        }
        return o
    }
}
