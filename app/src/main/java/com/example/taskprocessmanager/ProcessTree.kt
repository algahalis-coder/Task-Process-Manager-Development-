package com.example.taskprocessmanager

/** Satu baris pohon yang terlihat di layar. */
data class TreeRow(
    val p: ProcessInfo,
    val depth: Int,
    val hasChildren: Boolean,
    val expanded: Boolean,
    /** Jumlah semua keturunan (proses dan layanan), untuk tulisan "Nama (n)". */
    val descendants: Int = 0,
)

private fun childrenMap(list: List<ProcessInfo>): Map<Int, List<ProcessInfo>> =
    list.groupBy { it.ppid }.mapValues { (_, v) -> v.sortedBy { it.pid } }

/** Ratakan pohon proses menjadi daftar baris, hanya cabang yang terbuka. */
fun buildTreeRows(list: List<ProcessInfo>, expanded: Set<Int>): List<TreeRow> {
    val pids = HashSet<Int>()
    list.forEach { pids.add(it.pid) }
    val kids = childrenMap(list)
    val roots = list.filter { it.ppid !in pids || it.ppid == it.pid }.sortedBy { it.pid }

    val out = ArrayList<TreeRow>(list.size)
    val visited = HashSet<Int>()

    val counts = HashMap<Int, Int>()
    fun count(p: ProcessInfo, seen: HashSet<Int>): Int {
        if (!seen.add(p.pid)) return 0
        counts[p.pid]?.let { return it }
        var n = 0
        for (c in kids[p.pid].orEmpty()) if (c.pid != p.pid) n += 1 + count(c, seen)
        counts[p.pid] = n
        return n
    }

    fun walk(p: ProcessInfo, depth: Int) {
        if (!visited.add(p.pid)) return
        val children = kids[p.pid].orEmpty().filter { it.pid != p.pid }
        val open = p.pid in expanded
        out.add(TreeRow(p, depth, children.isNotEmpty(), open, count(p, HashSet())))
        if (open) children.forEach { walk(it, depth + 1) }
    }

    roots.forEach { walk(it, 0) }
    return out
}

/** Semua keturunan [root] (anak dulu), dengan [root] di urutan terakhir. */
fun subtreePostOrder(root: ProcessInfo, all: List<ProcessInfo>): List<ProcessInfo> {
    val kids = childrenMap(all)
    val visited = HashSet<Int>()
    val out = ArrayList<ProcessInfo>()

    fun walk(p: ProcessInfo) {
        if (!visited.add(p.pid)) return
        kids[p.pid].orEmpty().forEach { if (it.pid != p.pid) walk(it) }
        out.add(p)
    }

    walk(root)
    return out
}

/** PID yang punya anak, untuk "Buka semua". */
fun pidsWithChildren(list: List<ProcessInfo>): Set<Int> {
    val pids = HashSet<Int>()
    list.forEach { pids.add(it.pid) }
    return list.mapNotNull { if (it.ppid in pids && it.ppid != it.pid) it.ppid else null }.toSet()
}

/** Gabungkan proses nyata dengan baris "hantu" yang baru dimatikan agar merahnya tetap terlihat. */
fun withKillGhosts(list: List<ProcessInfo>, kills: Map<Int, KillMark>): List<ProcessInfo> {
    if (kills.isEmpty()) return list
    val present = HashSet<Int>()
    list.forEach { present.add(it.pid) }
    val ghosts = kills.values
        .filter { it.status != KillStatus.FAILED && it.info.pid !in present }
        .map { it.info }
    return if (ghosts.isEmpty()) list else list + ghosts
}

// ---------------------------------------------------------------- Pohon Aplikasi

/** PID palsu untuk baris kelompok "Sistem" (negatif, supaya tidak bentrok dengan PID asli). */
const val SYSTEM_GROUP_PID = -1000

/** Jumlah kecepatan; -1 bila tak satu pun diketahui. */
private fun sumBps(values: List<Long>): Long {
    val known = values.filter { it >= 0L }
    return if (known.isEmpty()) -1L else known.sum()
}

/** Baris aplikasi memakai jumlah baca/tulis disk dari semua prosesnya. */
private fun withGroupIo(main: ProcessInfo, group: List<ProcessInfo>): ProcessInfo =
    main.copy(
        readBps = sumBps(group.map { it.readBps }),
        writeBps = sumBps(group.map { it.writeBps }),
    )

/** Proses utama sebuah aplikasi: yang namanya sama dengan paket, atau PID terkecil. */
private fun mainOf(group: List<ProcessInfo>): ProcessInfo =
    group.firstOrNull { it.name == it.pkg } ?: group.minByOrNull { it.pid }!!

/** Nama pendek layanan dari komponen "paket/.Kelas". */
private fun shortServiceName(s: ServiceInfo): String {
    var n = s.component.substringAfter('/')
    if (n.startsWith(s.pkg + ".")) n = n.removePrefix(s.pkg + ".")
    return n.removePrefix(".")
}

/** Baris layanan buatan untuk satu proses (anak proses itu). PID palsunya stabil antar sampel. */
private fun serviceRows(
    services: List<ServiceInfo>,
    used: MutableSet<Int>,
): Map<Int, List<ProcessInfo>> {
    val byPid = HashMap<Int, MutableList<ProcessInfo>>()
    for (sv in services.sortedWith(compareByDescending<ServiceInfo> { it.foreground }.thenBy { it.component })) {
        val pid = sv.pid ?: continue
        var id = SERVICE_PID_BASE - (Math.abs((sv.component + "#" + pid).hashCode()) % 1_000_000)
        while (!used.add(id)) id--
        byPid.getOrPut(pid) { ArrayList() }.add(
            ProcessInfo(
                pid = id,
                ppid = pid,
                name = shortServiceName(sv),
                state = if (sv.foreground) 'F' else 'S',
                cpuPercent = 0f,
                cpuTicks = 0L,
                rssKb = 0L,
                threads = 0,
                startTicks = 0L,
                uid = -1,
                oomAdj = 0,
                arch = "-",
                pkg = sv.pkg,
                label = null,
                customLabel = null,
            ),
        )
    }
    return byPid
}

/**
 * Pohon Aplikasi: tiap aplikasi satu baris di atas, proses :sub-nya dan layanannya di bawahnya,
 * semua proses sistem dikumpulkan di kelompok "Sistem" paling bawah.
 */
fun buildAppTreeRows(
    list: List<ProcessInfo>,
    expanded: Set<Int>,
    systemLabel: String,
    services: List<ServiceInfo> = emptyList(),
): List<TreeRow> {
    val apps = list.filter { it.pkg != null && it.label != null }.groupBy { it.pkg!! }
    val system = list.filter { it.pkg == null || it.label == null }.sortedBy { it.pid }
    val svc = serviceRows(services, HashSet())

    val out = ArrayList<TreeRow>(list.size + 1)

    fun addProcess(p: ProcessInfo, depth: Int) {
        val own = svc[p.pid].orEmpty()
        val open = p.pid in expanded
        out.add(TreeRow(p, depth, own.isNotEmpty(), open, own.size))
        if (open) own.forEach { out.add(TreeRow(it, depth + 1, false, false)) }
    }

    apps.values
        .map { group -> mainOf(group) to group }
        .sortedBy { (main, _) -> main.displayName.lowercase() }
        .forEach { (main, group) ->
            val others = group.filter { it.pid != main.pid }.sortedBy { it.pid }
            val mainServices = svc[main.pid].orEmpty()
            val total = others.size + group.sumOf { svc[it.pid]?.size ?: 0 }
            val open = main.pid in expanded
            out.add(TreeRow(withGroupIo(main, group), 0, others.isNotEmpty() || mainServices.isNotEmpty(), open, total))
            if (open) {
                mainServices.forEach { out.add(TreeRow(it, 1, false, false)) }
                others.forEach { addProcess(it, 1) }
            }
        }

    if (system.isNotEmpty()) {
        val header = ProcessInfo(
            pid = SYSTEM_GROUP_PID,
            ppid = 0,
            name = systemLabel,
            state = 'S',
            cpuPercent = system.sumOf { it.cpuPercent.toDouble() }.toFloat(),
            cpuTicks = 0L,
            rssKb = system.sumOf { it.rssKb },
            threads = system.sumOf { it.threads },
            startTicks = 0L,
            uid = -1,
            oomAdj = 0,
            arch = "-",
            readBps = sumBps(system.map { it.readBps }),
            writeBps = sumBps(system.map { it.writeBps }),
            pkg = null,
            label = null,
            customLabel = null,
        )
        val open = SYSTEM_GROUP_PID in expanded
        val total = system.size + system.sumOf { svc[it.pid]?.size ?: 0 }
        out.add(TreeRow(header, 0, true, open, total))
        if (open) system.forEach { addProcess(it, 1) }
    }
    return out
}

/** Id baris yang punya anak di Pohon Aplikasi, untuk "Buka semua". */
fun appTreeParentIds(list: List<ProcessInfo>, services: List<ServiceInfo> = emptyList()): Set<Int> {
    val ids = HashSet<Int>()
    val withSvc = services.mapNotNull { it.pid }.toSet()
    list.filter { it.pkg != null && it.label != null }
        .groupBy { it.pkg!! }
        .values
        .forEach { g -> if (g.size > 1 || g.any { it.pid in withSvc }) ids.add(mainOf(g).pid) }
    list.filter { it.pid in withSvc }.forEach { ids.add(it.pid) }
    if (list.any { it.pkg == null || it.label == null }) ids.add(SYSTEM_GROUP_PID)
    return ids
}

/**
 * Yang dimatikan oleh "Kill Process Tree" di Pohon Aplikasi: bila [root] adalah proses utama
 * aplikasi, semua proses aplikasi itu (anak dulu); jika bukan, hanya proses itu sendiri.
 */
fun appSubtreePostOrder(root: ProcessInfo, all: List<ProcessInfo>): List<ProcessInfo> {
    val pkg = root.pkg ?: return listOf(root)
    val group = all.filter { it.pkg == pkg && it.label != null }
    if (group.isEmpty()) return listOf(root)
    val main = mainOf(group)
    if (main.pid != root.pid) return listOf(root)
    return group.filter { it.pid != main.pid }.sortedBy { it.pid } + main
}
