package com.example.taskprocessmanager

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * Perpustakaan bersama untuk Mini Aplikasi, diatur sepenuhnya oleh TPM.
 * Lokasi: data privat TPM (filesDir)/Mini Apps/Public/Library/<nama>/<versi>/...  plus index.json.
 * Mini Aplikasi hanya bisa MEMBACA lewat alamat https://<kode>.taskpro.localhost/lib/<nama>/<versi>/<berkas>;
 * hanya TPM yang memasang, memeriksa (SHA-256), dan membersihkan. Sumber hanya dari KATALOG di bawah ini,
 * tidak pernah dari alamat kiriman halaman.
 */
object LibraryStore {
    const val MAX_ITEM = 50L * 1024 * 1024
    const val MAX_TOTAL = 500L * 1024 * 1024
    const val BIG = 20L * 1024 * 1024

    class LFile(val path: String, val size: Long, val sha: String, val urls: List<String>)

    class Entry(
        val name: String,
        val ver: String,
        /** lib | script | model | data */
        val kind: String,
        val title: String,
        /** berkas utama (jalur relatif di dalam item) */
        val main: String,
        val files: List<LFile>,
        /** nama item lain yang diperlukan */
        val needs: List<String> = emptyList(),
        /** untuk jenis model: berkas modelnya */
        val model: String? = null,
    ) {
        val key: String get() = "$name/$ver"
        val size: Long get() = files.sumOf { it.size }
    }

    private fun cdn(pkg: String, ver: String, path: String) = listOf(
        "https://cdn.jsdelivr.net/npm/$pkg@$ver/$path",
        "https://unpkg.com/$pkg@$ver/$path",
    )

    /** Daftar resmi. Tambah item baru di sini (nama kecil, hash dari berkas asli di paket npm). */
    val CATALOG: List<Entry> = listOf(
        Entry(
            "three", "0.160.0", "lib", "three.js 0.160.0", "three.min.js",
            listOf(
                LFile("three.min.js", 669_884, "170c6789f43217c96b3170f4b42fafe135de7f7cd48497a4218f9757ee1d49fa", cdn("three", "0.160.0", "build/three.min.js")),
                LFile("three.module.min.js", 670_681, "3e690ac7d180b0aadf0891bea39eec643e29e2d3e75c99b18689518665f69ba6", cdn("three", "0.160.0", "build/three.module.min.js")),
            ),
        ),
        Entry(
            "three-gltf-loader", "0.160.0", "script", "GLTFLoader (three.js 0.160.0)", "loaders/GLTFLoader.js",
            listOf(
                LFile("loaders/GLTFLoader.js", 108_522, "d073b438e6a07e1359741dd5d6c76c953420cc0d4fd84eb1bdde94315540e6a3", cdn("three", "0.160.0", "examples/jsm/loaders/GLTFLoader.js")),
                LFile("utils/BufferGeometryUtils.js", 31_906, "9be041e96308775d00e2695cc607645b9a9b64fd7c0e759dd8f7c00a8d92becb", cdn("three", "0.160.0", "examples/jsm/utils/BufferGeometryUtils.js")),
            ),
            needs = listOf("three"),
        ),
        Entry(
            "howler", "2.2.4", "lib", "Howler.js 2.2.4", "howler.min.js",
            listOf(
                LFile("howler.min.js", 36_173, "736c339444c88baad593e24afdf1d6e8f574019b4e37a110ecb453ff745ffd41", cdn("howler", "2.2.4", "dist/howler.min.js")),
            ),
        ),
    )

    private val nameOk = Regex("[a-z0-9._-]{1,40}")
    private val installing = HashSet<String>()

    /** "nama" atau "nama@versi"; versi kosong = versi di katalog. */
    fun find(spec: String): Entry? {
        val s = spec.trim().lowercase()
        if (s.length > 60) return null
        val n = s.substringBefore('@')
        val v = if (s.contains('@')) s.substringAfter('@') else null
        if (!nameOk.matches(n)) return null
        return CATALOG.firstOrNull { it.name == n && (v == null || it.ver == v) }
    }

    /** Item beserta semua yang dibutuhkannya (yang dibutuhkan lebih dulu). */
    fun closure(e: Entry): List<Entry> {
        val all = ArrayList<Entry>()
        fun walk(x: Entry, depth: Int) {
            if (depth > 4) return
            for (n in x.needs) find(n)?.let { walk(it, depth + 1) }
            if (all.none { it.key == x.key }) all.add(x)
        }
        walk(e, 0)
        return all
    }

    fun root(ctx: Context) = File(File(File(ctx.filesDir, "Mini Apps"), "Public"), "Library")

    // ---------- indeks ----------

    @Synchronized
    private fun readIndex(ctx: Context): JSONObject = try {
        JSONObject(File(root(ctx), "index.json").readText())
    } catch (e: Exception) {
        JSONObject()
    }

    @Synchronized
    private fun writeIndex(ctx: Context, j: JSONObject) {
        try {
            val r = root(ctx)
            r.mkdirs()
            val tmp = File(r, "index.json.tmp")
            tmp.writeText(j.toString())
            if (!tmp.renameTo(File(r, "index.json"))) { File(r, "index.json").writeText(j.toString()); tmp.delete() }
        } catch (e: Exception) {
            TechLog.write("Library: gagal menulis indeks: ${e.message}")
        }
    }

    /** Terpasang bila tercatat di indeks dan semua berkas ada dengan ukuran yang benar. */
    fun isInstalled(ctx: Context, e: Entry): Boolean {
        if (!readIndex(ctx).has(e.key)) return false
        val d = File(root(ctx), e.key)
        return e.files.all { f -> File(d, f.path).let { it.isFile && it.length() == f.size } }
    }

    fun totalSize(ctx: Context): Long {
        val idx = readIndex(ctx)
        var t = 0L
        for (k in idx.keys()) t += idx.optJSONObject(k)?.optLong("size", 0L) ?: 0L
        return t
    }

    // ---------- baca (untuk jembatan) ----------

    fun statusJson(ctx: Context, e: Entry): JSONObject = JSONObject()
        .put("nama", e.name).put("versi", e.ver).put("jenis", e.kind).put("judul", e.title)
        .put("ukuran", e.size).put("terpasang", isInstalled(ctx, e))
        .put("butuh", JSONArray(e.needs))

    fun list(ctx: Context): JSONArray {
        val a = JSONArray()
        CATALOG.forEach { a.put(statusJson(ctx, it)) }
        return a
    }

    fun baseUrl(host: String, e: Entry, prefix: String = "/lib/") = "https://$host$prefix${e.name}/${e.ver}/"

    /** Catat pemakaian oleh aplikasi (hanya di sisi TPM): dipakai untuk pembersihan otomatis. */
    @Synchronized
    fun touch(ctx: Context, e: Entry, appCode: String) {
        val idx = readIndex(ctx)
        val o = idx.optJSONObject(e.key) ?: return
        o.put("lastUsed", System.currentTimeMillis())
        val ub = o.optJSONArray("usedBy") ?: JSONArray()
        val has = (0 until ub.length()).any { ub.optString(it) == appCode }
        if (!has) ub.put(appCode)
        o.put("usedBy", ub)
        writeIndex(ctx, idx)
    }

    // ---------- melayani ke WebView ----------

    private fun mimeFor(p: String): String = when (p.substringAfterLast('.', "").lowercase()) {
        "js", "mjs" -> "text/javascript"
        "json", "map" -> "application/json"
        "css" -> "text/css"
        "html" -> "text/html"
        "wasm" -> "application/wasm"
        "glb" -> "model/gltf-binary"
        "gltf" -> "model/gltf+json"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "mp3" -> "audio/mpeg"
        "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    /** rel = "<nama>/<versi>/<berkas>". Hanya berkas yang terdaftar di katalog dan terpasang. */
    fun serve(ctx: Context, rel: String): android.webkit.WebResourceResponse? {
        val parts = rel.split('/', limit = 3)
        if (parts.size < 3) return null
        val e = find("${parts[0]}@${parts[1]}") ?: return null
        val path = parts[2]
        if (path.isEmpty() || path.contains("..") || path.startsWith("/")) return null
        val lf = e.files.firstOrNull { it.path == path } ?: return null
        if (!isInstalled(ctx, e)) return null
        val f = File(File(root(ctx), e.key), lf.path)
        return try {
            val base = File(root(ctx), e.key).canonicalPath
            if (!f.canonicalPath.startsWith("$base/")) return null
            val mime = mimeFor(lf.path)
            android.webkit.WebResourceResponse(
                mime, if (mime.startsWith("text/") || mime == "application/json") "utf-8" else null,
                200, "OK",
                mapOf("Cache-Control" to "max-age=3600", "Access-Control-Allow-Origin" to "*"),
                FileInputStream(f),
            )
        } catch (e2: Exception) {
            null
        }
    }

    // ---------- pasang ----------

    class Res(val ok: Boolean, val why: String = "")

    /** Item yang tidak dipakai aplikasi terpasang mana pun, urut dari yang paling lama tidak dipakai. */
    @Synchronized
    private fun evictable(ctx: Context): List<String> {
        val idx = readIndex(ctx)
        val live = try { MiniApps.list().map { it.code }.toSet() } catch (e: Exception) { return emptyList() }
        val out = ArrayList<Pair<String, Long>>()
        for (k in idx.keys()) {
            val o = idx.optJSONObject(k) ?: continue
            val ub = o.optJSONArray("usedBy")
            val used = ub != null && (0 until ub.length()).any { ub.optString(it) in live }
            if (!used) out.add(k to o.optLong("lastUsed", o.optLong("installedAt", 0L)))
        }
        return out.sortedBy { it.second }.map { it.first }
    }

    /** Pastikan ada ruang; membuang dulu item yang tidak dipakai (bisa diunduh ulang). */
    fun ensureSpace(ctx: Context, need: Long): Boolean {
        if (totalSize(ctx) + need <= MAX_TOTAL) return true
        for (k in evictable(ctx)) {
            remove(ctx, k)
            TechLog.write("Library: dibuang otomatis (tidak dipakai): $k")
            if (totalSize(ctx) + need <= MAX_TOTAL) return true
        }
        return totalSize(ctx) + need <= MAX_TOTAL
    }

    @Synchronized
    fun remove(ctx: Context, key: String): Boolean {
        val e = CATALOG.firstOrNull { it.key == key } ?: return false
        val idx = readIndex(ctx)
        idx.remove(key)
        writeIndex(ctx, idx)
        return File(root(ctx), e.key).deleteRecursively()
    }

    fun removeAll(ctx: Context) {
        for (e in CATALOG) remove(ctx, e.key)
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { s ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun download(urls: List<String>, dest: File, expect: Long, onBytes: (Long) -> Unit): String? {
        var last = "gagal"
        for (u0 in urls) {
            try {
                var u = u0
                var hops = 0
                var c: HttpURLConnection
                while (true) {
                    c = URL(u).openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 15_000
                    c.readTimeout = 20_000
                    c.setRequestProperty("Accept-Encoding", "identity")
                    val rc = c.responseCode
                    if (rc in 300..399) {
                        val loc = c.getHeaderField("Location") ?: throw IOException("redirect tanpa tujuan")
                        c.disconnect()
                        val next = URL(URL(u), loc).toString()
                        if (!next.startsWith("https://")) throw IOException("redirect bukan https")
                        if (++hops > 5) throw IOException("terlalu banyak redirect")
                        u = next
                        continue
                    }
                    if (rc != 200) throw IOException("HTTP $rc")
                    break
                }
                var got = 0L
                c.inputStream.use { ins ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            got += n
                            if (got > expect) throw IOException("lebih besar dari ukuran resmi")
                            out.write(buf, 0, n)
                            onBytes(n.toLong())
                        }
                    }
                }
                c.disconnect()
                if (got != expect) throw IOException("ukuran tidak cocok ($got/$expect)")
                return null
            } catch (ex: Exception) {
                last = ex.message ?: "gagal"
                dest.delete()
            }
        }
        return last
    }

    /**
     * Pasang satu item (blokir; panggil dari thread latar). Atomik: diunduh ke folder sementara, diperiksa
     * ukuran dan SHA-256, baru dipindah. Gagal di tengah tidak meninggalkan setengah berkas.
     * Item yang dibutuhkan ikut dipasang lebih dulu.
     */
    fun install(ctx: Context, e: Entry, onProgress: (Int) -> Unit): Res {
        val all = ArrayList<Entry>()
        fun collect(x: Entry) {
            for (n in x.needs) find(n)?.let { collect(it) }
            if (all.none { it.key == x.key }) all.add(x)
        }
        collect(e)
        val todo = all.filter { !isInstalled(ctx, it) }
        if (todo.isEmpty()) return Res(true)
        val total = todo.sumOf { it.size }
        if (todo.any { it.size > MAX_ITEM }) return Res(false, "terlalu besar")
        synchronized(installing) {
            if (todo.any { it.key in installing }) return Res(false, "sedang dipasang")
            todo.forEach { installing.add(it.key) }
        }
        try {
            if (!ensureSpace(ctx, total)) return Res(false, "penyimpanan penuh")
            val tmpRoot = File(root(ctx), ".tmp")
            tmpRoot.deleteRecursively()
            var done = 0L
            var lastPct = -1
            for (it in todo) {
                val tdir = File(tmpRoot, "${it.name}-${it.ver}")
                tdir.mkdirs()
                for (lf in it.files) {
                    val dest = File(tdir, lf.path)
                    dest.parentFile?.mkdirs()
                    var err: String? = null
                    for (attempt in 1..2) {
                        err = download(lf.urls, dest, lf.size) { n ->
                            done += n
                            val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 99) else 0
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                        if (err == null) {
                            if (sha256(dest) == lf.sha) break
                            err = "hash tidak cocok"
                            dest.delete()
                        }
                    }
                    if (err != null) {
                        tmpRoot.deleteRecursively()
                        TechLog.write("Library: gagal memasang ${it.key}: $err")
                        return Res(false, err)
                    }
                }
            }
            // semua berkas lolos: pindahkan ke tempat akhir
            for (it in todo) {
                val tdir = File(tmpRoot, "${it.name}-${it.ver}")
                val fin = File(root(ctx), it.key)
                fin.deleteRecursively()
                fin.parentFile?.mkdirs()
                if (!tdir.renameTo(fin)) {
                    tmpRoot.deleteRecursively()
                    return Res(false, "gagal memindahkan")
                }
                synchronized(this) {
                    val idx = readIndex(ctx)
                    idx.put(it.key, JSONObject().put("size", it.size).put("installedAt", System.currentTimeMillis()).put("lastUsed", System.currentTimeMillis()))
                    writeIndex(ctx, idx)
                }
            }
            tmpRoot.deleteRecursively()
            onProgress(100)
            TechLog.write("Library: terpasang ${todo.joinToString { it.key }}")
            return Res(true)
        } finally {
            synchronized(installing) { todo.forEach { installing.remove(it.key) } }
        }
    }
}
