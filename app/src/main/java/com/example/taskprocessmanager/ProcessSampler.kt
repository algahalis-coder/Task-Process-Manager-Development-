package com.example.taskprocessmanager

import android.content.Context
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.annotation.StringRes

/** Jumlah tick CPU per detik di kernel (biasanya 100). */
val CLOCK_HZ: Long = Os.sysconf(OsConstants._SC_CLK_TCK).coerceAtLeast(1)

enum class OomGroup(@StringRes val titleRes: Int) {
    SYSTEM(R.string.oom_system),
    FOREGROUND(R.string.oom_foreground),
    VISIBLE(R.string.oom_visible),
    SERVICE(R.string.oom_service),
    CACHED(R.string.oom_cached),
}

fun oomGroup(adj: Int): OomGroup = when {
    adj < 0 -> OomGroup.SYSTEM
    adj < 100 -> OomGroup.FOREGROUND
    adj < 300 -> OomGroup.VISIBLE
    adj < 700 -> OomGroup.SERVICE
    else -> OomGroup.CACHED
}

data class ProcessInfo(
    val pid: Int,
    val ppid: Int,
    /** Nama asli dari cmdline, atau [nama] untuk thread kernel. */
    val name: String,
    val state: Char,
    /** Persen dari 1 core (100% = satu core penuh), dari selisih dua sampel. */
    val cpuPercent: Float,
    val cpuTicks: Long,
    val rssKb: Long,
    val threads: Int,
    val startTicks: Long,
    val uid: Int,
    val oomAdj: Int,
    val arch: String,
    /** Nama paket jika dikenali sebagai aplikasi, selain itu null. */
    val pkg: String?,
    /** Nama label bawaan jika dikenali sebagai aplikasi, selain itu null. */
    val label: String?,
    /** Nama label buatan pengguna, jika ada. */
    val customLabel: String?,
    /** True jika proses ini milik aplikasi ini sendiri (termasuk proses :service Shizuku). */
    val isSelf: Boolean = false,
) {
    /** Baris kelompok buatan (mis. "Sistem") di Pohon Aplikasi, bukan proses sungguhan. */
    val isGroup: Boolean get() = pid < 0

    /** Aplikasi yang dikenali (bukan proses sistem). */
    val isApp: Boolean get() = label != null && !isGroup

    /** Hanya aplikasi yang dikenali, selain aplikasi ini sendiri, yang boleh dimatikan atau diberi mode. */
    val killable: Boolean get() = isApp && !isSelf

    /** Kunci penyimpanan nama label buatan: paket untuk aplikasi, nama proses untuk lainnya. */
    val labelKey: String get() = pkg ?: name

    val displayName: String get() = customLabel ?: label ?: name

    /** Teks kecil di bawah nama: nama asli, jika berbeda dari nama yang tampil. */
    val subText: String?
        get() = when {
            customLabel != null -> if (label != null) "$label · $name" else name
            label != null -> name
            else -> null
        }
}

fun stateText(ctx: Context, c: Char): String = when (c) {
    'R' -> ctx.getString(R.string.state_running)
    'S' -> ctx.getString(R.string.state_sleeping)
    'D' -> ctx.getString(R.string.state_disk_wait)
    'Z' -> ctx.getString(R.string.state_zombie)
    'T', 't' -> ctx.getString(R.string.state_stopped)
    'I' -> ctx.getString(R.string.state_idle)
    'X', 'x' -> ctx.getString(R.string.state_dead)
    else -> c.toString()
}

fun uidToName(uid: Int): String {
    if (uid < 0) return "-"
    val user = uid / 100000
    val app = uid % 100000
    return when {
        app == 0 -> "root"
        app == 1000 -> "system"
        app == 1001 -> "radio"
        app == 1002 -> "bluetooth"
        app == 1013 -> "media"
        app == 2000 -> "shell"
        app in 10000..19999 -> "u${user}_a${app - 10000}"
        app in 90000..99999 -> "u${user}_i${app - 90000}"
        else -> "uid$uid"
    }
}

/** Mengubah data mentah dari user service menjadi daftar proses dengan CPU%. */
class ProcessSampler {

    @Volatile
    private var prevTicks: Map<Int, Long> = emptyMap()

    @Volatile
    private var prevTime = 0L

    /** Lupakan sampel sebelumnya (mis. setelah jeda lama) supaya CPU% tidak menyesatkan. */
    fun reset() {
        prevTicks = emptyMap()
        prevTime = 0L
    }

    fun parse(
        raw: String,
        resolver: AppResolver,
        customLabels: Map<String, String>,
        selfPkg: String,
    ): List<ProcessInfo> {
        val now = SystemClock.elapsedRealtime()
        val dtSec = (now - prevTime) / 1000f
        val hasPrev = prevTime > 0L && dtSec > 0f

        val current = HashMap<Int, Long>()
        val result = ArrayList<ProcessInfo>()

        raw.lineSequence().forEach { line ->
            val p = line.split('\t', limit = 11)
            if (p.size < 11) return@forEach
            val pid = p[0].toIntOrNull() ?: return@forEach
            val ticks = p[3].toLongOrNull() ?: return@forEach

            current[pid] = ticks
            val before = prevTicks[pid]
            val cpu = if (hasPrev && before != null) {
                ((ticks - before) / CLOCK_HZ.toFloat() / dtSec * 100f).coerceAtLeast(0f)
            } else {
                0f
            }

            val name = p[10]
            val app = resolver.lookup(name)
            val key = app?.first ?: name

            result.add(
                ProcessInfo(
                    pid = pid,
                    ppid = p[1].toIntOrNull() ?: 0,
                    name = name,
                    state = p[2].firstOrNull() ?: '?',
                    cpuPercent = cpu,
                    cpuTicks = ticks,
                    rssKb = p[4].toLongOrNull() ?: 0L,
                    threads = p[5].toIntOrNull() ?: 0,
                    startTicks = p[6].toLongOrNull() ?: 0L,
                    uid = p[7].toIntOrNull() ?: -1,
                    oomAdj = p[8].toIntOrNull() ?: 0,
                    arch = p[9],
                    pkg = app?.first,
                    label = app?.second,
                    customLabel = customLabels[key],
                    isSelf = app?.first == selfPkg,
                ),
            )
        }

        prevTicks = current
        prevTime = now
        return result
    }
}
