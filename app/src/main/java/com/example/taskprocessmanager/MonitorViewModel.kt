package com.example.taskprocessmanager

import android.app.Application
import android.net.TrafficStats
import android.widget.Toast
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object Screens {
    const val PROCESS = 0
    const val DETAIL = 1
    const val SERVICE = 2
    const val BACKGROUND = 3
    const val PERFORMANCE = 4
    const val LOG = 5
    const val SETTINGS = 6
}

enum class KillStatus { KILLING, DONE, FAILED }

data class KillMark(val info: ProcessInfo, val status: KillStatus)

data class ServiceInfo(
    val component: String,
    val pid: Int?,
    val foreground: Boolean,
    val processName: String,
    val pkg: String,
    val label: String?,
)

/** NONE = tidak ada data GPU di HP ini, MEMORY = memori GPU per aplikasi, FRAMES = frame per detik. */
enum class GpuMode { NONE, MEMORY, FRAMES }

data class GpuApp(
    val key: String,
    val name: String,
    val bytes: Long,
    val fps: Float?,
)

data class GpuState(
    val loaded: Boolean = false,
    val mode: GpuMode = GpuMode.NONE,
    val apps: List<GpuApp> = emptyList(),
)

data class UiState(
    val snapshot: SystemSnapshot? = null,
    val cpuHistory: List<Float> = emptyList(),
    val ramHistory: List<Float> = emptyList(),
    val totalCpu: Float? = null,
    val totalCpuHistory: List<Float> = emptyList(),
    val diskReadBps: Long? = null,
    val diskWriteBps: Long? = null,
    val netDownBps: Long? = null,
    val netUpBps: Long? = null,
    val gpu: GpuState = GpuState(),
    val usageAccess: Boolean = false,
    val recentApps: List<RecentApp> = emptyList(),
    val shizuku: ShizukuStatus = ShizukuStatus.NOT_RUNNING,
    val processes: List<ProcessInfo> = emptyList(),
    val expanded: Set<Int> = emptySet(),
    val expandedInit: Boolean = false,
    val kills: Map<Int, KillMark> = emptyMap(),
    val services: List<ServiceInfo> = emptyList(),
    val servicesLoading: Boolean = false,
    @StringRes val servicesError: Int? = null,
    val logs: List<LogEntry> = emptyList(),
    val logPermission: Boolean = false,
    val customLabels: Map<String, String> = emptyMap(),
    /** Catatan "Informasi" buatan pengguna (kunci sama dengan customLabels). */
    val customInfo: Map<String, String> = emptyMap(),
    /** Tawaran memulihkan data dari salinan di .lib32 (setelah pasang ulang). */
    val restoreOffer: Boolean = false,
    /** Mode per paket (hanya yang bukan Normal). */
    val modes: Map<String, Int> = emptyMap(),
    /** Paket yang sedang disuspend di HP ini (dari sistem, termasuk yang dibekukan di luar daftar mode). */
    val suspended: List<String> = emptyList(),
    val settings: AppSettings = AppSettings(),
    /** Terkunci saat aplikasi baru dibuka (hanya berlaku bila Kunci Aplikasi aktif). */
    val locked: Boolean = true,
)

class MonitorViewModel(app: Application) : AndroidViewModel(app) {

    private val collector = StatsCollector(app)
    private val shizuku = ShizukuHub.acquire(app)
    val shizukuDiag = shizuku.diag
    private val sampler = ProcessSampler()
    private val logger = LogManager()
    private val settingsStore = SettingsStore(app)
    private val labelStore = LabelStore(app)
    private val infoStore = InfoStore(app)

    /** Pemasangan baru: belum ada data privat sama sekali. Dihitung sebelum ada yang tersimpan. */
    private val freshInstall: Boolean =
        app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).all.isEmpty() &&
            labelStore.load().isEmpty() && infoStore.load().isEmpty() &&
            app.getSharedPreferences("modes", android.content.Context.MODE_PRIVATE).all.isEmpty()
    private var restoreResolved = false
    private var backupJob: Job? = null
    private val modeStore = ModeStore(app)
    private val selfPkg: String = app.packageName
    val resolver = AppResolver(app)

    private val _state = MutableStateFlow(
        UiState(
            settings = settingsStore.load(),
            logPermission = logger.hasPermission(),
            customLabels = labelStore.load(),
            customInfo = infoStore.load(),
            modes = modeStore.load(),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var screen = Screens.PROCESS

    private var lastCpuBusy = -1L
    private var lastCpuTotal = -1L
    private var lastDiskRead = -1L
    private var lastDiskWrite = -1L
    private var lastDiskTime = 0L
    private var lastRx = -1L
    private var lastTx = -1L
    private var lastNetTime = 0L
    private var lastGpuMs = 0L
    private var lastFrames: Map<String, Long> = emptyMap()
    private var lastFramesTime = 0L
    private var lastShizukuStatus: ShizukuStatus? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            logger.cleanupOld()
            resolver.refresh()
            val logs = logger.load()
            _state.update { it.copy(logs = logs, logPermission = logger.hasPermission()) }
        }
        viewModelScope.launch {
            shizuku.status.collect { s ->
                _state.update { it.copy(shizuku = s) }
                val last = lastShizukuStatus
                lastShizukuStatus = s
                if (last != null && last != s) {
                    addLog("SHIZUKU", if (s == ShizukuStatus.READY) "OK" else "INFO", s.text(localCtx()))
                }
            }
        }
    }

    private fun localCtx() = LocaleHelper.localized(getApplication())

    private fun str(@StringRes id: Int, vararg args: Any): String = localCtx().getString(id, *args)

    // ---------------------------------------------------------------- pemantauan

    private var uidNetPrev: Map<Int, Pair<Long, Long>> = emptyMap()
    private var uidNetTime = 0L

    @Volatile
    private var uidNetBps: Map<Int, Pair<Long, Long>> = emptyMap()
    private var netTick = 0

    private fun optionFlags(s: AppSettings): Int = if (s.effDisk) 1 else 0

    @Volatile
    private var pssKb: Map<Int, Long> = emptyMap()
    private var pssTick = 0

    /** PSS per proses dari smaps_rollup; dibaca tiap 3 putaran karena berat. */
    private fun samplePssNow() {
        val raw = shizuku.samplePss() ?: return
        val m = HashMap<Int, Long>()
        raw.lineSequence().forEach { l ->
            val p = l.split('\t')
            if (p.size >= 2) {
                val pid = p[0].toIntOrNull()
                val kb = p[1].toLongOrNull()
                if (pid != null && kb != null) m[pid] = kb
            }
        }
        if (m.isNotEmpty()) pssKb = m
    }

    fun setColPss(on: Boolean) {
        updateSettings { it.copy(colPss = on) }
        pssKb = emptyMap()
        pssTick = 0
    }

    /** Pindah mode Biasa/Lite. Pilihan kolom dan penjaga sambungan tidak diubah, hanya diabaikan di Lite. */
    fun setLite(on: Boolean) {
        updateSettings { it.copy(lite = on) }
        shizuku.setOptions(optionFlags(_state.value.settings))
        sampler.reset()
        uidNetBps = emptyMap()
        uidNetPrev = emptyMap()
        uidNetTime = 0L
        pssKb = emptyMap()
        pssTick = 0
    }

    /** Jumlah unduh/unggah per UID, dibaca jarang karena berat; hasilnya jadi kecepatan. */
    private fun sampleUidNet() {
        val raw = shizuku.sampleNet() ?: return
        val now = SystemClock.elapsedRealtime()
        val cur = HashMap<Int, Pair<Long, Long>>()
        raw.lineSequence().forEach { line ->
            val p = line.split('\t')
            if (p.size >= 3) {
                val uid = p[0].toIntOrNull()
                val rx = p[1].toLongOrNull()
                val tx = p[2].toLongOrNull()
                if (uid != null && rx != null && tx != null) cur[uid] = rx to tx
            }
        }
        val dt = (now - uidNetTime) / 1000f
        if (uidNetTime > 0L && dt > 0f && cur.isNotEmpty()) {
            val out = HashMap<Int, Pair<Long, Long>>()
            for ((uid, v) in cur) {
                val pv = uidNetPrev[uid] ?: continue
                out[uid] = ((v.first - pv.first) / dt).toLong().coerceAtLeast(0L) to
                    ((v.second - pv.second) / dt).toLong().coerceAtLeast(0L)
            }
            uidNetBps = out
        }
        uidNetPrev = cur
        uidNetTime = now
    }

    fun setKeepAlive(on: Boolean) = updateSettings { it.copy(keepAlive = on) }

    fun setAudioLevel(on: Boolean) = updateSettings { it.copy(audioLevel = on) }

    fun setColDisk(on: Boolean) {
        updateSettings { it.copy(colDisk = on) }
        shizuku.setOptions(optionFlags(_state.value.settings))
        sampler.reset()
    }

    fun setColNet(on: Boolean) {
        updateSettings { it.copy(colNet = on) }
        uidNetBps = emptyMap()
        uidNetPrev = emptyMap()
        uidNetTime = 0L
    }

    /** Mulai memantau (dipanggil saat layar terlihat). */
    fun start() {
        if (job?.isActive == true) return
        sampler.reset()
        resetTotals()
        uidNetPrev = emptyMap()
        uidNetTime = 0L
        uidNetBps = emptyMap()
        shizuku.setOptions(optionFlags(_state.value.settings))
        job = viewModelScope.launch(Dispatchers.Default) {
            while (isActive) {
                val s = collector.collect()
                _state.update { old ->
                    old.copy(
                        snapshot = s,
                        cpuHistory = (old.cpuHistory + s.appCpuPercent).takeLast(HISTORY_SIZE),
                        ramHistory = (old.ramHistory + s.ramUsedPercent).takeLast(HISTORY_SIZE),
                    )
                }
                if (screen == Screens.PROCESS) sampleNet()
                if (shizuku.isReady) {
                    when (screen) {
                        Screens.PROCESS -> {
                            sampleProcessesOnce()
                            sampleTotals()
                            if (!_state.value.settings.lite) sampleGpuIfDue()
                        }
                        Screens.DETAIL, Screens.BACKGROUND -> sampleProcessesOnce()
                        Screens.PERFORMANCE -> sampleTotals()
                    }
                    if (isProcessScreen(screen) && _state.value.settings.effNet) {
                        if (netTick++ % 3 == 0) sampleUidNet()
                    }
                    if (isProcessScreen(screen) && _state.value.settings.effPss) {
                        if (pssTick++ % 3 == 0) samplePssNow()
                    }
                }
                delay(_state.value.settings.effInterval)
            }
        }
    }

    /** Berhenti memantau (dipanggil saat layar tidak terlihat) agar hemat baterai. */
    fun stop() {
        job?.cancel()
        job = null
    }

    fun setScreen(index: Int) {
        if (index == screen) return
        val wasProcessScreen = isProcessScreen(screen)
        screen = index
        if (!wasProcessScreen && isProcessScreen(index)) sampler.reset()
        resetTotals()
        if (index == Screens.SERVICE) loadServices()
        if (index == Screens.LOG) refreshLogs()
    }

    private fun isProcessScreen(s: Int) =
        s == Screens.PROCESS || s == Screens.DETAIL || s == Screens.BACKGROUND

    private fun resetTotals() {
        lastCpuTotal = -1L
        lastDiskTime = 0L
        lastNetTime = 0L
        lastGpuMs = 0L
        lastFrames = emptyMap()
        lastFramesTime = 0L
    }

    private fun sampleProcessesOnce() {
        val raw = shizuku.sampleProcesses() ?: return
        val parsed0 = sampler.parse(raw, resolver, _state.value.customLabels, selfPkg)
        val activePid = shizuku.servicePid
        val parsed = if (activePid > 0) {
            parsed0.map { p ->
                if (p.isSelf && p.pid != activePid && p.name == "$selfPkg:service") p.copy(staleService = true) else p
            }
        } else {
            parsed0
        }
        val netOn = _state.value.settings.effNet
        val netNow = uidNetBps
        val pssNow = pssKb
        val pssOn = _state.value.settings.effPss && pssNow.isNotEmpty()
        val list = if ((netOn && netNow.isNotEmpty()) || pssOn) {
            parsed.map { p ->
                var q = p
                val n = if (netOn) netNow[p.uid] else null
                if (n != null) q = q.copy(netDownBps = n.first, netUpBps = n.second)
                if (pssOn) pssNow[p.pid]?.let { q = q.copy(pssKb = it) }
                q
            }
        } else {
            parsed
        }.let { decorate(it, _state.value) }
        _state.update { st ->
            var expanded = st.expanded
            var init = st.expandedInit
            if (!init && list.isNotEmpty()) {
                expanded = if (st.settings.treeMode == TREE_REAL) defaultExpanded(list) else emptySet()
                init = true
            }
            st.copy(
                processes = list,
                expanded = expanded,
                expandedInit = init,
                kills = cleanupFailedMarks(st.kills, list),
            )
        }
    }

    /** Awalnya buka init dan zygote supaya daftar aplikasi langsung terlihat. */
    private fun defaultExpanded(list: List<ProcessInfo>): Set<Int> =
        list.filter { it.pid == 1 || it.name.startsWith("zygote") }.map { it.pid }.toSet()

    private fun cleanupFailedMarks(
        kills: Map<Int, KillMark>,
        list: List<ProcessInfo>,
    ): Map<Int, KillMark> {
        if (kills.isEmpty()) return kills
        return kills.filterValues { m ->
            m.status != KillStatus.FAILED ||
                list.any { it.pid == m.info.pid && it.startTicks == m.info.startTicks }
        }
    }

    /** CPU seluruh HP (/proc/stat) dan kecepatan baca/tulis disk (/proc/diskstats). */
    private fun sampleTotals() {
        val now = SystemClock.elapsedRealtime()

        val stat = shizuku.readFile("/proc/stat")
        val line = stat?.lineSequence()?.firstOrNull { it.startsWith("cpu ") }
        if (line != null) {
            val n = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (n.size >= 5) {
                val idle = n[3] + n[4]
                val total = n.take(8).sum()
                val busy = total - idle
                if (lastCpuTotal >= 0 && total > lastCpuTotal) {
                    val pct = ((busy - lastCpuBusy).toFloat() / (total - lastCpuTotal) * 100f)
                        .coerceIn(0f, 100f)
                    SysInfo.writeCpu(getApplication<Application>(), pct)
                    _state.update {
                        it.copy(
                            totalCpu = pct,
                            totalCpuHistory = (it.totalCpuHistory + pct).takeLast(HISTORY_SIZE),
                        )
                    }
                }
                lastCpuBusy = busy
                lastCpuTotal = total
            }
        }

        val disk = shizuku.readFile("/proc/diskstats")
        if (!disk.isNullOrEmpty()) {
            var read = 0L
            var write = 0L
            var found = false
            disk.lineSequence().forEach { l ->
                val p = l.trim().split(Regex("\\s+"))
                if (p.size >= 10 && WHOLE_DISK.matches(p[2])) {
                    val r = p[5].toLongOrNull()
                    val w = p[9].toLongOrNull()
                    if (r != null && w != null) {
                        read += r * 512
                        write += w * 512
                        found = true
                    }
                }
            }
            if (found) {
                if (lastDiskTime > 0 && now > lastDiskTime && read >= lastDiskRead && write >= lastDiskWrite) {
                    val dt = (now - lastDiskTime) / 1000f
                    _state.update {
                        it.copy(
                            diskReadBps = ((read - lastDiskRead) / dt).toLong(),
                            diskWriteBps = ((write - lastDiskWrite) / dt).toLong(),
                        )
                    }
                }
                lastDiskRead = read
                lastDiskWrite = write
                lastDiskTime = now
            }
        }
    }

    /** Kecepatan unduh dan unggah seluruh HP. Tidak butuh Shizuku. */
    private fun sampleNet() {
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        if (rx < 0 || tx < 0) return
        val now = SystemClock.elapsedRealtime()
        if (lastNetTime > 0 && now > lastNetTime && rx >= lastRx && tx >= lastTx) {
            val dt = (now - lastNetTime) / 1000f
            _state.update {
                it.copy(
                    netDownBps = ((rx - lastRx) / dt).toLong(),
                    netUpBps = ((tx - lastTx) / dt).toLong(),
                )
            }
        }
        lastRx = rx
        lastTx = tx
        lastNetTime = now
    }

    /**
     * Pemakai GPU per aplikasi. Utama: memori GPU per proses. Cadangan: jumlah frame yang
     * digambar aplikasi di layar. Diperbarui paling cepat tiap 5 detik karena memanggil dumpsys.
     */
    private fun sampleGpuIfDue() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastGpuMs < GPU_INTERVAL_MS) return
        lastGpuMs = now

        val raw = shizuku.sampleGpu() ?: return
        val procs = _state.value.processes

        if (raw.isNotBlank()) {
            val bytesByPid = HashMap<Int, Long>()
            raw.lineSequence().filter { !it.startsWith("#") }.forEach { l ->
                val p = l.split('\t')
                val pid = p.getOrNull(0)?.toIntOrNull()
                val b = p.getOrNull(1)?.toLongOrNull()
                if (pid != null && b != null) bytesByPid[pid] = b
            }
            val byKey = LinkedHashMap<String, GpuApp>()
            for (pr in procs) {
                val b = bytesByPid[pr.pid] ?: continue
                val old = byKey[pr.labelKey]
                byKey[pr.labelKey] = if (old == null) {
                    GpuApp(pr.labelKey, pr.displayName, b, null)
                } else {
                    old.copy(bytes = old.bytes + b)
                }
            }
            val apps = byKey.values.sortedByDescending { it.bytes }
            _state.update { it.copy(gpu = GpuState(true, GpuMode.MEMORY, apps)) }
            return
        }

        // Cadangan: frame yang digambar aplikasi yang sedang terlihat.
        val candidates = procs
            .filter { it.killable && !it.isSelf && it.oomAdj <= 200 }
            .mapNotNull { it.pkg }
            .distinct()
            .take(5)
        if (candidates.isEmpty()) {
            _state.update { it.copy(gpu = GpuState(true, GpuMode.NONE)) }
            return
        }
        val out = shizuku.gfxFrames(candidates.joinToString(",")) ?: return
        val frames = HashMap<String, Long>()
        out.lineSequence().forEach { l ->
            val p = l.split('\t')
            val n = p.getOrNull(1)?.toLongOrNull()
            if (p.size >= 2 && n != null) frames[p[0]] = n
        }
        if (frames.isEmpty()) {
            _state.update { it.copy(gpu = GpuState(true, GpuMode.NONE)) }
            return
        }
        val dt = (now - lastFramesTime) / 1000f
        val apps = ArrayList<GpuApp>()
        if (lastFramesTime > 0 && dt > 0f) {
            for ((pkg, n) in frames) {
                val before = lastFrames[pkg] ?: continue
                val fps = (n - before) / dt
                if (fps > 0.5f) {
                    val name = procs.firstOrNull { it.pkg == pkg }?.displayName ?: pkg
                    apps.add(GpuApp(pkg, name, 0L, fps))
                }
            }
        }
        lastFrames = frames
        lastFramesTime = now
        _state.update { it.copy(gpu = GpuState(true, GpuMode.FRAMES, apps.sortedByDescending { a -> a.fps })) }
    }

    // ---------------------------------------------------------------- pohon

    fun toggleExpand(pid: Int) = _state.update {
        it.copy(expanded = if (pid in it.expanded) it.expanded - pid else it.expanded + pid)
    }

    fun expandAll() = _state.update {
        it.copy(
            expanded = if (it.settings.treeMode == TREE_REAL) {
                pidsWithChildren(it.processes)
            } else {
                appTreeParentIds(it.processes, if (it.settings.lite) emptyList() else it.services)
            },
        )
    }

    fun collapseAll() = _state.update { it.copy(expanded = emptySet()) }

    // ---------------------------------------------------------------- kill

    fun kill(target: ProcessInfo, tree: Boolean) {
        if (!target.killable || !shizuku.isReady) return
        val st0 = _state.value
        val victims = (
            if (tree) {
                if (st0.settings.treeMode == TREE_REAL) {
                    subtreePostOrder(target, st0.processes)
                } else {
                    appSubtreePostOrder(target, st0.processes)
                }
            } else {
                listOf(target)
            }
            ).filter { !it.isSelf || it.staleService } // jaga-jaga: aplikasi ini tidak pernah mematikan dirinya sendiri
        if (victims.isEmpty()) return

        _state.update { st ->
            st.copy(
                kills = st.kills + victims.associate { it.pid to KillMark(it, KillStatus.KILLING) },
                expanded = if (tree) st.expanded + victims.map { it.pid } else st.expanded,
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val results = victims.map { it to shizuku.killPid(it.pid, 9) }
            val rootRc = results.last().second

            // Shell biasanya ditolak saat kill langsung ke aplikasi lain, jadi untuk
            // proses yang gagal dicoba "am force-stop" pada paketnya (satu kali per paket).
            val failedPkgs = results
                .filter { it.second != 0 }
                .mapNotNull { it.first.pkg }
                .distinct()
            val notes = ArrayList<String>()
            for (pkg in failedPkgs) {
                val out = shizuku.forceStop(pkg)
                notes.add(
                    when {
                        out == null -> str(R.string.note_force_stop_unavailable, pkg)
                        out.isEmpty() -> str(R.string.note_force_stop, pkg)
                        else -> str(R.string.note_force_stop_failed, pkg, out)
                    },
                )
            }
            val forceStopNote = notes.joinToString("; ")

            delay(1200)
            sampleProcessesOnce()

            val now = _state.value.processes
            val survivors = victims.filter { v ->
                now.any { it.pid == v.pid && it.startTicks == v.startTicks }
            }
            val survivorPids = survivors.map { it.pid }.toSet()
            val victimPids = victims.map { it.pid }.toSet()

            _state.update { st ->
                st.copy(
                    kills = st.kills.mapValues { (pid, m) ->
                        if (pid in victimPids) {
                            m.copy(status = if (pid in survivorPids) KillStatus.FAILED else KillStatus.DONE)
                        } else {
                            m
                        }
                    },
                )
            }

            logKill(target, tree, victims.size, survivors.size, rootRc, forceStopNote)

            delay(1300)
            _state.update { st ->
                st.copy(kills = st.kills.filterValues { it.status != KillStatus.DONE })
            }
        }
    }

    private fun logKill(
        target: ProcessInfo,
        tree: Boolean,
        total: Int,
        failed: Int,
        rootRc: Int,
        note: String,
    ) {
        val who = "${target.displayName} (PID ${target.pid})"
        val ok = failed == 0
        val msg = if (tree) {
            str(R.string.log_kill_tree, who, total - 1, total - failed, failed)
        } else if (ok) {
            str(R.string.log_kill_ok, who)
        } else {
            str(R.string.log_kill_fail, who, errnoText(rootRc))
        }
        addLog("KILL", if (ok) "OK" else "FAIL", if (note.isEmpty()) msg else "$msg; $note")
    }

    private fun errnoText(rc: Int) = when (rc) {
        0 -> str(R.string.err_signal_sent_alive)
        1 -> str(R.string.err_denied)
        3 -> str(R.string.err_not_found)
        -1 -> str(R.string.err_shizuku_unavailable)
        else -> str(R.string.err_errno, rc)
    }

    // ---------------------------------------------------------------- mode

    /** Cari aplikasi yang sedang disuspend. Tidak butuh Shizuku. */
    fun refreshSuspended() {
        viewModelScope.launch(Dispatchers.IO) {
            val pm = getApplication<Application>().packageManager
            val list = try {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
                    .map { it.packageName }
                    .filter { it != selfPkg && try { pm.isPackageSuspended(it) } catch (e: Exception) { false } }
                    .sortedBy { resolver.label(it).lowercase() }
            } catch (e: Exception) {
                emptyList()
            }
            _state.update { it.copy(suspended = list) }
        }
    }

    /** True jika aplikasi ini terlalu penting untuk dihentikan atau dibekukan. */
    fun isModeProtected(pkg: String): Boolean = pkg in protectedPackages(getApplication())

    /** Terapkan [mode] ke aplikasi milik [target] (per paket, bukan per proses). */
    fun setMode(target: ProcessInfo, mode: Int) {
        val pkg = target.pkg ?: return
        if (!target.killable || target.isSelf) return
        applyModeTo(pkg, target.displayName, mode)
    }

    /** Kembalikan satu aplikasi ke Mode Normal (dipakai daftar "Aplikasi dengan Mode"). */
    fun restoreMode(pkg: String) = applyModeTo(pkg, resolver.label(pkg), Modes.NORMAL)

    /** Kembalikan semua aplikasi yang sedang diberi mode ke Normal. */
    fun restoreAllModes() {
        _state.value.modes.keys.toList().forEach { restoreMode(it) }
    }

    private fun applyModeTo(pkg: String, name: String, mode: Int) {
        if (!shizuku.isReady) return
        if ((mode == Modes.SLEEPING || mode == Modes.FROZEN) && isModeProtected(pkg)) return
        val who = "$name ($pkg)"
        val modeName = str(Modes.nameRes(mode))
        viewModelScope.launch(Dispatchers.IO) {
            val out = shizuku.applyMode(pkg, mode)
            val head = out?.lineSequence()?.firstOrNull().orEmpty()
            val okCount = head.substringBefore('/').toIntOrNull() ?: 0
            val failedSteps = out?.lineSequence()?.drop(1)?.filter { it.isNotBlank() }?.toList().orEmpty()

            if (out == null || okCount == 0) {
                addLog("MODE", "FAIL", str(R.string.log_mode_fail, modeName, who))
                toast(str(R.string.toast_mode_fail, modeName))
                return@launch
            }

            _state.update { st ->
                val m = st.modes.toMutableMap()
                if (mode == Modes.NORMAL) m.remove(pkg) else m[pkg] = mode
                st.copy(modes = m)
            }
            modeStore.save(_state.value.modes)
            scheduleBackup()

            val note = if (failedSteps.isEmpty()) "" else "; " + str(R.string.log_mode_partial, failedSteps.joinToString(", "))
            addLog("MODE", if (failedSteps.isEmpty()) "OK" else "INFO", str(R.string.log_mode_ok, modeName, who) + note)
            toast(str(R.string.toast_mode_ok, modeName, name))

            if (mode == Modes.SLEEPING || mode == Modes.FROZEN) {
                delay(1200)
                sampleProcessesOnce()
            }
            refreshSuspended()
        }
    }

    private suspend fun toast(text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(getApplication<Application>(), text, Toast.LENGTH_LONG).show()
    }

    // ---------------------------------------------------------------- layanan

    private fun parseServices(raw: String): List<ServiceInfo> = raw.lineSequence().mapNotNull { line ->
        val p = line.split('\t', limit = 4)
        if (p.size < 4 || p[0].isEmpty()) {
            null
        } else {
            val pkg = p[0].substringBefore('/')
            ServiceInfo(
                component = p[0],
                pid = p[1].toIntOrNull(),
                foreground = p[2] == "1",
                processName = p[3],
                pkg = pkg,
                label = resolver.lookup(pkg)?.second,
            )
        }
    }.toList()

    @Volatile
    private var quietBusy = false

    /** Muat ulang daftar layanan tanpa menyentuh tanda "memuat" (dipakai Pohon Aplikasi). */
    suspend fun refreshServicesQuiet() {
        if (quietBusy || !shizuku.isReady) return
        quietBusy = true
        try {
            val raw = withContext(Dispatchers.IO) { shizuku.listServices() } ?: return
            val list = parseServices(raw)
            _state.update { it.copy(services = list) }
        } finally {
            quietBusy = false
        }
    }

    fun loadServices() {
        _state.update { it.copy(servicesLoading = true, servicesError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val raw = shizuku.listServices()
            if (raw == null) {
                _state.update {
                    it.copy(servicesLoading = false, servicesError = R.string.services_error_not_ready)
                }
                return@launch
            }
            val list = parseServices(raw)
            _state.update {
                it.copy(
                    services = list,
                    servicesLoading = false,
                    servicesError = if (list.isEmpty()) R.string.services_error_empty else null,
                )
            }
        }
    }

    // ---------------------------------------------------------------- properti dan label

    /** Lokasi berkas program (tujuan /proc/<pid>/exe), atau kosong jika tidak terbaca. */
    fun loadExePath(pid: Int): String = shizuku.readLink("/proc/$pid/exe").orEmpty()

    private fun isIdLang(s: AppSettings): Boolean {
        val lang = s.language.ifEmpty { java.util.Locale.getDefault().language }
        return lang == "id" || lang == "in"
    }

    /** Pasang nama kustom, deskripsi bawaan, dan informasi ke daftar proses. */
    private fun decorate(list: List<ProcessInfo>, st: UiState): List<ProcessInfo> {
        val orig = st.settings.showOriginal
        val id = isIdLang(st.settings)
        return list.map { p ->
            if (p.isGroup) return@map p
            val key = p.labelKey
            val custom = if (orig) null else st.customLabels[key]
            val builtin = if (p.isMiniProcess) BuiltinDict.mini else if (p.label == null) BuiltinDict.lookup(p.name) else null
            val builtinLabel = if (orig || custom != null || builtin == null) null else if (id) builtin.idLabel else builtin.enLabel
            val info = st.customInfo[key] ?: builtin?.let { if (id) it.idInfo else it.enInfo }
            if (custom == p.customLabel && builtinLabel == p.builtinLabel && info == p.info) {
                p
            } else {
                p.copy(customLabel = custom, builtinLabel = builtinLabel, info = info)
            }
        }
    }

    private fun redecorate() {
        _state.update { st -> st.copy(processes = decorate(st.processes, st)) }
    }

    fun setShowOriginal(on: Boolean) {
        updateSettings { it.copy(showOriginal = on) }
        redecorate()
    }

    /** Simpan satu entri kamus. Deskripsi dan informasi kosong semuanya = hapus entri. */
    fun setDictEntry(key: String, desc: String, info: String) {
        val k = key.trim()
        if (k.isEmpty()) return
        val d = desc.trim().take(MAX_LABEL_LENGTH)
        val i = info.trim().take(MAX_INFO_LENGTH)
        val labels = _state.value.customLabels.toMutableMap()
        val infos = _state.value.customInfo.toMutableMap()
        if (d.isEmpty()) labels.remove(k) else labels[k] = d
        if (i.isEmpty()) infos.remove(k) else infos[k] = i
        labelStore.save(labels)
        infoStore.save(infos)
        _state.update { st ->
            val n = st.copy(customLabels = labels, customInfo = infos)
            n.copy(processes = decorate(n.processes, n))
        }
        scheduleBackup()
    }

    fun deleteDictEntry(key: String) = setDictEntry(key, "", "")

    fun loadCmdline(pid: Int): String =
        shizuku.readFile("/proc/$pid/cmdline")?.replace('\u0000', ' ')?.trim().orEmpty()

    /** Beri nama label buatan. Nama kosong menghapusnya (kembali ke nama asli). */
    fun setCustomLabel(key: String, name: String) {
        val clean = name.trim().take(MAX_LABEL_LENGTH)
        val map = _state.value.customLabels.toMutableMap()
        if (clean.isEmpty()) map.remove(key) else map[key] = clean
        labelStore.save(map)
        _state.update { st ->
            val n = st.copy(customLabels = map)
            n.copy(processes = decorate(n.processes, n))
        }
        scheduleBackup()
    }

    // ---------------------------------------------------------------- log

    private fun addLog(type: String, level: String, message: String) {
        if (!_state.value.settings.logEnabled) return
        val e = LogEntry(System.currentTimeMillis(), type, level, message)
        _state.update { it.copy(logs = (listOf(e) + it.logs).take(MAX_LOGS)) }
        viewModelScope.launch(Dispatchers.IO) { logger.append(e) }
    }

    fun refreshLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            logger.flush()
            val logs = logger.load()
            _state.update { it.copy(logs = logs, logPermission = logger.hasPermission()) }
        }
    }

    fun clearLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            logger.clearAll()
            _state.update { it.copy(logs = emptyList()) }
        }
    }

    // ---------------------------------------------------------------- pengaturan dan lain-lain

    fun setIntervalMs(ms: Long) = updateSettings { it.copy(intervalMs = ms) }

    fun setThemeMode(mode: Int) = updateSettings { it.copy(themeMode = mode) }

    /** Ubah pengaturan Kunci Aplikasi. Panggil hanya setelah verifikasi berhasil. */
    fun setLockConfig(change: (AppSettings) -> AppSettings) = updateSettings(change)

    fun setLocked(locked: Boolean) = _state.update { it.copy(locked = locked) }

    /** Waktu terakhir aksi berbahaya diverifikasi (untuk masa tenggang). */
    var lastActionAuth = 0L

    private var backgroundAt = 0L

    fun markBackground() {
        backgroundAt = SystemClock.elapsedRealtime()
    }

    /** Kunci lagi jika aplikasi ditinggalkan lebih dari 30 detik. */
    fun relockIfStale() {
        if (backgroundAt > 0 && SystemClock.elapsedRealtime() - backgroundAt > RELOCK_AFTER_MS) setLocked(true)
    }

    fun setLogEnabled(enabled: Boolean) = updateSettings { it.copy(logEnabled = enabled) }

    /** 0 = Pohon Aplikasi, 1 = Pohon Asli. Cabang yang terbuka diatur ulang sesuai tampilan. */
    fun setTreeMode(mode: Int) {
        if (_state.value.settings.treeMode == mode) return
        updateSettings { it.copy(treeMode = mode) }
        _state.update {
            it.copy(expanded = if (mode == TREE_REAL) defaultExpanded(it.processes) else emptySet())
        }
    }

    /** "" = ikuti sistem, "en", atau "id". Activity perlu dibuat ulang setelah ini. */
    fun setLanguage(tag: String) = updateSettings { it.copy(language = tag) }

    private fun updateSettings(change: (AppSettings) -> AppSettings) {
        val s = change(_state.value.settings)
        settingsStore.save(s)
        _state.update { it.copy(settings = s) }
        scheduleBackup()
    }

    // ---------------------------------------------------------------- salinan database, snapshot, impor

    /** Tulis salinan database ke .lib32/Database (ditunda 2 detik agar perubahan beruntun jadi satu tulisan). */
    private fun scheduleBackup() {
        backupJob?.cancel()
        backupJob = viewModelScope.launch(Dispatchers.IO) {
            delay(2000)
            // Jangan menimpa salinan lama sebelum pengguna menjawab tawaran pemulihan.
            if (freshInstall && !restoreResolved && BackupDb.exists()) return@launch
            val st = _state.value
            BackupDb.write(st.customLabels, st.customInfo, st.modes, st.settings)
        }
    }

    /** Dipanggil saat layar dibuka: tawarkan pemulihan setelah pasang ulang bila salinan ditemukan. */
    fun checkRestore() {
        if (restoreResolved || _state.value.restoreOffer) {
            if (restoreResolved && AppFolders.hasAccess() && !BackupDb.exists()) scheduleBackup()
            return
        }
        if (!freshInstall) {
            restoreResolved = true
            if (AppFolders.hasAccess() && !BackupDb.exists()) scheduleBackup()
            return
        }
        if (!AppFolders.hasAccess()) return
        if (!BackupDb.exists()) {
            restoreResolved = true
            scheduleBackup()
            return
        }
        _state.update { it.copy(restoreOffer = true) }
    }

    private var retentionDone = false

    /** Rapikan log lama sekali per pembukaan aplikasi. */
    fun runLogRetention() {
        if (retentionDone) return
        retentionDone = true
        viewModelScope.launch(Dispatchers.IO) {
            LogRetention.run()
            MiniApps.ensurePermissions()
        }
    }

    fun resolveRestore(accept: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val d = if (accept) BackupDb.read() else null
            if (d != null) {
                labelStore.save(d.labels)
                infoStore.save(d.info)
                modeStore.save(d.modes)
                val s = BackupDb.applyTo(_state.value.settings, d.settings)
                settingsStore.save(s)
                _state.update { st ->
                    val n = st.copy(customLabels = d.labels, customInfo = d.info, modes = d.modes, settings = s, restoreOffer = false)
                    n.copy(processes = decorate(n.processes, n))
                }
            } else {
                _state.update { it.copy(restoreOffer = false) }
            }
            restoreResolved = true
            scheduleBackup()
        }
    }

    /** Simpan daftar proses saat ini ke snapshot/proses-*.txt. Hasil: berkas, atau null jika gagal. */
    fun saveSnapshot(): java.io.File? {
        if (!AppFolders.ensure(AppFolders.snapshot)) return null
        return try {
            val st = _state.value
            val sb = StringBuilder()
            sb.append("Task Process Manager snapshot ").append(AppFolders.stamp()).append('\n')
            sb.append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
                .append(", Android ").append(android.os.Build.VERSION.RELEASE).append('\n')
            sb.append("pid\tppid\tuid\tstate\tcpu%\trssKB\tthreads\tname\tlabel\n")
            st.processes.filter { !it.isGroup }.sortedBy { it.pid }.forEach { p ->
                sb.append(p.pid).append('\t').append(p.ppid).append('\t').append(p.uid).append('\t')
                    .append(p.state).append('\t').append("%.1f".format(p.cpuPercent)).append('\t')
                    .append(p.rssKb).append('\t').append(p.threads).append('\t')
                    .append(p.name).append('\t').append(p.label ?: p.customLabel ?: "").append('\n')
            }
            java.io.File(AppFolders.snapshot, "proses-${AppFolders.stamp()}.txt").also { it.writeText(sb.toString()) }
        } catch (e: Exception) {
            null
        }
    }

    /** Gabungkan entri kamus hasil impor; entri dengan target sama ditimpa. */
    fun importDict(entries: List<DictFile.Entry>) {
        val labels = _state.value.customLabels.toMutableMap()
        val infos = _state.value.customInfo.toMutableMap()
        for (e in entries) {
            val d = e.desc.trim().take(MAX_LABEL_LENGTH)
            val i = e.info.trim().take(MAX_INFO_LENGTH)
            if (d.isEmpty() && i.isEmpty()) continue
            if (d.isEmpty()) labels.remove(e.key) else labels[e.key] = d
            if (i.isEmpty()) infos.remove(e.key) else infos[e.key] = i
        }
        labelStore.save(labels)
        infoStore.save(infos)
        _state.update { st ->
            val n = st.copy(customLabels = labels, customInfo = infos)
            n.copy(processes = decorate(n.processes, n))
        }
        scheduleBackup()
    }

    /** Baris pemutar suara aktif dari `dumpsys audio`, atau null jika Shizuku belum siap. */
    fun audioPlayersRaw(): String? = shizuku.audioPlayers()

    fun audioRecordersRaw(): String? = shizuku.audioRecorders()

    fun refreshShizuku(force: Boolean = false) = shizuku.refresh(force)

    fun requestShizukuPermission() = shizuku.requestPermission()

    fun refreshApps() {
        viewModelScope.launch(Dispatchers.IO) { resolver.refresh() }
    }

    fun refreshRecentApps() {
        viewModelScope.launch(Dispatchers.Default) {
            val ctx = getApplication<Application>()
            val granted = hasUsageAccess(ctx)
            val apps = if (granted) {
                try {
                    loadRecentApps(ctx)
                } catch (e: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            _state.update { it.copy(usageAccess = granted, recentApps = apps) }
        }
    }

    override fun onCleared() {
        ShizukuHub.release()
        super.onCleared()
    }

    private companion object {
        const val TREE_REAL = 1
        const val RELOCK_AFTER_MS = 30_000L
        const val HISTORY_SIZE = 60
        const val MAX_LOGS = 2000
        const val MAX_LABEL_LENGTH = 40
        const val MAX_INFO_LENGTH = 300
        const val GPU_INTERVAL_MS = 5000L
        val WHOLE_DISK = Regex("sd[a-z]+|mmcblk\\d+|nvme\\d+n\\d+|vd[a-z]+")
    }
}
