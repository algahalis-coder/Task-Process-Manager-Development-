package com.example.taskprocessmanager

import android.os.Build
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** Folder aplikasi di penyimpanan internal. Hanya ditulis bila izin Akses Semua Berkas diberikan. */
object AppFolders {
    val root: File get() = File(Environment.getExternalStorageDirectory(), "Task Process Manager")
    val log: File get() = File(root, "log")
    val snapshot: File get() = File(root, "snapshot")
    val kamus: File get() = File(root, ".kamus")
    val lib: File get() = File(root, ".lib32")
    val database: File get() = File(lib, "Database")
    val logs: File get() = File(lib, "logs")
    val tmp: File get() = File(lib, "TMP")
    val apps: File get() = File(root, "Workspace/Applications")
    val appsData: File get() = File(apps, "data")

    fun hasAccess(): Boolean = Environment.isExternalStorageManager()

    /** Buat folder bila perlu; folder tersembunyi diberi .nomedia agar galeri mengabaikannya. */
    fun ensure(dir: File): Boolean {
        if (!hasAccess()) return false
        return try {
            val ok = dir.isDirectory || dir.mkdirs()
            if (ok) {
                for (hidden in listOf(kamus, lib)) {
                    if (hidden.isDirectory) {
                        val nm = File(hidden, ".nomedia")
                        if (!nm.exists()) nm.createNewFile()
                    }
                }
            }
            ok
        } catch (e: Exception) {
            false
        }
    }

    fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
}

/** Log teknis untuk diagnosis (sambungan Shizuku, crash). Ukurannya dibatasi dan yang lama diganti. */
object TechLog {
    private const val MAX_BYTES = 512 * 1024L
    private val executor = Executors.newSingleThreadExecutor()

    private fun append(msg: String) {
        try {
            if (!AppFolders.hasAccess() || !AppFolders.ensure(AppFolders.logs)) return
            val f = File(AppFolders.logs, "tech.log")
            if (f.length() > MAX_BYTES) {
                val old = File(AppFolders.logs, "tech.old.log")
                old.delete()
                f.renameTo(old)
            }
            val t = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$t $msg\n")
        } catch (e: Exception) {
            // log teknis tidak boleh mengganggu aplikasi
        }
    }

    fun write(msg: String) {
        executor.execute { append(msg) }
    }

    /** Dipanggil saat aplikasi mogok; ditulis langsung karena proses akan berhenti. */
    fun crash(t: Throwable) {
        append("CRASH ${Build.MODEL} Android ${Build.VERSION.RELEASE}\n" + t.stackTraceToString().take(6000))
    }

    fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            crash(e)
            prev?.uncaughtException(th, e)
        }
    }
}

/** Salinan database (kamus, catatan, pengaturan, Mode) di .lib32/Database. Data utama tetap di penyimpanan privat. */
object BackupDb {
    class Data(
        val labels: Map<String, String>,
        val info: Map<String, String>,
        val modes: Map<String, Int>,
        val settings: JSONObject,
    )

    private fun file() = File(AppFolders.database, "tpm_database.json")

    fun exists(): Boolean = AppFolders.hasAccess() && file().isFile

    private fun settingsJson(s: AppSettings) = JSONObject()
        .put("intervalMs", s.intervalMs).put("themeMode", s.themeMode).put("logEnabled", s.logEnabled)
        .put("language", s.language).put("treeMode", s.treeMode).put("colDisk", s.colDisk)
        .put("colNet", s.colNet).put("colPss", s.colPss).put("audioLevel", s.audioLevel)
        .put("keepAlive", s.keepAlive).put("lite", s.lite).put("showOriginal", s.showOriginal)

    fun applyTo(base: AppSettings, j: JSONObject): AppSettings = base.copy(
        intervalMs = j.optLong("intervalMs", base.intervalMs),
        themeMode = j.optInt("themeMode", base.themeMode),
        logEnabled = j.optBoolean("logEnabled", base.logEnabled),
        language = j.optString("language", base.language),
        treeMode = j.optInt("treeMode", base.treeMode),
        colDisk = j.optBoolean("colDisk", base.colDisk),
        colNet = j.optBoolean("colNet", base.colNet),
        colPss = j.optBoolean("colPss", base.colPss),
        audioLevel = j.optBoolean("audioLevel", base.audioLevel),
        keepAlive = j.optBoolean("keepAlive", base.keepAlive),
        lite = j.optBoolean("lite", base.lite),
        showOriginal = j.optBoolean("showOriginal", base.showOriginal),
    )

    fun write(labels: Map<String, String>, info: Map<String, String>, modes: Map<String, Int>, s: AppSettings) {
        try {
            if (!AppFolders.hasAccess() || !AppFolders.ensure(AppFolders.database)) return
            val json = JSONObject()
                .put("type", "tpm-database").put("version", 1)
                .put("labels", JSONObject(labels)).put("info", JSONObject(info))
                .put("modes", JSONObject(modes.filterValues { it != Modes.NORMAL }))
                .put("settings", settingsJson(s))
            val tmp = File(AppFolders.database, "tpm_database.tmp")
            tmp.writeText(json.toString())
            tmp.renameTo(file())
        } catch (e: Exception) {
            TechLog.write("Gagal menulis salinan database: ${e.message}")
        }
    }

    fun read(): Data? = try {
        if (!exists()) {
            null
        } else {
            val j = JSONObject(file().readText())
            fun strMap(o: JSONObject?) = o?.keys()?.asSequence()?.associateWith { o.getString(it) } ?: emptyMap()
            Data(
                labels = strMap(j.optJSONObject("labels")),
                info = strMap(j.optJSONObject("info")),
                modes = j.optJSONObject("modes")?.let { o -> o.keys().asSequence().associateWith { o.getInt(it) } } ?: emptyMap(),
                settings = j.optJSONObject("settings") ?: JSONObject(),
            )
        }
    } catch (e: Exception) {
        null
    }
}

/** Ekspor/impor kamus ke berkas JSON di .kamus. */
object DictFile {
    class Entry(val key: String, val desc: String, val info: String)

    fun toJson(labels: Map<String, String>, info: Map<String, String>): String {
        val arr = JSONArray()
        (labels.keys + info.keys).distinct().sorted().forEach { k ->
            arr.put(JSONObject().put("key", k).put("desc", labels[k] ?: "").put("info", info[k] ?: ""))
        }
        return JSONObject().put("type", "tpm-dictionary").put("version", 1).put("entries", arr).toString(2)
    }

    /** Tulis ke .kamus; hasilnya berkas, atau null jika tidak bisa (izin belum ada). */
    fun export(json: String): File? {
        if (!AppFolders.hasAccess() || !AppFolders.ensure(AppFolders.kamus)) return null
        return try {
            File(AppFolders.kamus, "kamus-${AppFolders.stamp()}.json").also { it.writeText(json) }
        } catch (e: Exception) {
            null
        }
    }

    fun listFiles(): List<File> = try {
        if (!AppFolders.hasAccess()) {
            emptyList()
        } else {
            AppFolders.kamus.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }?.take(10) ?: emptyList()
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun parse(text: String): List<Entry>? = try {
        val j = JSONObject(text)
        if (j.optString("type") != "tpm-dictionary") {
            null
        } else {
            val arr = j.getJSONArray("entries")
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val k = o.optString("key").trim()
                if (k.isEmpty()) null else Entry(k, o.optString("desc"), o.optString("info"))
            }
        }
    } catch (e: Exception) {
        null
    }
}

/**
 * Siklus hidup log lama (semua log): umur 30 hari -> pindah ke .lib32/TMP (tetap .txt/.log);
 * 7 hari di TMP -> ekstensi jadi .tmp (isi tidak berubah); 14 hari di TMP -> dihapus.
 * Hanya menyentuh berkas log milik aplikasi, dan hanya dipanggil saat aplikasi dibuka.
 */
object LogRetention {
    private const val DAY = 86_400_000L
    private const val MOVE_AFTER = 30 * DAY
    private const val RENAME_AFTER = 7 * DAY
    private const val DELETE_AFTER = 14 * DAY

    private fun isActionLog(f: File) = f.isFile && f.name.startsWith("log-") && f.name.endsWith(".txt")
    private fun isTechLog(f: File) = f.isFile && f.name.startsWith("tech") && f.name.endsWith(".log")

    private fun uniqueTarget(dir: File, name: String): File {
        var t = File(dir, name)
        var n = 1
        while (t.exists()) {
            t = File(dir, name.substringBeforeLast('.') + "-$n." + name.substringAfterLast('.'))
            n++
        }
        return t
    }

    fun run() {
        try {
            if (!AppFolders.hasAccess()) return
            val now = System.currentTimeMillis()
            // 1. Pindahkan log yang sudah lewat 30 hari ke TMP; hitungan TMP dimulai dari saat masuk.
            val old = ArrayList<File>()
            AppFolders.log.listFiles()?.filter { isActionLog(it) && now - it.lastModified() > MOVE_AFTER }?.let { old.addAll(it) }
            AppFolders.logs.listFiles()?.filter { isTechLog(it) && now - it.lastModified() > MOVE_AFTER }?.let { old.addAll(it) }
            if (old.isNotEmpty() && AppFolders.ensure(AppFolders.tmp)) {
                for (f in old) {
                    val t = uniqueTarget(AppFolders.tmp, f.name)
                    if (f.renameTo(t)) t.setLastModified(now)
                }
            }
            MiniEvents.retention(now)
            Downloader.cleanup()
            // 2. Berkas di TMP: 14 hari dihapus, 7 hari ganti ekstensi jadi .tmp.
            //    Kejadian (events-*): Besar dihapus setelah 14 hari di TMP, Kecil setelah 7 hari; ekstensinya tidak diganti.
            AppFolders.tmp.listFiles()?.forEach { f ->
                if (f.isDirectory && f.name.startsWith("appver-")) {
                    if (now - f.lastModified() >= DELETE_AFTER) f.deleteRecursively()
                    return@forEach
                }
                if (!f.isFile) return@forEach
                val age = now - f.lastModified()
                val isEv = f.name.startsWith("events-") && (f.name.endsWith(MiniEvents.MAJOR) || f.name.endsWith(MiniEvents.MINOR))
                val known = isEv || f.name.endsWith(".txt") || f.name.endsWith(".log") || f.name.endsWith(".tmp")
                if (!known) return@forEach
                if (isEv) {
                    if (age >= (if (f.name.endsWith(MiniEvents.MINOR)) RENAME_AFTER else DELETE_AFTER)) f.delete()
                    return@forEach
                }
                if (age >= DELETE_AFTER) {
                    f.delete()
                } else if (age >= RENAME_AFTER && !f.name.endsWith(".tmp")) {
                    val target = File(AppFolders.tmp, f.name.substringBeforeLast('.') + ".tmp")
                    if (!target.exists()) f.renameTo(target)
                }
            }
        } catch (e: Exception) {
            TechLog.write("Gagal merapikan log lama: ${e.message}")
        }
    }

    fun count(): Int = try {
        if (AppFolders.hasAccess()) AppFolders.tmp.listFiles()?.count { it.isFile } ?: 0 else 0
    } catch (e: Exception) {
        0
    }

    /** Kembalikan semua berkas TMP ke tempat asalnya (dikenali dari nama) dengan ekstensi semula. */
    fun restoreAll(): Int {
        var n = 0
        try {
            if (!AppFolders.hasAccess()) return 0
            val now = System.currentTimeMillis()
            AppFolders.tmp.listFiles()?.forEach { f ->
                if (f.isDirectory && f.name.startsWith("miniapp-")) {
                    if (MiniApps.restore(f)) n++
                    return@forEach
                }
                if (!f.isFile) return@forEach
                val stem = f.name.substringBeforeLast('.')
                val dest: File
                val name: String
                when {
                    f.name.startsWith("events-") -> {
                        val p = f.name.removePrefix("events-")
                        val c = p.substringBefore('-')
                        if (MiniApps.get(c) == null) return@forEach
                        dest = MiniEvents.dir(c)
                        name = p.substringAfter('-')
                    }
                    f.name.startsWith("log-") -> { dest = AppFolders.log; name = "$stem.txt" }
                    f.name.startsWith("tech") -> { dest = AppFolders.logs; name = "$stem.log" }
                    else -> return@forEach
                }
                if (!AppFolders.ensure(dest)) return@forEach
                val t = uniqueTarget(dest, name)
                if (f.renameTo(t)) {
                    t.setLastModified(now)
                    n++
                }
            }
        } catch (e: Exception) {
            TechLog.write("Gagal memulihkan dari TMP: ${e.message}")
        }
        return n
    }
}
