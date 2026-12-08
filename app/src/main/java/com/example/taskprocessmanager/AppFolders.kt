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
    val snapshot: File get() = File(root, "snapshot")
    val kamus: File get() = File(root, ".kamus")
    val lib: File get() = File(root, ".lib32")
    val database: File get() = File(lib, "Database")
    val logs: File get() = File(lib, "logs")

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
