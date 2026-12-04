package com.example.taskprocessmanager

/** Mengurai keluaran `dumpsys netstats` menjadi total byte per UID (tag 0, semua set dan jaringan). */
object NetStatsParser {
    private val UID_REGEX = Regex("\\buid=(\\d+)\\s+set=\\S+\\s+tag=(0x[0-9a-fA-F]+)")
    private val RB_REGEX = Regex("\\brb=(\\d+)")
    private val TB_REGEX = Regex("\\btb=(\\d+)")

    /** Satu baris per UID: "uid \t rx \t tx". */
    fun parse(text: String): String {
        val rx = HashMap<Int, Long>()
        val tx = HashMap<Int, Long>()
        var cur = -1
        for (line in text.lineSequence()) {
            if (line.contains("ident=")) {
                val m = UID_REGEX.find(line)
                cur = if (m != null && m.groupValues[2].removePrefix("0x").toLongOrNull(16) == 0L) {
                    m.groupValues[1].toIntOrNull() ?: -1
                } else {
                    -1
                }
                continue
            }
            if (line.contains("stats:")) {
                cur = -1
                continue
            }
            if (cur >= 0 && line.contains("st=")) {
                val r = RB_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()
                val t = TB_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()
                if (r != null) rx[cur] = (rx[cur] ?: 0L) + r
                if (t != null) tx[cur] = (tx[cur] ?: 0L) + t
            }
        }
        val sb = StringBuilder()
        for (uid in rx.keys + tx.keys) {
            sb.append(uid).append('\t').append(rx[uid] ?: 0L).append('\t').append(tx[uid] ?: 0L).append('\n')
        }
        return sb.toString()
    }
}
