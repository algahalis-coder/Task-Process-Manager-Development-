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
