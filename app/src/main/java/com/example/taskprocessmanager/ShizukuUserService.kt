package com.example.taskprocessmanager

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Berjalan di proses terpisah dengan hak akses shell (disediakan oleh Shizuku),
 * sehingga boleh membaca /proc milik semua proses dan mengirim sinyal ke proses lain.
 */
class ShizukuUserService : IUserService.Stub() {

    @Volatile
    private var ioEnabled = false
    private val uidCache = HashMap<String, Int>()

    override fun destroy() {
        exitProcess(0)
    }

    @Synchronized
    override fun sampleProcesses(): String {
        val pageKb = (Os.sysconf(OsConstants._SC_PAGESIZE) / 1024).coerceAtLeast(1)
        val dirs = File("/proc").listFiles() ?: return ""
        val sb = StringBuilder()
        val seen = HashSet<String>()

        for (dir in dirs) {
            val pid = dir.name.toIntOrNull() ?: continue
            try {
                val stat = File(dir, "stat").readText()
                val open = stat.indexOf('(')
                val close = stat.lastIndexOf(')')
                if (open < 0 || close < open) continue

                val comm = stat.substring(open + 1, close)
                // Setelah ")": state(0) ppid(1) ... utime(11) stime(12) ... threads(17) ... start(19) ... rss(21)
                val f = stat.substring(close + 2).trim().split(' ')
                if (f.size < 22) continue

                val state = f[0]
                val ppid = f[1].toInt()
                val ticks = f[11].toLong() + f[12].toLong()
                val threads = f[17].toInt()
                val start = f[19].toLong()
                val rssKb = f[21].toLong() * pageKb

                val key = "$pid:$start"
                seen.add(key)

                val uid = uidCache.getOrPut(key) {
                    try {
                        Os.stat(dir.path).st_uid
                    } catch (e: Exception) {
                        -1
                    }
                }

                val oom = try {
                    File(dir, "oom_score_adj").readText().trim().toIntOrNull() ?: 0
                } catch (e: Exception) {
                    0
                }

                var name = try {
                    File(dir, "cmdline").readText().substringBefore('\u0000').trim()
                } catch (e: Exception) {
                    ""
                }
                if (name.isEmpty()) name = "[$comm]" // thread kernel / tanpa cmdline
                name = name.replace('\t', ' ').replace('\n', ' ')

                var ioRead = -1L
                var ioWrite = -1L
                if (ioEnabled) {
                    try {
                        File(dir, "io").forEachLine { l ->
                            if (l.startsWith("read_bytes:")) {
                                ioRead = l.substringAfter(':').trim().toLongOrNull() ?: -1L
                            } else if (l.startsWith("write_bytes:")) {
                                ioWrite = l.substringAfter(':').trim().toLongOrNull() ?: -1L
                            }
                        }
                    } catch (e: Exception) {
                        // tidak boleh dibaca
                    }
                }

                sb.append(pid).append('\t')
                    .append(ppid).append('\t')
                    .append(state).append('\t')
                    .append(ticks).append('\t')
                    .append(rssKb).append('\t')
                    .append(threads).append('\t')
                    .append(start).append('\t')
                    .append(uid).append('\t')
                    .append(oom).append('\t')
                    .append('-').append('\t')
                    .append(name).append('\t')
                    .append(ioRead).append('\t')
                    .append(ioWrite).append('\n')
            } catch (e: Exception) {
                // proses sudah berakhir saat dibaca; lewati
            }
        }

        uidCache.keys.retainAll(seen)
        return sb.toString()
    }

    override fun getPid(): Int = android.os.Process.myPid()

    override fun killPid(pid: Int, signal: Int): Int {
        return try {
            Os.kill(pid, signal)
            0
        } catch (e: ErrnoException) {
            e.errno
        } catch (e: Exception) {
            -1
        }
    }

    override fun forceStop(pkg: String): String {
        if (!PKG_REGEX.matches(pkg)) return "nama paket tidak valid"
        return try {
            val p = ProcessBuilder("am", "force-stop", pkg).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            val code = p.waitFor()
            if (code == 0) "" else out.ifEmpty { "exit $code" }
        } catch (e: Exception) {
            e.message ?: "gagal"
        }
    }

    /** Jalankan satu perintah shell; true jika kode keluar 0. */
    private fun exec(cmd: List<String>): Boolean = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
        p.waitFor(8, TimeUnit.SECONDS) && p.exitValue() == 0
    } catch (e: Exception) {
        false
    }

    override fun applyMode(pkg: String, mode: Int): String {
        if (!PKG_REGEX.matches(pkg)) return "0/0\nnama paket tidak valid"

        fun appops(op: String, value: String) = listOf("cmd", "appops", "set", pkg, op, value)
        fun bucket(b: String) = listOf("am", "set-standby-bucket", pkg, b)

        val steps = ArrayList<Pair<String, List<String>>>()
        // Selalu mulai dari keadaan bersih (lepas suspend dan daftar putih baterai).
        steps.add("unsuspend" to listOf("pm", "unsuspend", "--user", "0", pkg))
        steps.add("idle-remove" to listOf("cmd", "deviceidle", "whitelist", "-$pkg"))

        when (mode) {
            1 -> { // Efficiency
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "allow"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "ignore"))
                steps.add("bucket" to bucket("restricted"))
            }
            2 -> { // Sleeping
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "ignore"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "ignore"))
                steps.add("bucket" to bucket("restricted"))
                steps.add("force-stop" to listOf("am", "force-stop", pkg))
            }
            3 -> { // Beku
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "ignore"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "ignore"))
                steps.add("bucket" to bucket("restricted"))
                steps.add("force-stop" to listOf("am", "force-stop", pkg))
                steps.add("suspend" to listOf("pm", "suspend", "--user", "0", pkg))
            }
            4 -> { // Bebas
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "allow"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "allow"))
                steps.add("bucket" to bucket("active"))
                steps.add("idle-add" to listOf("cmd", "deviceidle", "whitelist", "+$pkg"))
            }
            else -> { // Normal
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "allow"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "allow"))
                steps.add("bucket" to bucket("active"))
            }
        }

        val failed = ArrayList<String>()
        for ((name, cmd) in steps) {
            if (!exec(cmd)) failed.add(name)
        }
        // "unsuspend" dan "idle-remove" wajar gagal bila memang belum ada; tidak dihitung.
        val counted = steps.filter { it.first != "unsuspend" && it.first != "idle-remove" }
        val countedFailed = failed.filter { it != "unsuspend" && it != "idle-remove" }
        val ok = counted.size - countedFailed.size
        val sb = StringBuilder().append(ok).append('/').append(counted.size)
        countedFailed.forEach { sb.append('\n').append(it) }
        return sb.toString()
    }

    override fun readFile(path: String): String {
        if (!path.startsWith("/proc/") || path.contains("..")) return ""
        return try {
            File(path).readText().take(65536)
        } catch (e: Exception) {
            ""
        }
    }

    override fun listServices(): String {
        val sb = StringBuilder()
        var component = ""
        var pid = ""
        var foreground = false
        var processName = ""

        fun flush() {
            if (component.isNotEmpty()) {
                sb.append(component).append('\t')
                    .append(pid).append('\t')
                    .append(if (foreground) "1" else "0").append('\t')
                    .append(processName).append('\n')
            }
            component = ""
            pid = ""
            foreground = false
            processName = ""
        }

        try {
            val p = ProcessBuilder("dumpsys", "activity", "services")
                .redirectErrorStream(true)
                .start()
            p.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val t = line.trim()
                    if (t.startsWith("* ServiceRecord{")) {
                        flush()
                        component = SERVICE_REGEX.find(t)?.groupValues?.get(1) ?: ""
                    } else if (component.isNotEmpty()) {
                        when {
                            t.startsWith("processName=") -> processName = t.removePrefix("processName=")
                            t.startsWith("app=ProcessRecord{") ->
                                pid = PID_REGEX.find(t)?.groupValues?.get(1) ?: ""
                            t.startsWith("isForeground=true") -> foreground = true
                        }
                    }
                }
            }
            flush()
            p.waitFor()
        } catch (e: Exception) {
            return ""
        }
        return sb.toString()
    }

    override fun sampleGpu(): String {
        // 1) dumpsys gpu (Android 12 ke atas, jika pabrikan mengaktifkan pelacakan memori GPU)
        var out = runCommand(listOf("dumpsys", "gpu", "--gpumem"), 4000)
        var found = GPU_PROC_REGEX.findAll(out)
            .map { it.groupValues[1] to it.groupValues[2].toLongOrNull() }
            .filter { (it.second ?: 0L) > 0L }
            .toList()
        if (found.isEmpty()) {
            out = runCommand(listOf("dumpsys", "gpu"), 4000)
            found = GPU_PROC_REGEX.findAll(out)
                .map { it.groupValues[1] to it.groupValues[2].toLongOrNull() }
                .filter { (it.second ?: 0L) > 0L }
                .toList()
        }
        if (found.isNotEmpty()) {
            val sb = StringBuilder("#source=dumpsys\n")
            found.forEach { sb.append(it.first).append('\t').append(it.second).append('\n') }
            return sb.toString()
        }

        // 2) Qualcomm Adreno: /sys/class/kgsl/kgsl/proc/<pid>/gpumem_*
        val dirs = try {
            File("/sys/class/kgsl/kgsl/proc").listFiles()
        } catch (e: Exception) {
            null
        } ?: return ""
        val sb = StringBuilder("#source=kgsl\n")
        var any = false
        for (dir in dirs) {
            val pid = dir.name.toIntOrNull() ?: continue
            var total = 0L
            for (f in listOf("gpumem_mapped", "gpumem_unmapped")) {
                total += try {
                    File(dir, f).readText().trim().toLongOrNull() ?: 0L
                } catch (e: Exception) {
                    0L
                }
            }
            if (total > 0L) {
                sb.append(pid).append('\t').append(total).append('\n')
                any = true
            }
        }
        return if (any) sb.toString() else ""
    }

    override fun gfxFrames(pkgs: String): String {
        val sb = StringBuilder()
        pkgs.split(',')
            .filter { PKG_REGEX.matches(it) }
            .take(6)
            .forEach { pkg ->
                val out = runCommand(listOf("dumpsys", "gfxinfo", pkg), 3000)
                val n = FRAMES_REGEX.find(out)?.groupValues?.get(1)
                if (n != null) sb.append(pkg).append('\t').append(n).append('\n')
            }
        return sb.toString()
    }

    private fun runCommand(cmd: List<String>, timeoutMs: Long): String = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        out
    } catch (e: Exception) {
        ""
    }

    override fun readLink(path: String): String {
        if (!LINK_REGEX.matches(path)) return ""
        return try {
            Os.readlink(path)
        } catch (e: Exception) {
            ""
        }
    }

    override fun samplePss(): String {
        val sb = StringBuilder()
        val dirs = File("/proc").listFiles() ?: return ""
        for (dir in dirs) {
            val pid = dir.name.toIntOrNull() ?: continue
            try {
                File(dir, "smaps_rollup").forEachLine { l ->
                    if (l.startsWith("Pss:")) {
                        val kb = l.substringAfter(':').trim().substringBefore(' ').toLongOrNull()
                        if (kb != null) sb.append(pid).append('\t').append(kb).append('\n')
                    }
                }
            } catch (e: Exception) {
                // tidak boleh dibaca
            }
        }
        return sb.toString()
    }

    override fun audioRecorders(): String {
        val out = runCommand(listOf("dumpsys", "audio"), 5000)
        return out.lineSequence().filter { it.contains("AudioRecordingConfiguration") }.joinToString("\n")
    }

    override fun audioPlayers(): String {
        val out = runCommand(listOf("dumpsys", "audio"), 5000)
        return out.lineSequence().filter { it.contains("AudioPlaybackConfiguration") }.joinToString("\n")
    }

    override fun setOptions(flags: Int) {
        ioEnabled = (flags and 1) != 0
    }

    override fun sampleNet(): String {
        runCommand(listOf("cmd", "netstats", "poll", "--no-persist"), 3000)
        var out = NetStatsParser.parse(runCommand(listOf("dumpsys", "netstats", "--full"), 6000))
        if (out.isEmpty()) {
            out = NetStatsParser.parse(runCommand(listOf("dumpsys", "netstats", "detail"), 6000))
        }
        return out
    }

    private companion object {
        val PKG_REGEX = Regex("[A-Za-z0-9_.]+")
        val LINK_REGEX = Regex("/proc/[0-9]+/exe")
        val SERVICE_REGEX = Regex("ServiceRecord\\{\\S+ u\\d+ ([^\\s}]+)")
        val PID_REGEX = Regex("ProcessRecord\\{\\S+ (\\d+):")
        val GPU_PROC_REGEX = Regex("Proc\\s+(\\d+)\\s+total:\\s*(\\d+)")
        val FRAMES_REGEX = Regex("Total frames rendered:\\s*(\\d+)")
    }
}
