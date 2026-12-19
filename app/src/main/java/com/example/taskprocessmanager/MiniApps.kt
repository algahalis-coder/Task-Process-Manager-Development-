package com.example.taskprocessmanager

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.File
import java.security.SecureRandom
import org.json.JSONObject

/** Satu aplikasi mini: HTML yang dijalankan sebagai aplikasi terpisah. */
data class MiniApp(val code: String, val name: String, val created: Long)

/** Hasil memperbarui Mini Aplikasi. */
sealed class MiniUpdate {
    object Ok : MiniUpdate()
    object Same : MiniUpdate()
    data class Other(val name: String) : MiniUpdate()
    object NoAccess : MiniUpdate()
    object Failed : MiniUpdate()
}

sealed class MiniResult {
    data class Created(val app: MiniApp) : MiniResult()
    object NoAccess : MiniResult()
    object TooMany : MiniResult()
    object Failed : MiniResult()
}

/**
 * Pengurus Aplikasi Mini (Virtual Task). HTML disalin ke Workspace/Applications/<Kode>.html,
 * data pentingnya di Workspace/Applications/data/<Kode>/. Aplikasi mini tidak diberi akses Shizuku/ADB.
 */
object MiniApps {
    const val MAX_RUNNING = 3
    private const val MAX_HTML = 10L * 1024 * 1024
    private const val MIRROR_CAP = 5L * 1024 * 1024
    private const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    const val SCHEME = "tpmmini"

    private const val MAX_PACK = 20L * 1024 * 1024
    private const val MAX_PACK_FILES = 300
    private fun legacyHtml(code: String) = File(AppFolders.apps, "$code.html")
    fun dataDir(code: String) = File(AppFolders.appsData, code)
    fun appDir(code: String) = File(dataDir(code), "App")
    private fun htmlFile(code: String) = File(appDir(code), "app.html")
    fun packFile(code: String) = File(appDir(code), "app.packhtml")

    /** Aplikasi dari build lama (Applications/<Kode>.html) dipindah ke data/<Kode>/App/. */
    private fun migrate(code: String) {
        try {
            val old = legacyHtml(code)
            if (old.isFile && !htmlFile(code).exists() && dataDir(code).isDirectory) {
                appDir(code).mkdirs()
                old.renameTo(htmlFile(code))
            }
        } catch (e: Exception) {
            // dicoba lagi lain waktu
        }
    }
    private fun mirrorDir(code: String) = File(File(AppFolders.database, "miniapps"), code)

    private fun newCode(): String {
        val rnd = SecureRandom()
        while (true) {
            val c = (1..6).map { ALPHABET[rnd.nextInt(ALPHABET.length)] }.joinToString("")
            if (!dataDir(c).exists() && !legacyHtml(c).exists() && !File(AppFolders.tmp, "miniapp-$c").exists()) return c
        }
    }

    fun readHtml(code: String): String? = try {
        migrate(code)
        val f = htmlFile(code)
        if (f.isFile && f.length() <= MAX_HTML) f.readText(Charsets.UTF_8) else null
    } catch (e: Exception) {
        null
    }

    /** Nama: yang diketik pengguna > NameApp.web.cfg di paket > nama tersimpan (judul HTML / nama file). */
    fun get(code: String): MiniApp? = try {
        val j = JSONObject(File(dataDir(code), "info.json").readText())
        val stored = j.optString("name", code)
        val name = if (j.optBoolean("renamed", false)) stored else (cfgName(code) ?: stored)
        MiniApp(code, name, j.optLong("created"))
    } catch (e: Exception) {
        null
    }

    private const val CFG_ENTRY = "Config/NameApp.web.cfg"

    private fun parseCfgName(text: String): String? =
        text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("name=") }
            ?.removePrefix("name=")?.trim()?.take(40)?.ifEmpty { null }

    private fun cfgName(code: String): String? {
        return try {
            if (!packFile(code).isFile) return null
            java.util.zip.ZipFile(packFile(code)).use { z ->
                val e = z.getEntry(CFG_ENTRY) ?: return null
                if (e.size > 4096) return null
                parseCfgName(String(z.getInputStream(e).use { it.readBytes() }))
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun htmlTitle(html: String): String? =
        Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)
            ?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()?.take(40)?.ifEmpty { null }

    fun list(): List<MiniApp> = try {
        if (!AppFolders.hasAccess()) emptyList()
        else AppFolders.also { it.ensure(PermStore.dir) }.appsData.listFiles()?.filter { it.isDirectory }
            ?.mapNotNull { migrate(it.name); get(it.name) }?.sortedBy { it.created } ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeInfo(app: MiniApp, renamed: Boolean = false) {
        val f = File(dataDir(app.code), "info.json")
        val j = try { JSONObject(f.readText()) } catch (e: Exception) { JSONObject() }
        j.put("code", app.code).put("name", app.name).put("created", app.created).put("renamed", renamed)
        f.writeText(j.toString())
    }

    /** Boleh jalan di latar belakang (musik tetap bunyi saat jendela ditinggalkan). Default mati. */
    fun isBackground(code: String): Boolean = try {
        JSONObject(File(dataDir(code), "info.json").readText()).optBoolean("bg", false)
    } catch (e: Exception) {
        false
    }

    private fun infoJson(code: String): JSONObject =
        try { JSONObject(File(dataDir(code), "info.json").readText()) } catch (e: Exception) { JSONObject() }

    fun prefBool(code: String, key: String, def: Boolean): Boolean = infoJson(code).optBoolean(key, def)
    fun prefStr(code: String, key: String, def: String): String = infoJson(code).optString(key, def)

    fun setPrefBool(code: String, key: String, v: Boolean) {
        try {
            File(dataDir(code), "info.json").writeText(infoJson(code).put(key, v).toString())
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun setPrefStr(code: String, key: String, v: String) {
        try {
            File(dataDir(code), "info.json").writeText(infoJson(code).put(key, v).toString())
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun setBackground(code: String, on: Boolean) {
        try {
            val f = File(dataDir(code), "info.json")
            f.writeText(JSONObject(f.readText()).put("bg", on).toString())
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun create(ctx: Context, src: File): MiniResult {
        if (!AppFolders.hasAccess()) return MiniResult.NoAccess
        if (runningCount(ctx) >= MAX_RUNNING) return MiniResult.TooMany
        var code = ""
        return try {
            if (!src.isFile || src.length() > MAX_PACK) return MiniResult.Failed
            if (!AppFolders.ensure(AppFolders.apps) || !AppFolders.ensure(AppFolders.appsData)) return MiniResult.Failed
            code = newCode()
            if (!AppFolders.ensure(appDir(code))) return MiniResult.Failed
            AppFolders.ensure(PermStore.dir)
            ensureResourceDirs(code)
            val fileName = src.nameWithoutExtension.trim().take(40).ifEmpty { code }
            if (src.extension.equals("packhtml", true)) importPack(code, src) else buildPack(code, src, fileName)
            if (!htmlFile(code).isFile) throw IllegalStateException("HTML kosong")
            val name = cfgName(code) ?: fileName
            val app = MiniApp(code, name, System.currentTimeMillis())
            writeInfo(app)
            setPrefStr(code, "aid", newAid())
            PermStore.ensureFiles(code)
            TechLog.write("Aplikasi mini dibuat: $code ($name)")
            MiniResult.Created(app)
        } catch (e: Exception) {
            TechLog.write("Gagal membuat aplikasi mini: ${e.message}")
            if (code.isNotEmpty()) dataDir(code).deleteRecursively()
            MiniResult.Failed
        }
    }

    // ---- Pembaruan dan riwayat versi: data/<Kode>/App/Versions/<tanggal_jam>/ (isinya app.html dan app.packhtml lama) ----

    private const val KEEP_VERSIONS = 3
    fun versionsDir(code: String) = File(appDir(code), "Versions")

    /** Versi lama, terbaru dulu (nama folder = tanggal_jam). */
    fun versions(code: String): List<String> = try {
        versionsDir(code).listFiles()?.filter { it.isDirectory }?.map { it.name }?.sortedDescending() ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    private fun newStamp(code: String): String {
        val base = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", java.util.Locale.US).format(java.util.Date())
        var s = base
        var n = 2
        while (File(versionsDir(code), s).exists()) { s = "$base-$n"; n++ }
        return s
    }

    /** Salin berkas aktif ke Versions/<stamp>; null bila gagal. */
    private fun snapshotCurrent(code: String): File? = try {
        val d = File(versionsDir(code), newStamp(code))
        if (!AppFolders.ensure(d)) null
        else {
            listOf(htmlFile(code), packFile(code)).forEach { if (it.isFile) it.copyTo(File(d, it.name), overwrite = true) }
            d
        }
    } catch (e: Exception) {
        null
    }

    private fun restoreFrom(code: String, from: File) {
        for (n in listOf("app.html", "app.packhtml")) {
            val s = File(from, n)
            val t = File(appDir(code), n)
            if (s.isFile) s.copyTo(t, overwrite = true) else t.delete()
        }
    }

    /** Versi lebih dari batas dipindah ke TMP (appver-<Kode>-<stamp>), lalu dibersihkan LogRetention setelah 14 hari. */
    private fun pruneVersions(code: String) {
        try {
            val all = versions(code)
            if (all.size <= KEEP_VERSIONS) return
            if (!AppFolders.ensure(AppFolders.tmp)) return
            for (old in all.drop(KEEP_VERSIONS)) {
                val src = File(versionsDir(code), old)
                var dest = File(AppFolders.tmp, "appver-$code-$old")
                var n = 2
                while (dest.exists()) { dest = File(AppFolders.tmp, "appver-$code-$old-$n"); n++ }
                if (src.renameTo(dest)) dest.setLastModified(System.currentTimeMillis())
            }
        } catch (e: Exception) {
            TechLog.write("Gagal merapikan versi lama: ${e.message}")
        }
    }

    private fun sha(f: File): String? = try {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(8192); while (true) { val r = i.read(b); if (r <= 0) break; md.update(b, 0, r) } }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null
    }

    private fun closeRunning(ctx: Context, code: String) {
        try {
            runningTasks(ctx).filter { it.taskInfo.baseIntent?.data?.host.equals(code, ignoreCase = true) }
                .forEach { it.finishAndRemoveTask() }
        } catch (e: Exception) {
            // abaikan
        }
    }

    /**
     * Ganti isi Mini Aplikasi [code] dengan [src] (.html atau .packhtml). Kode, alamat, data, izin, dan koneksi tetap.
     * Versi lama disimpan di App/Versions; bila gagal, versi lama otomatis dikembalikan.
     */
    fun update(ctx: Context, code: String, src: File, force: Boolean = false): MiniUpdate {
        if (!AppFolders.hasAccess()) return MiniUpdate.NoAccess
        return try {
            if (get(code) == null || !src.isFile || src.length() > MAX_PACK) return MiniUpdate.Failed
            val isPack = src.extension.equals("packhtml", true)
            val newHash = sha(src) ?: return MiniUpdate.Failed
            val cur = if (isPack) packFile(code) else htmlFile(code)
            if (cur.isFile && sha(cur) == newHash) return MiniUpdate.Same
            if (!force) {
                for (o in list()) {
                    if (o.code == code) continue
                    val f = if (isPack) packFile(o.code) else htmlFile(o.code)
                    if (f.isFile && sha(f) == newHash) return MiniUpdate.Other(o.name)
                }
            }
            closeRunning(ctx, code)
            val oldSize = htmlFile(code).length()
            val snap = snapshotCurrent(code) ?: return MiniUpdate.Failed
            try {
                val fileName = src.nameWithoutExtension.trim().take(40).ifEmpty { code }
                if (isPack) importPack(code, src) else buildPack(code, src, fileName)
                if (!htmlFile(code).isFile) throw IllegalStateException("HTML kosong")
            } catch (e: Exception) {
                restoreFrom(code, snap)
                snap.deleteRecursively()
                TechLog.write("Pembaruan $code gagal, versi lama dikembalikan: ${e.message}")
                MiniEvents.major(code, "Pembaruan gagal, versi lama dikembalikan: ${e.message}")
                return MiniUpdate.Failed
            }
            pruneVersions(code)
            requestWebCacheClear(ctx)
            MiniEvents.major(code, "Diperbarui dari ${src.name}: ${oldSize} -> ${htmlFile(code).length()} byte; versi lama: ${snap.name}")
            TechLog.write("Aplikasi mini $code diperbarui (versi lama ${snap.name})")
            MiniUpdate.Ok
        } catch (e: Exception) {
            TechLog.write("Gagal memperbarui aplikasi mini: ${e.message}")
            MiniUpdate.Failed
        }
    }

    /** Kembali ke versi [stamp]; versi yang sedang aktif disimpan dulu sebagai versi lama (jadi bisa dibatalkan). */
    fun rollback(ctx: Context, code: String, stamp: String): Boolean {
        return try {
            if (!AppFolders.hasAccess() || stamp.contains('/') || stamp.contains("..")) return false
            val target = File(versionsDir(code), stamp)
            if (!target.isDirectory || !File(target, "app.html").isFile) return false
            closeRunning(ctx, code)
            val snap = snapshotCurrent(code) ?: return false
            try {
                restoreFrom(code, target)
            } catch (e: Exception) {
                restoreFrom(code, snap)
                snap.deleteRecursively()
                return false
            }
            target.deleteRecursively()
            pruneVersions(code)
            requestWebCacheClear(ctx)
            MiniEvents.major(code, "Kembali ke versi $stamp; versi sebelumnya disimpan: ${snap.name}")
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---- Paket HTML (.packhtml): zip berisi HTML dan file yang dipanggilnya ----

    private val refAttr = Regex("""\b(?:src|href|poster|data-src)\s*=\s*["']([^"'#?]+)""", RegexOption.IGNORE_CASE)
    private val cssRef = Regex("""url\(\s*["']?([^"')#?]+)|@import\s+["']([^"'#?]+)""", RegexOption.IGNORE_CASE)
    // Nama berkas yang tampak seperti path (juga yang dipanggil lewat JS: fetch, import, new Audio, dll.)
    private val tokenRef = Regex(
        """[\w\-./%]+\.(?:js|mjs|css|json|xml|ya?ml|toml|ini|csv|txt|html?|png|jpe?g|gif|webp|svg|ico|avif|bmp|mp3|wav|ogg|m4a|aac|flac|mp4|webm|mov|woff2?|ttf|otf|eot|pdf|wasm)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val configExt = setOf("json", "xml", "yaml", "yml", "toml", "ini", "csv", "txt")
    private val textExt = setOf("html", "htm", "css", "js", "mjs")
    private const val MAX_SCAN = 3L * 1024 * 1024

    private fun localRef(base: File, root: File, ref: String): File? {
        val r = ref.trim()
        if (r.isEmpty() || r.startsWith("data:") || r.startsWith("blob:") || r.startsWith("javascript:") ||
            r.startsWith("mailto:") || r.contains("://") || r.startsWith("//")
        ) return null
        return try {
            val f = (if (r.startsWith("/")) File(root, r.trimStart('/')) else File(base, r)).canonicalFile
            val rc = root.canonicalPath
            if (f.isFile && (f.path == rc || f.path.startsWith(rc + File.separator))) f else null
        } catch (e: Exception) {
            null
        }
    }

    /** Lokasi di dalam paket: HTML di akar, Script/, Style/, Config/, Asset/ (subfolder asli dipertahankan). */
    private fun packPath(rel: String): String {
        return when (rel.substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> rel
            "js", "mjs" -> "Script/$rel"
            "css" -> "Style/$rel"
            in configExt -> "Config/$rel"
            else -> "Asset/$rel"
        }
    }

    private fun buildPack(code: String, src: File, fileName: String) {
        val root = src.canonicalFile.parentFile ?: throw IllegalStateException("tanpa folder")
        val main = src.canonicalFile
        val found = LinkedHashSet<File>()
        val queue = ArrayDeque<File>()
        queue.add(main)
        var total = 0L
        while (queue.isNotEmpty() && found.size < MAX_PACK_FILES) {
            val f = queue.removeFirst()
            if (!found.add(f)) continue
            total += f.length()
            if (total > MAX_PACK) throw IllegalStateException("paket terlalu besar")
            if (f.extension.lowercase() in textExt && f.length() <= MAX_SCAN) {
                val text = f.readText(Charsets.UTF_8)
                val refs = ArrayList<String>()
                cssRef.findAll(text).forEach { refs.add(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
                refAttr.findAll(text).forEach { refs.add(it.groupValues[1]) }
                tokenRef.findAll(text).forEach { refs.add(it.value) }
                for (r in refs) {
                    // relatif terhadap berkas itu, lalu terhadap halaman utama (cara JS memanggil)
                    val hit = localRef(f.parentFile ?: root, root, r) ?: localRef(root, root, r)
                    if (hit != null && hit !in found) queue.add(hit)
                }
            }
        }
        val rootPath = root.canonicalPath
        fun rel(f: File) = f.path.removePrefix(rootPath).trimStart(File.separatorChar).replace(File.separatorChar, '/')
        val mainRel = rel(main)
        val map = JSONObject()
        java.util.zip.ZipOutputStream(packFile(code).outputStream().buffered()).use { z ->
            z.setComment(mainRel)
            for (f in found) {
                val r = rel(f)
                val target = packPath(r)
                if (target != r) map.put(r, target)
                z.putNextEntry(java.util.zip.ZipEntry(target))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            val title = try { htmlTitle(main.readText(Charsets.UTF_8)) } catch (e: Exception) { null }
            z.putNextEntry(java.util.zip.ZipEntry(CFG_ENTRY))
            z.write("name=${title ?: fileName}\n".toByteArray())
            z.closeEntry()
            z.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
            z.write(JSONObject().put("entry", mainRel).put("map", map).toString().toByteArray())
            z.closeEntry()
        }
        main.copyTo(htmlFile(code), overwrite = true)
    }

    private fun importPack(code: String, src: File) {
        src.copyTo(packFile(code), overwrite = true)
        java.util.zip.ZipFile(packFile(code)).use { z ->
            val names = z.entries().asSequence().map { it.name }.toList()
            if (names.any { it.contains("..") || it.startsWith("/") }) throw IllegalStateException("paket tidak sah")
            val manifest = readManifest(z)
            val entry = manifest?.let { (m, map) -> map[m] ?: m }?.takeIf { z.getEntry(it) != null }
                ?: z.comment?.takeIf { z.getEntry(it) != null }
                ?: names.firstOrNull { !it.contains('/') && (it.endsWith(".html", true) || it.endsWith(".htm", true)) }
                ?: names.firstOrNull { it.endsWith(".html", true) || it.endsWith(".htm", true) }
                ?: throw IllegalStateException("tanpa HTML")
            val e = z.getEntry(entry)
            if (e.size > MAX_PACK) throw IllegalStateException("HTML terlalu besar")
            z.getInputStream(e).use { i -> htmlFile(code).outputStream().use { o -> i.copyTo(o) } }
        }
    }

    /** (nama HTML utama, peta lokasi asli -> lokasi di paket) dari manifest.json; null untuk paket lama. */
    private fun readManifest(z: java.util.zip.ZipFile): Pair<String, Map<String, String>>? {
        return try {
            val e = z.getEntry("manifest.json") ?: return null
            val j = JSONObject(String(z.getInputStream(e).use { it.readBytes() }))
            val m = HashMap<String, String>()
            val mj = j.optJSONObject("map")
            mj?.keys()?.forEach { k -> m[k] = mj.getString(k) }
            j.optString("entry") to m
        } catch (e: Exception) {
            null
        }
    }

    private val manifestCache = HashMap<String, Pair<Long, Map<String, String>>>()

    private fun manifestMap(code: String, z: java.util.zip.ZipFile): Map<String, String> {
        val stamp = packFile(code).lastModified()
        synchronized(manifestCache) {
            manifestCache[code]?.let { if (it.first == stamp) return it.second }
            val m = readManifest(z)?.second ?: emptyMap()
            manifestCache[code] = stamp to m
            return m
        }
    }

    /** Baca satu file dari paket (untuk disajikan ke WebView). Path tidak sah ditolak. */
    fun packEntry(code: String, path: String): Pair<ByteArray, String>? {
        return try {
            val p = path.trimStart('/')
            if (p.isEmpty() || p.contains("..") || !packFile(code).isFile) return null
            java.util.zip.ZipFile(packFile(code)).use { z ->
                val dest = manifestMap(code, z)[p] ?: p
                val e = z.getEntry(dest) ?: return null
                if (e.isDirectory || e.size > MAX_PACK) return null
                val bytes = z.getInputStream(e).use { it.readBytes() }
                val ext = p.substringAfterLast('.', "").lowercase()
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    ?: if (ext == "js" || ext == "mjs") "text/javascript" else "application/octet-stream"
                bytes to mime
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---- Resource: cache sumber daya dari internet (Asset/Style/Script), terpisah dari App/ ----

    fun resourceDir(code: String) = File(dataDir(code), "Resource")

    /** KodeUnik alamat lokal (10 karakter acak, tetap seumur aplikasi); dibuat saat pertama dibutuhkan. */
    @Synchronized
    fun addr(code: String): String {
        val cur = prefStr(code, "addr", "")
        if (cur.matches(Regex("[a-z0-9]{10}"))) return cur
        val r = java.security.SecureRandom()
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val n = (1..10).map { chars[r.nextInt(chars.length)] }.joinToString("")
        setPrefStr(code, "addr", n)
        return n
    }

    /** Angka acak 10 digit alamat lokal baru (https://<kode>.taskpro.localhost/<angka>/); hanya untuk aplikasi baru, null = aplikasi lama (alamat /legacy/). */
    fun aid(code: String): String? = prefStr(code, "aid", "").takeIf { it.matches(Regex("[0-9]{10}")) }

    private fun newAid(): String {
        val r = java.security.SecureRandom()
        return (1..10).map { r.nextInt(10) }.joinToString("").let { if (it[0] == '0') "1" + it.substring(1) else it }
    }

    /** Cache HTTP WebView ada di proses :mini; TPM menitipkan penanda, dihapus saat Mini Aplikasi dibuka. */
    fun requestWebCacheClear(ctx: Context) {
        try { File(ctx.filesDir, "webcache.flag").writeText("1") } catch (e: Exception) { /* abaikan */ }
    }

    fun takeWebCacheFlag(ctx: Context): Boolean {
        val f = File(ctx.filesDir, "webcache.flag")
        return if (f.exists()) { f.delete(); true } else false
    }

    fun ensureResourceDirs(code: String) {
        for (d in listOf("Asset", "Style", "Script", "Events")) AppFolders.ensure(File(resourceDir(code), d))
    }

    /** Ukuran cache saja (Asset, Style, Script); folder Events tidak dihitung dan tidak ikut terhapus. */
    fun cacheSize(code: String): Long = try {
        listOf("Asset", "Style", "Script").sumOf { d ->
            File(resourceDir(code), d).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    } catch (e: Exception) {
        0L
    }

    fun clearCache(code: String) {
        try {
            for (d in listOf("Asset", "Style", "Script")) {
                File(resourceDir(code), d).listFiles()?.forEach { it.delete() }
            }
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun rename(code: String, name: String): Boolean {
        return try {
            val app = get(code)
            val n = name.trim().take(40)
            if (app == null || n.isEmpty()) {
                false
            } else {
                writeInfo(app.copy(name = n), true)
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /** Hapus = pindahkan data (termasuk App/) dan berkas izinnya ke .lib32/TMP/miniapp-<Kode>/ supaya bisa dipulihkan. */
    fun delete(code: String): Boolean {
        return try {
            val dest = File(AppFolders.tmp, "miniapp-$code")
            if (!AppFolders.ensure(AppFolders.tmp) || dest.exists()) {
                false
            } else {
                dest.mkdirs()
                legacyHtml(code).takeIf { it.exists() }?.renameTo(File(dest, "app.html"))
                dataDir(code).renameTo(File(dest, "data"))
                val perms = PermStore.files(code) + Apc.files(code)
                if (perms.isNotEmpty()) {
                    File(dest, "permission").mkdirs()
                    perms.forEach { it.renameTo(File(dest, "permission/${it.name}")) }
                }
                mirrorDir(code).deleteRecursively()
                true
            }
        } catch (e: Exception) {
            TechLog.write("Gagal menghapus aplikasi mini: ${e.message}")
            false
        }
    }

    fun restore(dir: File): Boolean {
        return try {
            val code = dir.name.removePrefix("miniapp-")
            if (!AppFolders.ensure(AppFolders.apps) || !AppFolders.ensure(AppFolders.appsData)) {
                false
            } else if (dataDir(code).exists() || legacyHtml(code).exists()) {
                false
            } else {
                File(dir, "app.html").takeIf { it.exists() }?.renameTo(legacyHtml(code))
                File(dir, "data").takeIf { it.exists() }?.renameTo(dataDir(code))
                File(dir, "permission").listFiles()?.forEach {
                    if (AppFolders.ensure(PermStore.dir)) it.renameTo(File(PermStore.dir, it.name))
                }
                dir.deleteRecursively()
                migrate(code)
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /** Salin data penting ke .lib32/Database/miniapps bila ukurannya wajar (maks 5 MB). */
    fun mirror(code: String) {
        try {
            val src = dataDir(code)
            if (!src.isDirectory) return
            val appPath = appDir(code).path
            val files = src.walkTopDown().filter { it.isFile && !it.path.startsWith(appPath) && !it.path.startsWith(resourceDir(code).path) }.toList()
            if (files.sumOf { it.length() } > MIRROR_CAP) return
            val dst = mirrorDir(code)
            if (!AppFolders.ensure(dst)) return
            dst.deleteRecursively()
            for (f in files) {
                val t = File(dst, f.relativeTo(src).path)
                t.parentFile?.mkdirs()
                f.copyTo(t, overwrite = true)
            }
        } catch (e: Exception) {
            TechLog.write("Gagal menyalin data aplikasi mini: ${e.message}")
        }
    }

    /** Dipanggil saat aplikasi dibuka: buat folder .permission dan berkas .piv semua aplikasi mini. */
    fun ensurePermissions() {
        try {
            if (!AppFolders.hasAccess()) return
            AppFolders.ensure(PermStore.dir)
            AppFolders.appsData.listFiles()?.filter { it.isDirectory && get(it.name) != null }
                ?.forEach { PermStore.ensureFiles(it.name); Apc.ensure(it.name); ensureResourceDirs(it.name) }
        } catch (e: Exception) {
            TechLog.write("Gagal menyiapkan berkas izin: ${e.message}")
        }
    }

    private fun runningTasks(ctx: Context): List<ActivityManager.AppTask> = try {
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).appTasks.filter {
            it.taskInfo.baseIntent?.component?.className == MiniAppActivity::class.java.name
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun runningCount(ctx: Context): Int = runningTasks(ctx).size

    private fun isRunning(ctx: Context, code: String) =
        runningTasks(ctx).any { it.taskInfo.baseIntent?.data?.host.equals(code, ignoreCase = true) }

    /** Buka sebagai aplikasi terpisah. False bila sudah ada 3 yang berjalan. */
    fun launch(ctx: Context, app: MiniApp): Boolean {
        if (!isRunning(ctx, app.code) && runningCount(ctx) >= MAX_RUNNING) return false
        val i = Intent(ctx, MiniAppActivity::class.java)
            .setData(Uri.parse("$SCHEME://${app.code}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return true
    }

    private fun scaled(b: Bitmap): Bitmap = if (b.width > 192 || b.height > 192) {
        val f = 192f / maxOf(b.width, b.height)
        Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true)
    } else b

    /** File ikon di dalam paket: <link rel="icon" href="icon.png">, apple-touch-icon, atau favicon.ico/png. */
    private fun iconFromPack(code: String): Bitmap? {
        return try {
            val html = readHtml(code) ?: return null
            val paths = ArrayList<String>()
            val tag = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
            val rel = Regex("rel\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
            val href = Regex("href\\s*=\\s*[\"']([^\"'#?]+)", RegexOption.IGNORE_CASE)
            for (m in tag.findAll(html)) {
                if (rel.find(m.value)?.groupValues?.get(1)?.contains("icon", true) != true) continue
                val h = href.find(m.value)?.groupValues?.get(1)?.trim() ?: continue
                if (h.startsWith("data:") || h.contains("://") || h.startsWith("//")) continue
                paths.add(h.removePrefix("./").trimStart('/'))
            }
            paths.add("favicon.ico")
            paths.add("favicon.png")
            for (p in paths) {
                val e = packEntry(code, p) ?: continue
                BitmapFactory.decodeByteArray(e.first, 0, e.first.size)?.let { return scaled(it) }
            }
            null
        } catch (e: Throwable) {
            null
        }
    }

    /** Ikon dari HTML (link rel=icon berisi data:image base64); bila tidak ada, ikon aplikasi ini. */
    fun icon(ctx: Context, code: String): Bitmap {
        try {
            val html = readHtml(code)
            if (html != null) {
                val tag = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
                val rel = Regex("rel\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
                val href = Regex("href\\s*=\\s*[\"']data:image/[a-z0-9.+-]+;base64,([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                for (m in tag.findAll(html)) {
                    val t = m.value
                    if (rel.find(t)?.groupValues?.get(1)?.contains("icon", true) != true) continue
                    val data = href.find(t)?.groupValues?.get(1) ?: continue
                    val bytes = Base64.decode(data, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return scaled(it) }
                }
            }
        } catch (e: Throwable) {
            // pakai ikon aplikasi
        }
        iconFromPack(code)?.let { return it }
        val d = ctx.getDrawable(R.drawable.ic_mini_default) ?: ctx.packageManager.getApplicationIcon(ctx.packageName)
        val bmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 192, 192)
        d.draw(Canvas(bmp))
        return bmp
    }

    // ---- Pintasan layar utama ----

    private fun shortcutId(code: String) = "mini-$code"

    private fun shortcutInfo(ctx: Context, app: MiniApp): android.content.pm.ShortcutInfo {
        val intent = Intent(ctx, MiniAppActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("$SCHEME://${app.code}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK)
        return android.content.pm.ShortcutInfo.Builder(ctx, shortcutId(app.code))
            .setShortLabel(app.name.take(12))
            .setLongLabel(app.name)
            .setIcon(android.graphics.drawable.Icon.createWithBitmap(icon(ctx, app.code)))
            .setIntent(intent)
            .build()
    }

    /** Minta Android menambahkan pintasan; False bila launcher tidak mendukung. */
    fun pinShortcut(ctx: Context, app: MiniApp): Boolean {
        return try {
            val sm = ctx.getSystemService(android.content.pm.ShortcutManager::class.java)
            if (sm == null || !sm.isRequestPinShortcutSupported) false
            else sm.requestPinShortcut(shortcutInfo(ctx, app), null)
        } catch (e: Exception) {
            false
        }
    }

    /** Samakan pintasan yang sudah terpasang: nama baru, aktif bila aplikasinya ada, nonaktif bila sudah dihapus. */
    fun syncShortcuts(ctx: Context) {
        try {
            val sm = ctx.getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            val apps = list().associateBy { shortcutId(it.code) }
            val pinned = sm.pinnedShortcuts.filter { it.id.startsWith("mini-") }
            val live = pinned.filter { it.id in apps }
            if (live.isNotEmpty()) {
                sm.enableShortcuts(live.map { it.id })
                sm.updateShortcuts(live.map { shortcutInfo(ctx, apps.getValue(it.id)) })
            }
            val gone = pinned.filter { it.id !in apps }.map { it.id }
            if (gone.isNotEmpty()) sm.disableShortcuts(gone, ctx.getString(R.string.mini_gone))
            publishShareTargets(ctx, sm)
        } catch (e: Exception) {
            // pintasan tidak boleh mengganggu aplikasi
        }
    }

    private const val SHARE_CAT = "com.example.taskprocessmanager.category.MINI_SHARE"

    /** Mini Aplikasi yang punya koneksi masuk dari aplikasi luar tampil sendiri di menu Bagikan. */
    private fun publishShareTargets(ctx: Context, sm: android.content.pm.ShortcutManager) {
        try {
            val withIn = list().filter { app -> Apc.conns(app.code).any { it.pkg != Apc.TPM && (it.dir == Apc.IN || it.dir == Apc.BOTH) } }
                .take(minOf(sm.maxShortcutCountPerActivity, 8))
            val infos = withIn.map { app ->
                android.content.pm.ShortcutInfo.Builder(ctx, "share-${app.code}")
                    .setShortLabel(app.name.take(12))
                    .setLongLabel(app.name)
                    .setIcon(android.graphics.drawable.Icon.createWithBitmap(icon(ctx, app.code)))
                    .setCategories(setOf(SHARE_CAT))
                    .setLongLived(true)
                    .setIntent(Intent(ctx, ApcShareActivity::class.java).setAction(Intent.ACTION_SEND))
                    .build()
            }
            sm.dynamicShortcuts = infos
        } catch (e: Exception) {
            // menu Bagikan tidak boleh mengganggu aplikasi
        }
    }
}
