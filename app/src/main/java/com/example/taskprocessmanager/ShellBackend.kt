package com.example.taskprocessmanager

import android.system.Os
import android.system.OsConstants

/**
 * Mode cadangan: mengerjakan hal yang sama dengan ShizukuUserService, tetapi lewat perintah shell
 * yang dikirim langsung ke Shizuku (tanpa proses layanan buatan sendiri). Dipakai kalau proses
 * layanan tidak mau hidup di HP tertentu. Lebih lambat, tetapi tidak butuh app_process tambahan.
 *
 * @param run menjalankan skrip sh dengan hak shell dan mengembalikan keluaran (stdout + stderr).
 */
class ShellBackend(private val run: (script: String, timeoutMs: Long) -> String) : IUserService.Stub() {

    @Volatile
    private var ioEnabled = false

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** Jalankan satu perintah; hasilnya (teks keluaran, kode keluar). */
    private fun cmdRc(cmd: List<String>, timeoutMs: Long = 8000): Pair<String, Int> {
        val script = "(" + cmd.joinToString(" ") { q(it) } + ") 2>&1; echo \"#rc=\$?\""
        val out = run(script, timeoutMs)
        val idx = out.lastIndexOf("#rc=")
        if (idx < 0) return out.trim() to -1
        val rc = out.substring(idx + 4).trim().toIntOrNull() ?: -1
        return out.substring(0, idx).trim() to rc
    }

    override fun destroy() {
        // tidak ada proses yang perlu dihentikan
    }

    override fun sampleProcesses(): String {
        val script = """
            echo '#STAT'
            cat /proc/[0-9]*/stat 2>/dev/null
            echo '#OOM'
            for f in /proc/[0-9]*/oom_score_adj; do read -r v < §f 2>/dev/null && echo "§f §v"; done
            echo '#PS'
            ps -A -o PID,UID,ARGS 2>/dev/null
        """.trimIndent().replace('§', '$') + (
            if (ioEnabled) {
                "\necho '#IO'\ngrep -H -E '^(read|write)_bytes' /proc/[0-9]*/io 2>/dev/null\n"
            } else {
                ""
            }
            )
        val out = run(script, 15000)
        if (out.isEmpty()) return ""

        val stats = ArrayList<String>()
        val oom = HashMap<Int, Int>()
        val psUid = HashMap<Int, Int>()
        val psName = HashMap<Int, String>()
        val ioR = HashMap<Int, Long>()
        val ioW = HashMap<Int, Long>()
        var sec = ' '
        for (line in out.lineSequence()) {
            if (line == "#STAT") {
                sec = 'S'
            } else if (line == "#OOM") {
                sec = 'O'
            } else if (line == "#PS") {
                sec = 'P'
            } else if (line == "#IO") {
                sec = 'I'
            } else if (sec == 'I') {
                val m = IO_REGEX.find(line)
                if (m != null) {
                    val pid = m.groupValues[1].toIntOrNull()
                    val v = m.groupValues[3].toLongOrNull()
                    if (pid != null && v != null) {
                        if (m.groupValues[2] == "read") ioR[pid] = v else ioW[pid] = v
                    }
                }
            } else if (sec == 'S') {
                if (line.isNotEmpty()) stats.add(line)
            } else if (sec == 'O') {
                val m = OOM_REGEX.find(line)
                if (m != null) {
                    val pid = m.groupValues[1].toIntOrNull()
                    val v = m.groupValues[2].toIntOrNull()
                    if (pid != null && v != null) oom[pid] = v
                }
            } else if (sec == 'P') {
                val t = line.trim().split(WS, 3)
                val pid = t.getOrNull(0)?.toIntOrNull()
                if (pid != null) {
                    psUid[pid] = t.getOrNull(1)?.toIntOrNull() ?: -1
                    psName[pid] = t.getOrNull(2)?.trim()?.substringBefore(' ').orEmpty()
                }
            }
        }

        val pageKb = try {
            (Os.sysconf(OsConstants._SC_PAGESIZE) / 1024).coerceAtLeast(1)
        } catch (e: Exception) {
            4L
        }
        val sb = StringBuilder()
        for (stat in stats) {
            try {
                val sp = stat.indexOf(' ')
                val open = stat.indexOf('(')
                val close = stat.lastIndexOf(')')
                if (sp < 0 || open < 0 || close < open) continue
                val pid = stat.substring(0, sp).toInt()
                val comm = stat.substring(open + 1, close)
                val f = stat.substring(close + 2).trim().split(' ')
                if (f.size < 22) continue
                val ticks = f[11].toLong() + f[12].toLong()
                var name = psName[pid].orEmpty()
                if (name.isEmpty()) name = "[$comm]"
                name = name.replace('\t', ' ').replace('\n', ' ')
                sb.append(pid).append('\t')
                    .append(f[1].toInt()).append('\t')
                    .append(f[0]).append('\t')
                    .append(ticks).append('\t')
                    .append(f[21].toLong() * pageKb).append('\t')
                    .append(f[17].toInt()).append('\t')
                    .append(f[19].toLong()).append('\t')
                    .append(psUid[pid] ?: -1).append('\t')
                    .append(oom[pid] ?: 0).append('\t')
                    .append("-").append('\t')
                    .append(name).append('\t')
                    .append(ioR[pid] ?: -1L).append('\t')
                    .append(ioW[pid] ?: -1L).append('\n')
            } catch (e: Exception) {
                // baris rusak atau proses sudah berakhir; lewati
            }
        }
        return sb.toString()
    }

    override fun setComponents(components: String, enable: Boolean): String {
        val list = components.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        var ok = 0
        val fails = StringBuilder()
        for (c in list) {
            if (!COMPONENT_REGEX.matches(c)) {
                fails.append("\n").append(c).append(": tidak valid")
                continue
            }
            val (out, _) = cmdRc(listOf("pm", if (enable) "enable" else "disable", "--user", "0", c))
            if (!out.contains("Exception") && !out.contains("Error") && !out.contains("Unknown") && !out.contains("not found")) ok++ else fails.append("\n").append(c).append(": ").append(out.take(120))
        }
        return "$ok/${list.size}$fails"
    }

    override fun audioRecorders(): String =
        run("dumpsys audio 2>/dev/null", 6000).lineSequence()
            .filter { it.contains("AudioRecordingConfiguration") }
            .joinToString("\n")

    override fun audioPlayers(): String =
        run("dumpsys audio 2>/dev/null", 6000).lineSequence()
            .filter { it.contains("AudioPlaybackConfiguration") }
            .joinToString("\n")

    override fun setOptions(flags: Int) {
        ioEnabled = (flags and 1) != 0
    }

    override fun sampleNet(): String {
        run("cmd netstats poll --no-persist >/dev/null 2>&1", 3000)
        var out = NetStatsParser.parse(run("dumpsys netstats --full 2>/dev/null", 8000))
        if (out.isEmpty()) out = NetStatsParser.parse(run("dumpsys netstats detail 2>/dev/null", 8000))
        return out
    }

    override fun killPid(pid: Int, signal: Int): Int {
        if (pid <= 1) return -1
        val (_, rc) = cmdRc(listOf("kill", "-$signal", pid.toString()))
        return rc
    }

    override fun forceStop(pkg: String): String {
        if (!PKG_REGEX.matches(pkg)) return "nama paket tidak valid"
        val (out, rc) = cmdRc(listOf("am", "force-stop", pkg))
        return if (rc == 0) "" else out.ifEmpty { "exit $rc" }
    }

    override fun readFile(path: String): String {
        if (!path.startsWith("/proc/") || path.contains("..") || !PATH_REGEX.matches(path)) return ""
        return run("cat ${q(path)} 2>/dev/null", 5000).take(65536)
    }

    override fun applyMode(pkg: String, mode: Int): String {
        if (!PKG_REGEX.matches(pkg)) return "0/0\nnama paket tidak valid"

        fun appops(op: String, value: String) = listOf("cmd", "appops", "set", pkg, op, value)
        fun bucket(b: String) = listOf("am", "set-standby-bucket", pkg, b)

        val steps = ArrayList<Pair<String, List<String>>>()
        steps.add("unsuspend" to listOf("pm", "unsuspend", "--user", "0", pkg))
        steps.add("idle-remove" to listOf("cmd", "deviceidle", "whitelist", "-$pkg"))
        when (mode) {
            1 -> {
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "allow"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "ignore"))
                steps.add("bucket" to bucket("restricted"))
            }
            2 -> {
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "ignore"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "ignore"))
                steps.add("bucket" to bucket("restricted"))
                steps.add("force-stop" to listOf("am", "force-stop", pkg))
            }
            3 -> {
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "ignore"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "ignore"))
                steps.add("bucket" to bucket("restricted"))
                steps.add("force-stop" to listOf("am", "force-stop", pkg))
                steps.add("suspend" to listOf("pm", "suspend", "--user", "0", pkg))
            }
            4 -> {
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "allow"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "allow"))
                steps.add("bucket" to bucket("active"))
                steps.add("idle-add" to listOf("cmd", "deviceidle", "whitelist", "+$pkg"))
            }
            else -> {
                steps.add("appops-run-in-bg" to appops("RUN_IN_BACKGROUND", "allow"))
                steps.add("appops-run-any" to appops("RUN_ANY_IN_BACKGROUND", "allow"))
                steps.add("bucket" to bucket("active"))
            }
        }

        val failed = ArrayList<String>()
        for ((name, cmd) in steps) {
            if (cmdRc(cmd).second != 0) failed.add(name)
        }
        val counted = steps.filter { it.first != "unsuspend" && it.first != "idle-remove" }
        val countedFailed = failed.filter { it != "unsuspend" && it != "idle-remove" }
        val sb = StringBuilder().append(counted.size - countedFailed.size).append('/').append(counted.size)
        countedFailed.forEach { sb.append('\n').append(it) }
        return sb.toString()
    }

    override fun listServices(): String {
        val out = run("dumpsys activity services 2>/dev/null", 15000)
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

        for (line in out.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("* ServiceRecord{")) {
                flush()
                component = SERVICE_REGEX.find(t)?.groupValues?.get(1) ?: ""
            } else if (component.isNotEmpty()) {
                if (t.startsWith("processName=")) {
                    processName = t.removePrefix("processName=")
                } else if (t.startsWith("app=ProcessRecord{")) {
                    pid = PID_REGEX.find(t)?.groupValues?.get(1) ?: ""
                } else if (t.startsWith("isForeground=true")) {
                    foreground = true
                }
            }
        }
        flush()
        return sb.toString()
    }

    override fun sampleGpu(): String {
        var out = run("dumpsys gpu --gpumem 2>/dev/null", 4000)
        var found = GPU_PROC_REGEX.findAll(out)
            .map { it.groupValues[1] to it.groupValues[2].toLongOrNull() }
            .filter { (it.second ?: 0L) > 0L }
            .toList()
        if (found.isEmpty()) {
            out = run("dumpsys gpu 2>/dev/null", 4000)
            found = GPU_PROC_REGEX.findAll(out)
                .map { it.groupValues[1] to it.groupValues[2].toLongOrNull() }
                .filter { (it.second ?: 0L) > 0L }
                .toList()
        }
        if (found.isEmpty()) return ""
        val sb = StringBuilder("#source=dumpsys\n")
        found.forEach { sb.append(it.first).append('\t').append(it.second).append('\n') }
        return sb.toString()
    }

    override fun gfxFrames(pkgs: String): String {
        val sb = StringBuilder()
        pkgs.split(',')
            .filter { PKG_REGEX.matches(it) }
            .take(6)
            .forEach { pkg ->
                val out = run("dumpsys gfxinfo ${q(pkg)} 2>/dev/null", 3000)
                val n = FRAMES_REGEX.find(out)?.groupValues?.get(1)
                if (n != null) sb.append(pkg).append('\t').append(n).append('\n')
            }
        return sb.toString()
    }

    private companion object {
        val PKG_REGEX = Regex("[A-Za-z0-9_.]+")
        val COMPONENT_REGEX = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")
        val PATH_REGEX = Regex("[A-Za-z0-9_/.\\-]+")
        val WS = Regex("\\s+")
        val IO_REGEX = Regex("/proc/(\\d+)/io:(read|write)_bytes:\\s*(\\d+)")
        val OOM_REGEX = Regex("/proc/(\\d+)/oom_score_adj (-?\\d+)")
        val SERVICE_REGEX = Regex("ServiceRecord\\{\\S+ u\\d+ ([^\\s}]+)")
        val PID_REGEX = Regex("ProcessRecord\\{\\S+ (\\d+):")
        val GPU_PROC_REGEX = Regex("Proc\\s+(\\d+)\\s+total:\\s*(\\d+)")
        val FRAMES_REGEX = Regex("Total frames rendered:\\s*(\\d+)")
    }
}
