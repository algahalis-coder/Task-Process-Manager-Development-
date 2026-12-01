package com.example.taskprocessmanager

import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogEntry(
    val time: Long,
    /** KILL, SHIZUKU, atau ERROR. */
    val type: String,
    /** OK, FAIL, atau INFO. */
    val level: String,
    val message: String,
)

private val displayFmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }

/** Format satu baris log untuk ditampilkan, disalin, atau dibagikan. */
fun formatLog(e: LogEntry): String =
    "${displayFmt.get()!!.format(Date(e.time))} | ${e.type} | ${e.level} | ${e.message}"

/**
 * Menyimpan log ke /storage/emulated/0/Task Process Manager/log/log-YYYY-MM-DD.txt
 * (butuh izin "Akses semua file"). Tanpa izin, entri ditahan di memori
 * dan ditulis saat izin sudah diberikan.
 */
class LogManager {

    private val dir: File
        get() = File(Environment.getExternalStorageDirectory(), "Task Process Manager/log")

    private val unsaved = ArrayList<LogEntry>()
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun hasPermission(): Boolean = Environment.isExternalStorageManager()

    @Synchronized
    fun append(e: LogEntry) {
        unsaved.add(e)
        flush()
    }

    /** Tulis entri yang tertahan jika izin sudah ada. */
    @Synchronized
    fun flush() {
        if (unsaved.isEmpty() || !hasPermission()) return
        try {
            dir.mkdirs()
            unsaved.groupBy { dayFmt.format(Date(it.time)) }.forEach { (day, list) ->
                val text = list.joinToString(separator = "") { serialize(it) + "\n" }
                File(dir, "log-$day.txt").appendText(text)
            }
            unsaved.clear()
        } catch (ex: Exception) {
            // coba lagi pada penulisan berikutnya
        }
    }

    /** Semua log (terbaru di atas), gabungan file dan entri yang belum tersimpan. */
    @Synchronized
    fun load(limit: Int = 2000): List<LogEntry> {
        val result = ArrayList<LogEntry>()
        if (hasPermission()) {
            try {
                dir.listFiles { f -> f.name.startsWith("log-") && f.name.endsWith(".txt") }
                    ?.sortedByDescending { it.name }
                    ?.forEach { f ->
                        f.readLines().asReversed().forEach { line ->
                            parse(line)?.let { result.add(it) }
                        }
                    }
            } catch (ex: Exception) {
                // abaikan file rusak
            }
        }
        result.addAll(unsaved)
        return result.sortedByDescending { it.time }.take(limit)
    }

    @Synchronized
    fun clearAll() {
        unsaved.clear()
        if (!hasPermission()) return
        try {
            dir.listFiles { f -> f.name.startsWith("log-") && f.name.endsWith(".txt") }
                ?.forEach { it.delete() }
        } catch (ex: Exception) {
            // abaikan
        }
    }

    /** Hapus file log yang lebih tua dari [maxDays] hari. */
    @Synchronized
    fun cleanupOld(maxDays: Int = 30) {
        if (!hasPermission()) return
        val limit = System.currentTimeMillis() - maxDays * 24L * 60 * 60 * 1000
        try {
            dir.listFiles { f -> f.name.startsWith("log-") && f.name.endsWith(".txt") }
                ?.filter { it.lastModified() < limit }
                ?.forEach { it.delete() }
        } catch (ex: Exception) {
            // abaikan
        }
    }

    private fun serialize(e: LogEntry): String {
        val msg = e.message.replace('\n', ' ').replace('\t', ' ')
        return "${timeFmt.format(Date(e.time))}\t${e.type}\t${e.level}\t$msg"
    }

    private fun parse(line: String): LogEntry? {
        val p = line.split('\t', limit = 4)
        if (p.size < 4) return null
        val t = try {
            timeFmt.parse(p[0])?.time
        } catch (ex: Exception) {
            null
        } ?: return null
        return LogEntry(t, p[1], p[2], p[3])
    }
}
