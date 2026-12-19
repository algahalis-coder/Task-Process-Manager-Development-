package com.example.taskprocessmanager

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Server Virtual untuk mabar: folder PRIVAT TPM (bukan penyimpanan bersama), satu folder per Mini Aplikasi per ID Server:
 *   filesDir/Mini App/.priv/Server/<Kode>/<IDServer>/
 *     Assets/  aset media bersama dari tuan rumah (hanya jenis media; HTML/JS/SVG ditolak; hash diperiksa)
 *     Client/  komponen di sisi perangkat ini; TIDAK PERNAH dikirim lewat jaringan (juga tempat catatan sambung ulang)
 *     Data/    data kunci-nilai selama terhubung (disinkronkan lewat tuan rumah)
 *     Files/   berkas pendukung atau tambahan dari tuan rumah (jenis teks/data saja)
 *     TMP/     sementara, dikosongkan saat mulai dan selesai
 *     Roominfo.json, Serverinfo.json  (tanpa rahasia)
 * Folder dihapus 5 menit setelah sesi berakhir. Halaman hanya bisa membaca Assets dan Files lewat alamat lokal.
 */
object ServerStore {
    const val GRACE_MS = 5 * 60_000L
    const val MAX_KEYS = 200
    const val MAX_DATA_BYTES = 512 * 1024
    const val MAX_VAL = 3000
    const val MAX_CLIENT_TOTAL = 256 * 1024
    const val MAX_CLIENT_VAL = 64 * 1024
    const val MAX_CLIENT_KEYS = 100
    const val ASSET_FILE = 2 * 1024 * 1024
    const val ASSET_TOTAL = 5 * 1024 * 1024
    const val FILE_FILE = 1 * 1024 * 1024
    const val FILE_TOTAL = 4 * 1024 * 1024

    val sidOk = Regex("[0-9a-f]{12}")
    val keyOk = Regex("[a-z0-9][a-z0-9._-]{0,39}")
    val nameOk = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,59}")

    private val ASSET_MIME = mapOf(
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
        "mp3" to "audio/mpeg", "ogg" to "audio/ogg", "wav" to "audio/wav", "m4a" to "audio/mp4",
        "mp4" to "video/mp4", "webm" to "video/webm", "glb" to "model/gltf-binary",
    )
    private val FILE_MIME = mapOf(
        "json" to "application/json", "txt" to "text/plain", "csv" to "text/plain", "cfg" to "text/plain",
        "bin" to "application/octet-stream", "dat" to "application/octet-stream",
    )

    fun base(ctx: Context) = File(ctx.filesDir, "Mini App/.priv/Server")
    fun dir(ctx: Context, app: String, sid: String) = File(File(base(ctx), app), sid)

    fun kindDir(kind: String) = when (kind) { "a" -> "Assets"; "f" -> "Files"; else -> "" }
    private fun mimeMap(kind: String) = if (kind == "a") ASSET_MIME else FILE_MIME
    private fun fileMax(kind: String) = if (kind == "a") ASSET_FILE else FILE_FILE
    private fun totalMax(kind: String) = if (kind == "a") ASSET_TOTAL else FILE_TOTAL

    private fun canon(d: File, rel: String): File? = try {
        val f = File(d, rel).canonicalFile
        if (f.path.startsWith(d.canonicalPath + "/")) f else null
    } catch (e: Exception) {
        null
    }

    /** Buat folder dan isi awalnya; TMP dikosongkan. */
    fun ensure(ctx: Context, app: String, sid: String): File? {
        if (!sidOk.matches(sid)) return null
        return try {
            val d = dir(ctx, app, sid)
            listOf("Assets", "Client", "Data", "Files", "TMP").forEach { File(d, it).mkdirs() }
            File(d, "TMP").listFiles()?.forEach { it.deleteRecursively() }
            if (!File(d, "Serverinfo.json").isFile) {
                writeJson(d, "Serverinfo.json", JSONObject().put("id", sid).put("versi", 1).put("dibuat", System.currentTimeMillis()).put("selesai", 0L))
            }
            d
        } catch (e: Exception) {
            null
        }
    }

    fun readJson(d: File, name: String): JSONObject = try { JSONObject(File(d, name).readText()) } catch (e: Exception) { JSONObject() }

    fun writeJson(d: File, name: String, j: JSONObject) {
        try {
            val t = File(d, "$name.tmp")
            t.writeText(j.toString())
            if (!t.renameTo(File(d, name))) { File(d, name).writeText(j.toString()); t.delete() }
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun updateInfo(d: File, f: (JSONObject) -> Unit) {
        val j = readJson(d, "Serverinfo.json")
        f(j)
        writeJson(d, "Serverinfo.json", j)
    }

    fun markEnded(d: File?) {
        d ?: return
        try {
            File(d, "TMP").listFiles()?.forEach { it.deleteRecursively() }
            updateInfo(d) { it.put("selesai", System.currentTimeMillis()) }
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun markAlive(d: File?) {
        d ?: return
        updateInfo(d) { it.put("selesai", 0L) }
    }

    /** Hapus folder yang sesinya berakhir lebih dari 5 menit lalu. */
    fun sweep(ctx: Context, app: String) {
        try {
            val now = System.currentTimeMillis()
            val root = File(base(ctx), app)
            root.listFiles()?.forEach { s ->
                if (!s.isDirectory) return@forEach
                val info = File(s, "Serverinfo.json")
                val ended = readJson(s, "Serverinfo.json").optLong("selesai", 0L)
                val stale = if (info.isFile) ended > 0 && now - ended > GRACE_MS else now - s.lastModified() > GRACE_MS
                if (stale) s.deleteRecursively()
            }
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun forget(ctx: Context, app: String, sid: String): Boolean {
        if (!sidOk.matches(sid)) return false
        return try { dir(ctx, app, sid).deleteRecursively() } catch (e: Exception) { false }
    }

    // ---------- Data (kunci-nilai, disinkronkan) ----------

    private fun dataDir(d: File) = File(d, "Data")

    fun dataSize(d: File): Long = dataDir(d).listFiles()?.sumOf { it.length() } ?: 0L
    fun dataCount(d: File): Int = dataDir(d).listFiles()?.size ?: 0

    /** Null bila berhasil, selain itu alasan penolakan. */
    fun dataPut(d: File, key: String, valueJson: String): String? {
        if (!keyOk.matches(key)) return "kunci tidak sah"
        if (valueJson.toByteArray(Charsets.UTF_8).size > MAX_VAL) return "nilai terlalu besar"
        try { JSONTokener(valueJson).nextValue() } catch (e: Exception) { return "bukan JSON" }
        val f = File(dataDir(d), "$key.json")
        val old = if (f.isFile) f.length() else 0L
        if (!f.isFile && dataCount(d) >= MAX_KEYS) return "kunci terlalu banyak"
        if (dataSize(d) - old + valueJson.toByteArray(Charsets.UTF_8).size > MAX_DATA_BYTES) return "penuh"
        return try { f.writeText(valueJson); null } catch (e: Exception) { "gagal menulis" }
    }

    fun dataGet(d: File, key: String): String? {
        if (!keyOk.matches(key)) return null
        val f = File(dataDir(d), "$key.json")
        return try { if (f.isFile) f.readText() else null } catch (e: Exception) { null }
    }

    fun dataDel(d: File, key: String): Boolean = keyOk.matches(key) && File(dataDir(d), "$key.json").delete()

    fun dataKeys(d: File): List<String> =
        dataDir(d).listFiles()?.filter { it.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") }?.sorted() ?: emptyList()

    // ---------- Client (hanya perangkat ini) ----------

    private fun clientDir(d: File) = File(d, "Client")

    fun clientPut(d: File, key: String, valueJson: String): String? {
        if (!keyOk.matches(key)) return "kunci tidak sah"
        val n = valueJson.toByteArray(Charsets.UTF_8).size
        if (n > MAX_CLIENT_VAL) return "nilai terlalu besar"
        try { JSONTokener(valueJson).nextValue() } catch (e: Exception) { return "bukan JSON" }
        val f = File(clientDir(d), "$key.json")
        val files = clientDir(d).listFiles()?.filter { it.name.endsWith(".json") && !it.name.startsWith(".") } ?: emptyList()
        if (!f.isFile && files.size >= MAX_CLIENT_KEYS) return "kunci terlalu banyak"
        if (files.sumOf { it.length() } - (if (f.isFile) f.length() else 0L) + n > MAX_CLIENT_TOTAL) return "penuh"
        return try { f.writeText(valueJson); null } catch (e: Exception) { "gagal menulis" }
    }

    fun clientGet(d: File, key: String): String? {
        if (!keyOk.matches(key)) return null
        val f = File(clientDir(d), "$key.json")
        return try { if (f.isFile) f.readText() else null } catch (e: Exception) { null }
    }

    // ---------- Catatan sambung ulang (Client/.resume.json, tidak terbaca halaman) ----------

    class Resume(val sid: String, val code: String, val id: String, val rs: String, val nick: String, val game: String, val lastDown: Long)

    fun resumeSave(d: File, r: Resume) {
        writeJson(File(d, "Client"), ".resume.json", JSONObject().put("sid", r.sid).put("code", r.code).put("id", r.id)
            .put("rs", r.rs).put("nick", r.nick).put("game", r.game).put("down", r.lastDown))
    }

    fun resumeRead(d: File): Resume? {
        val j = readJson(File(d, "Client"), ".resume.json")
        val sid = j.optString("sid")
        if (!sidOk.matches(sid)) return null
        return Resume(sid, j.optString("code"), j.optString("id"), j.optString("rs"), j.optString("nick"), j.optString("game"), j.optLong("down", 0L))
    }

    fun resumeDelete(d: File?) {
        d ?: return
        try { File(File(d, "Client"), ".resume.json").delete() } catch (e: Exception) { }
    }

    /** Catatan terbaru untuk game ini yang terputus dalam 5 menit terakhir. */
    fun findResume(ctx: Context, app: String, game: String): Resume? {
        val now = System.currentTimeMillis()
        var best: Resume? = null
        try {
            File(base(ctx), app).listFiles()?.forEach { s ->
                val r = resumeRead(s) ?: return@forEach
                if (r.game == game && r.lastDown > 0 && now - r.lastDown <= GRACE_MS && r.sid == s.name && r.code.length == 6) {
                    if (best == null || r.lastDown > best!!.lastDown) best = r
                }
            }
        } catch (e: Exception) {
            // abaikan
        }
        return best
    }

    // ---------- Assets dan Files (media / berkas pendukung) ----------

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun kd(d: File, kind: String) = File(d, kindDir(kind))

    fun extOf(name: String) = name.substringAfterLast('.', "").lowercase()

    fun fileAllowed(kind: String, name: String, size: Long): String? {
        if (kind != "a" && kind != "f") return "jenis tidak sah"
        if (!nameOk.matches(name)) return "nama tidak sah"
        if (extOf(name) !in mimeMap(kind)) return "jenis berkas tidak diizinkan"
        if (size <= 0 || size > fileMax(kind)) return "ukuran melebihi batas"
        return null
    }

    fun putFile(d: File, kind: String, name: String, bytes: ByteArray): String? {
        fileAllowed(kind, name, bytes.size.toLong())?.let { return it }
        val dir = kd(d, kind)
        dir.mkdirs()
        val f = File(dir, name)
        val others = (dir.listFiles()?.filter { it.isFile && it.name != name }?.sumOf { it.length() } ?: 0L)
        if (others + bytes.size > totalMax(kind)) return "kuota penuh"
        return try {
            val t = File(d, "TMP/" + name + ".part")
            t.parentFile?.mkdirs()
            t.writeBytes(bytes)
            if (!t.renameTo(f)) { f.writeBytes(bytes); t.delete() }
            null
        } catch (e: Exception) {
            "gagal menulis"
        }
    }

    fun readFile(d: File, kind: String, name: String): ByteArray? {
        if (!nameOk.matches(name)) return null
        val f = canon(kd(d, kind), name) ?: return null
        return try { if (f.isFile) f.readBytes() else null } catch (e: Exception) { null }
    }

    fun hasFileHash(d: File, kind: String, name: String, hash: String): Boolean {
        val b = readFile(d, kind, name) ?: return false
        return sha256(b) == hash
    }

    fun listFiles(d: File, kind: String): JSONArray {
        val a = JSONArray()
        kd(d, kind).listFiles()?.filter { it.isFile && nameOk.matches(it.name) }?.sortedBy { it.name }?.forEach {
            a.put(JSONObject().put("nama", it.name).put("ukuran", it.length()))
        }
        return a
    }

    fun fileNames(d: File, kind: String): List<String> =
        kd(d, kind).listFiles()?.filter { it.isFile && nameOk.matches(it.name) }?.map { it.name }?.sorted() ?: emptyList()

    fun kindBytes(d: File, kind: String): Long = kd(d, kind).listFiles()?.sumOf { it.length() } ?: 0L

    /** Layani Assets/Files ke halaman (hanya baca). */
    fun serve(d: File, kind: String, name: String): WebResourceResponse? {
        if (!nameOk.matches(name)) return null
        val mime = mimeMap(kind)[extOf(name)] ?: return null
        val f = canon(kd(d, kind), name) ?: return null
        if (!f.isFile) return null
        return try {
            val r = WebResourceResponse(mime, null, FileInputStream(f))
            r.responseHeaders = mapOf("X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store")
            r
        } catch (e: Exception) {
            null
        }
    }

    @Suppress("unused")
    private fun empty() = ByteArrayInputStream(ByteArray(0))
}
