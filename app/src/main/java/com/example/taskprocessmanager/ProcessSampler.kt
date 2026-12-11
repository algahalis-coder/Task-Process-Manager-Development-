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

/** PID palsu untuk baris layanan (jauh di bawah nol, tidak bentrok dengan SYSTEM_GROUP_PID). */
const val SERVICE_PID_BASE = -2_000_000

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
    /** True jika ini proses :service Shizuku milik aplikasi ini yang BUKAN layanan aktif (sisa lama). */
    val staleService: Boolean = false,
    /** Total byte baca/tulis disk sejak proses mulai; -1 jika tidak dibaca. */
    val ioRead: Long = -1L,
    val ioWrite: Long = -1L,
    /** Kecepatan baca/tulis disk (byte/detik); -1 jika tidak diketahui. */
    val readBps: Long = -1L,
    val writeBps: Long = -1L,
    /** Kecepatan unduh/unggah milik aplikasi (UID); -1 jika tidak diketahui. */
    val netDownBps: Long = -1L,
    val netUpBps: Long = -1L,
    /** PSS dalam KB; -1 jika tidak dibaca. */
    val pssKb: Long = -1L,
    /** Deskripsi dari kamus bawaan (proses sistem umum). */
    val builtinLabel: String? = null,
    /** Catatan "Informasi" dari kamus (buatan pengguna, atau bawaan jika tidak ada). */
    val info: String? = null,
) {
    /** Baris kelompok buatan (mis. "Sistem") di Pohon Aplikasi, bukan proses sungguhan. */
    val isGroup: Boolean get() = pid < 0

    /** Baris layanan buatan di Pohon Aplikasi (state 'F' = foreground), bukan proses sungguhan. */
    val isService: Boolean get() = pid <= SERVICE_PID_BASE

    /** Aplikasi yang dikenali (bukan proses sistem). */
    val isApp: Boolean get() = label != null && !isGroup

    /** Hanya aplikasi yang dikenali, selain aplikasi ini sendiri, yang boleh dimatikan atau diberi mode. */
    val killable: Boolean get() = isApp && (!isSelf || staleService)

    /** Kunci penyimpanan nama label buatan: paket untuk aplikasi, nama proses untuk lainnya. */
    val isMiniProcess: Boolean get() = isSelf && name.endsWith(":mini")

    val labelKey: String get() = if (isMiniProcess) name else (pkg ?: name)

    val displayName: String get() = customLabel ?: builtinLabel ?: label ?: name

    /** Teks kecil di bawah nama: nama asli, jika berbeda dari nama yang tampil. */
    val subText: String?
        get() = when {
            customLabel != null || builtinLabel != null -> if (label != null) "$label · $name" else name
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
    private var prevIo: Map<Int, Pair<Long, Long>> = emptyMap()

    @Volatile
    private var prevTime = 0L

    /** Lupakan sampel sebelumnya (mis. setelah jeda lama) supaya CPU% tidak menyesatkan. */
    fun reset() {
        prevTicks = emptyMap()
        prevIo = emptyMap()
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
        val currentIo = HashMap<Int, Pair<Long, Long>>()
        val result = ArrayList<ProcessInfo>()

        raw.lineSequence().forEach { line ->
            val p = line.split('\t', limit = 13)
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
            val ioR = p.getOrNull(11)?.toLongOrNull() ?: -1L
            val ioW = p.getOrNull(12)?.toLongOrNull() ?: -1L
            var rBps = -1L
            var wBps = -1L
            if (ioR >= 0L && ioW >= 0L) {
                currentIo[pid] = ioR to ioW
                val pv = prevIo[pid]
                if (hasPrev && pv != null) {
                    rBps = ((ioR - pv.first) / dtSec).toLong().coerceAtLeast(0L)
                    wBps = ((ioW - pv.second) / dtSec).toLong().coerceAtLeast(0L)
                }
            }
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
                    ioRead = ioR,
                    ioWrite = ioW,
                    readBps = rBps,
                    writeBps = wBps,
                ),
            )
        }

        prevTicks = current
        prevIo = currentIo
        prevTime = now
        return result
    }
}
