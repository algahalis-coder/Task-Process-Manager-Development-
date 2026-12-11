package com.example.taskprocessmanager

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Kejadian Mini Aplikasi, disimpan terenkripsi (kunci sama dengan .piv) di data/<Kode>/Resource/Events/.
 *  .evnts = Kejadian Besar (30 hari, lalu ke TMP), .evnt = Kejadian Kecil (7 hari, lalu ke TMP).
 * Satu berkas per hari; tiap baris dienkripsi sendiri. Hanya aplikasi yang menulis dan membaca;
 * halaman HTML tidak bisa membaca atau memalsukannya.
 */
object MiniEvents {
    const val MAJOR = ".evnts"
    const val MINOR = ".evnt"
    private const val DAY = 86_400_000L
    const val MAJOR_MOVE_AFTER = 30 * DAY
    const val MINOR_MOVE_AFTER = 7 * DAY
    private val executor = Executors.newSingleThreadExecutor()

    fun dir(code: String) = File(MiniApps.resourceDir(code), "Events")

    fun major(code: String, msg: String) = add(code, MAJOR, msg)
    fun minor(code: String, msg: String) = add(code, MINOR, msg)

    private fun add(code: String, ext: String, msg: String) {
        if (code.isEmpty()) return
        val now = Date()
        executor.execute {
            try {
                if (!AppFolders.hasAccess()) return@execute
                val d = dir(code)
                if (!AppFolders.ensure(d)) return@execute
                val name = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now) + ext
                val f = File(d, name)
                if (f.length() > (if (ext == MAJOR) 1_000_000 else 300_000)) return@execute
                val t = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(now)
                val line = PermStore.sealB64(name, "$t|" + msg.take(500).replace('\n', ' ')) ?: return@execute
                f.appendText(line + "\n")
            } catch (e: Exception) {
                // pencatatan kejadian tidak boleh mengganggu aplikasi
            }
        }
    }

    class Ev(val day: String, val time: String, val major: Boolean, val msg: String)

    /** Baca semua kejadian (terdekripsi), terbaru dulu, maksimal 800. Baris rusak dilewati. */
    fun read(code: String): List<Ev> {
        val out = ArrayList<Ev>()
        try {
            dir(code).listFiles()?.filter { it.isFile && (it.name.endsWith(MAJOR) || it.name.endsWith(MINOR)) }?.forEach { f ->
                val major = f.name.endsWith(MAJOR)
                val day = f.name.substringBefore('.')
                f.readLines().forEach { line ->
                    val plain = PermStore.openB64(f.name, line) ?: return@forEach
                    out.add(Ev(day, plain.substringBefore('|'), major, plain.substringAfter('|')))
                }
            }
        } catch (e: Exception) {
            // kosong
        }
        return out.sortedWith(compareByDescending<Ev> { it.day }.thenByDescending { it.time }).take(800)
    }

    /** Pindahkan kejadian lama ke TMP: Besar > 30 hari, Kecil > 7 hari. Nama di TMP: events-<Kode>-<tanggal>.ext */
    fun retention(now: Long) {
        try {
            val codes = AppFolders.appsData.listFiles()?.filter { it.isDirectory } ?: return
            for (c in codes) {
                val files = File(File(c, "Resource"), "Events").listFiles()?.filter { it.isFile } ?: continue
                for (f in files) {
                    val limit = when {
                        f.name.endsWith(MAJOR) -> MAJOR_MOVE_AFTER
                        f.name.endsWith(MINOR) -> MINOR_MOVE_AFTER
                        else -> continue
                    }
                    if (now - f.lastModified() <= limit) continue
                    if (!AppFolders.ensure(AppFolders.tmp)) return
                    var t = File(AppFolders.tmp, "events-${c.name}-${f.name}")
                    var n = 1
                    while (t.exists()) { t = File(AppFolders.tmp, "events-${c.name}-${f.name.substringBefore('.')}-$n${f.name.substring(f.name.indexOf('.'))}"); n++ }
                    if (f.renameTo(t)) t.setLastModified(now)
                }
            }
        } catch (e: Exception) {
            TechLog.write("Gagal merapikan kejadian lama: ${e.message}")
        }
    }
}
