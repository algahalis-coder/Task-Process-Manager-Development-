package com.example.taskprocessmanager

/** Satu baris pohon yang terlihat di layar. */
data class TreeRow(
    val p: ProcessInfo,
    val depth: Int,
    val hasChildren: Boolean,
    val expanded: Boolean,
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

    fun walk(p: ProcessInfo, depth: Int) {
        if (!visited.add(p.pid)) return
        val children = kids[p.pid].orEmpty().filter { it.pid != p.pid }
        val open = p.pid in expanded
        out.add(TreeRow(p, depth, children.isNotEmpty(), open))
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

/**
 * Pohon Aplikasi: tiap aplikasi satu baris di atas, proses :sub-nya di bawahnya,
 * semua proses sistem dikumpulkan di kelompok "Sistem" paling bawah.
 */
fun buildAppTreeRows(list: List<ProcessInfo>, expanded: Set<Int>, systemLabel: String): List<TreeRow> {
    val apps = list.filter { it.pkg != null && it.label != null }.groupBy { it.pkg!! }
    val system = list.filter { it.pkg == null || it.label == null }.sortedBy { it.pid }

    val out = ArrayList<TreeRow>(list.size + 1)

    apps.values
        .map { group -> mainOf(group) to group }
        .sortedBy { (main, _) -> main.displayName.lowercase() }
        .forEach { (main, group) ->
            val others = group.filter { it.pid != main.pid }.sortedBy { it.pid }
            val open = main.pid in expanded
            out.add(TreeRow(withGroupIo(main, group), 0, others.isNotEmpty(), open))
            if (open) others.forEach { out.add(TreeRow(it, 1, false, false)) }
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
        out.add(TreeRow(header, 0, true, open))
        if (open) system.forEach { out.add(TreeRow(it, 1, false, false)) }
    }
    return out
}

/** Id baris yang punya anak di Pohon Aplikasi, untuk "Buka semua". */
fun appTreeParentIds(list: List<ProcessInfo>): Set<Int> {
    val ids = HashSet<Int>()
    list.filter { it.pkg != null && it.label != null }
        .groupBy { it.pkg!! }
        .values
        .forEach { g -> if (g.size > 1) ids.add(mainOf(g).pid) }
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
