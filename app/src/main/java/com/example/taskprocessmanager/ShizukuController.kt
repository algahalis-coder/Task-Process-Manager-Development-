package com.example.taskprocessmanager

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

enum class ShizukuStatus { NOT_RUNNING, NEED_PERMISSION, CONNECTING, READY, UNSUPPORTED, FAILED }

fun ShizukuStatus.text(ctx: Context): String = ctx.getString(
    when (this) {
        ShizukuStatus.NOT_RUNNING -> R.string.shizuku_status_not_running
        ShizukuStatus.NEED_PERMISSION -> R.string.shizuku_status_need_permission
        ShizukuStatus.CONNECTING -> R.string.shizuku_status_connecting
        ShizukuStatus.READY -> R.string.shizuku_status_ready
        ShizukuStatus.UNSUPPORTED -> R.string.shizuku_status_unsupported
        ShizukuStatus.FAILED -> R.string.shizuku_status_failed
    },
)

/** Mengelola koneksi ke Shizuku dan user service yang membaca /proc. */
class ShizukuController(private val context: Context) {

    private val _status = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private val _diag = MutableStateFlow("")

    /** Catatan diagnosis sambungan (terbaru di bawah), untuk ditampilkan dan disalin pengguna. */
    val diag: StateFlow<String> = _diag.asStateFlow()

    private val diagLines = ArrayDeque<String>()
    private val main = Handler(Looper.getMainLooper())
    private var disconnects = 0
    private var firstDisconnectAt = 0L

    private fun note(msg: String) {
        synchronized(diagLines) {
            val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            diagLines.addLast("$t $msg")
            TechLog.write("[shizuku] $msg")
            while (diagLines.size > 90) diagLines.removeFirst()
            _diag.value = diagLines.joinToString("\n")
        }
    }

    private val timeout: Runnable = Runnable {
        if (_status.value == ShizukuStatus.CONNECTING && service == null) {
            note("Batas waktu 10 dtk: layanan tidak menjawab")
            try {
                Shizuku.unbindUserService(userServiceArgs, connection, false)
            } catch (e: Exception) {
                note("unbind gagal: ${e.javaClass.simpleName}: ${e.message}")
            }
            startFallback()
        }
    }

    /** Menjalankan skrip sh lewat Shizuku (hak shell), tanpa proses layanan. */
    private fun runShell(script: String, timeoutMs: Long): String {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", script), null, null) as Process
        val watchdog = Thread {
            try {
                Thread.sleep(timeoutMs)
                p.destroy()
            } catch (e: InterruptedException) {
                // selesai lebih awal
            }
        }
        watchdog.isDaemon = true
        watchdog.start()
        return try {
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out
        } finally {
            watchdog.interrupt()
        }
    }

    /** Tangkap logcat yang berkaitan, lalu coba mode cadangan lewat perintah shell. */
    private fun startFallback() {
        Thread {
            try {
                val log = runShell("logcat -d -t 4000 2>&1", 8000)
                val keys = listOf("shizuku", "taskprocessmanager", "app_process", "UserService")
                val hits = log.lineSequence()
                    .filter { l -> keys.any { l.contains(it, ignoreCase = true) } }
                    .toList()
                    .takeLast(30)
                note("--- logcat terkait (${hits.size} baris) ---")
                hits.forEach { note(it.take(220)) }
                note("--- akhir logcat ---")
            } catch (e: Throwable) {
                note("Logcat gagal: ${e.javaClass.simpleName}: ${e.message}")
            }
            try {
                val probe = runShell("id; echo ok", 5000)
                if (probe.contains("ok")) {
                    note("Mode cadangan (shell) aktif: ${probe.lineSequence().first().take(80)}")
                    service = ShellBackend { script, t ->
                        try {
                            runShell(script, t)
                        } catch (e: Throwable) {
                            ""
                        }
                    }
                    setOptions(options)
                    _status.value = ShizukuStatus.READY
                } else {
                    note("Mode cadangan gagal: keluaran tidak dikenal: ${probe.take(120)}")
                    _status.value = ShizukuStatus.FAILED
                }
            } catch (e: Throwable) {
                note("Mode cadangan gagal: ${e.javaClass.simpleName}: ${e.message}")
                _status.value = ShizukuStatus.FAILED
            }
        }.start()
    }

    @Volatile
    private var service: IUserService? = null

    @Volatile
    private var options = 0

    /** Opsi pemantauan (bit 0 = disk per proses); dikirim ke layanan saat tersambung. */
    fun setOptions(flags: Int) {
        options = flags
        try {
            service?.setOptions(flags)
        } catch (e: Exception) {
            // layanan belum siap; dikirim ulang saat tersambung
        }
    }

    fun readLink(path: String): String? = try {
        service?.readLink(path)
    } catch (e: Exception) {
        null
    }

    fun samplePss(): String? = try {
        service?.samplePss()
    } catch (e: Exception) {
        null
    }

    fun audioRecorders(): String? = try {
        service?.audioRecorders()
    } catch (e: Exception) {
        null
    }

    fun audioPlayers(): String? = try {
        service?.audioPlayers()
    } catch (e: Exception) {
        null
    }

    fun sampleNet(): String? = try {
        service?.sampleNet()
    } catch (e: Exception) {
        null
    }

    val isReady: Boolean get() = service != null

    /** PID layanan aktif (proses :service yang tersambung); -1 jika belum diketahui. */
    @Volatile
    var servicePid: Int = -1
        private set

    /**
     * Dipanggil setelah tersambung: catat PID layanan aktif dan proses :service lain milik
     * aplikasi ini (sisa lama), lalu matikan sisa itu. Hasilnya masuk log untuk mencari penyebabnya.
     */
    private fun inspectServices() {
        val svc = service ?: return
        Thread {
            try {
                val pid = svc.getPid()
                servicePid = pid
                if (pid <= 0) {
                    note("Layanan aktif: PID tidak diketahui; pembersihan dilewati")
                    return@Thread
                }
                val raw = svc.sampleProcesses()
                val up = try {
                    svc.readFile("/proc/uptime").trim().split(' ')[0].toDouble()
                } catch (e: Exception) {
                    -1.0
                }
                val target = context.packageName + ":service"
                val others = ArrayList<Pair<Int, Long>>()
                raw.lineSequence().forEach { line ->
                    val p = line.split('\t', limit = 13)
                    if (p.size >= 11 && p[10] == target) {
                        val q = p[0].toIntOrNull() ?: return@forEach
                        if (q != pid) {
                            val age = if (up > 0) (up - (p[6].toLongOrNull() ?: 0L) / 100.0).toLong() else -1L
                            others.add(q to age)
                        }
                    }
                }
                note("Layanan aktif PID $pid; proses :service lain: " +
                    if (others.isEmpty()) "tidak ada" else others.joinToString { "PID ${it.first} umur ${it.second} dtk" })
                for ((q, age) in others) {
                    val rc = svc.killPid(q, 9)
                    note("Bersihkan :service sisa PID $q (umur $age dtk): " + if (rc == 0) "dimatikan" else "gagal errno $rc")
                }
            } catch (e: Throwable) {
                note("Pemeriksaan :service gagal: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    private val userServiceArgs: Shizuku.UserServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShizukuUserService::class.java.name),
    ).processNameSuffix("service").daemon(false).version(9)

    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                main.removeCallbacks(timeout)
                service = IUserService.Stub.asInterface(binder)
                setOptions(options)
                note("Layanan tersambung")
                _status.value = ShizukuStatus.READY
                inspectServices()
            } else {
                note("onServiceConnected: binder null atau mati")
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (service is ShellBackend) return
            service = null
            servicePid = -1
            val now = System.currentTimeMillis()
            if (now - firstDisconnectAt > 60_000) {
                firstDisconnectAt = now
                disconnects = 0
            }
            disconnects++
            note("Layanan terputus (ke-$disconnects dalam 1 menit)")
            if (disconnects > 3) {
                note("Terlalu sering putus, berhenti mencoba otomatis")
                _status.value = ShizukuStatus.FAILED
            } else {
                _status.value = ShizukuStatus.NOT_RUNNING
                main.postDelayed({ refresh() }, 2000L)
            }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        note("Binder Shizuku diterima")
        refresh()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        note("Binder Shizuku mati")
        _status.value = ShizukuStatus.NOT_RUNNING
    }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                refresh()
            } else {
                _status.value = ShizukuStatus.NEED_PERMISSION
            }
        }

    init {
        note("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
    }

    /** Periksa ulang kondisi Shizuku dan sambungkan jika memungkinkan. */
    fun refresh(force: Boolean = false) {
        try {
            if (force) {
                disconnects = 0
                main.removeCallbacks(timeout)
                if (service == null && _status.value != ShizukuStatus.READY) {
                    try {
                        Shizuku.unbindUserService(userServiceArgs, connection, false)
                    } catch (e: Exception) {
                        // abaikan
                    }
                    if (_status.value == ShizukuStatus.CONNECTING || _status.value == ShizukuStatus.FAILED) {
                        _status.value = ShizukuStatus.NOT_RUNNING
                    }
                }
            }
            if (!Shizuku.pingBinder()) {
                service = null
                note("pingBinder: Shizuku tidak berjalan")
                _status.value = ShizukuStatus.NOT_RUNNING
                return
            }
            if (Shizuku.isPreV11()) {
                note("Shizuku terlalu lama (pra-v11)")
                _status.value = ShizukuStatus.UNSUPPORTED
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                note("Izin Shizuku belum diberikan")
                _status.value = ShizukuStatus.NEED_PERMISSION
                return
            }
            if (service != null) {
                _status.value = ShizukuStatus.READY
                return
            }
            if (_status.value == ShizukuStatus.CONNECTING && !force) return
            if (_status.value == ShizukuStatus.FAILED && !force) return

            val ver = try { Shizuku.getVersion() } catch (e: Exception) { -1 }
            val uid = try { Shizuku.getUid() } catch (e: Exception) { -1 }
            note("Menyambung: API Shizuku v$ver, uid server $uid")
            _status.value = ShizukuStatus.CONNECTING
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, 10_000L)
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (e: Throwable) {
            service = null
            main.removeCallbacks(timeout)
            note("Gagal menyambung: ${e.javaClass.simpleName}: ${e.message}")
            _status.value = ShizukuStatus.FAILED
        }
    }

    /** Denyut jantung: pastikan layanan masih hidup, dan sambungkan ulang bila putus. Murah dan aman. */
    fun heartbeat() {
        val s = service
        if (s != null) {
            if (s is ShellBackend) return
            val alive = try {
                s.asBinder().pingBinder()
            } catch (e: Exception) {
                false
            }
            if (!alive) {
                note("Denyut: layanan tidak menjawab, menyambung ulang")
                service = null
                main.post { refresh(force = true) }
            }
        } else if (_status.value == ShizukuStatus.NOT_RUNNING || _status.value == ShizukuStatus.NEED_PERMISSION) {
            main.post { refresh() }
        }
    }

    fun requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (e: Exception) {
            refresh()
        }
    }

    /** Data mentah semua proses, atau null jika gagal. */
    fun sampleProcesses(): String? = try {
        service?.sampleProcesses()
    } catch (e: Exception) {
        null
    }

    /** 0 = berhasil, selain itu kode errno; -1 jika layanan tidak tersedia. */
    fun killPid(pid: Int, signal: Int = 9): Int = try {
        service?.killPid(pid, signal) ?: -1
    } catch (e: Exception) {
        -1
    }

    /** String kosong = berhasil; null jika layanan tidak tersedia. */
    fun forceStop(pkg: String): String? = try {
        service?.forceStop(pkg)
    } catch (e: Exception) {
        null
    }

    /** "berhasil/total" lalu nama langkah yang gagal; null jika layanan tidak tersedia. */
    fun applyMode(pkg: String, mode: Int): String? = try {
        service?.applyMode(pkg, mode)
    } catch (e: Exception) {
        null
    }

    fun readFile(path: String): String? = try {
        service?.readFile(path)
    } catch (e: Exception) {
        null
    }

    fun listServices(): String? = try {
        service?.listServices()
    } catch (e: Exception) {
        null
    }

    fun sampleGpu(): String? = try {
        service?.sampleGpu()
    } catch (e: Exception) {
        null
    }

    fun gfxFrames(pkgs: String): String? = try {
        service?.gfxFrames(pkgs)
    } catch (e: Exception) {
        null
    }

    fun close() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        main.removeCallbacks(timeout)
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (e: Exception) {
            // abaikan
        }
        service = null
    }

    private companion object {
        const val REQUEST_CODE = 1001
    }
}
