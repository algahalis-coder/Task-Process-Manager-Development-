package com.example.taskprocessmanager

import android.content.Context
import java.io.File

/**
 * Pintu virtual /data.app/view/ di Tugas Baru > Folder: melihat data privat TPM sendiri, HANYA BACA.
 * Tidak ada hapus, ubah, salin, atau bagikan. Jalur dikunci ke dalam data TPM (kanonik, tautan simbolik
 * yang keluar diabaikan). Isi yang sensitif (profil WebView, database, pengaturan) tidak pernah dibuka.
 */
object DataView {
    const val ADDR = "/data.app/view"
    private const val MAX_PREVIEW = 64 * 1024

    /** Bagian jalur (relatif terhadap data TPM) yang isi berkasnya disembunyikan. */
    private val HIDDEN_SEGMENTS = setOf("app_webview", "app_textures", "databases", "shared_prefs", "no_backup", "code_cache", "cache")
    private val HIDDEN_WORDS = listOf("cookie", "lock", "pin", "key", "token", "secret", "password", "auth", ".piv")
    private val TEXT_EXT = setOf("json", "txt", "html", "htm", "js", "mjs", "css", "md", "log", "xml", "csv", "svg", "gltf")

    fun root(ctx: Context): File = ctx.dataDir.canonicalFile

    /** "/data.app/view/files/x" -> "files/x"; null jika bukan alamat ini, keluar dari data TPM, atau bukan folder. */
    fun relOf(ctx: Context, input: String): String? {
        val t = input.trim()
        if (t != ADDR && !t.startsWith("$ADDR/")) return null
        val rel = t.removePrefix(ADDR).trim('/')
        val r = root(ctx)
        val f = try { File(r, rel).canonicalFile } catch (e: Exception) { return null }
        if (f.path != r.path && !f.path.startsWith(r.path + "/")) return null
        if (!f.isDirectory) return null
        return f.path.removePrefix(r.path).trim('/')
    }

    fun display(rel: String) = if (rel.isEmpty()) "$ADDR/" else "$ADDR/$rel"

    fun parent(rel: String) = rel.substringBeforeLast('/', "")

    class Entry(val name: String, val isDir: Boolean, val size: Long, val modified: Long, val rel: String)

    /** Isi folder (null bila tidak terbaca). Entri yang keluar dari data TPM lewat tautan dilewati. */
    fun list(ctx: Context, rel: String): List<Entry>? {
        val r = root(ctx)
        val dir = try { File(r, rel).canonicalFile } catch (e: Exception) { return null }
        if (dir.path != r.path && !dir.path.startsWith(r.path + "/")) return null
        val kids = dir.listFiles() ?: return null
        val out = ArrayList<Entry>()
        for (k in kids) {
            val c = try { k.canonicalFile } catch (e: Exception) { continue }
            if (!c.path.startsWith(r.path + "/")) continue
            out.add(Entry(k.name, c.isDirectory, if (c.isFile) c.length() else 0L, c.lastModified(), c.path.removePrefix(r.path).trim('/')))
        }
        return out.sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    /** True bila isi berkas ini tidak boleh dibuka sama sekali. */
    fun hidden(rel: String): Boolean {
        val segs = rel.lowercase().split('/')
        if (segs.any { it in HIDDEN_SEGMENTS || it == ".priv" }) return true
        val name = segs.lastOrNull().orEmpty()
        return HIDDEN_WORDS.any { name.contains(it) }
    }

    /** Teks pratinjau (maks 64 KB), atau null bila bukan teks, terlalu aneh, atau disembunyikan. */
    fun preview(ctx: Context, rel: String): Pair<String, Boolean>? {
        if (hidden(rel)) return null
        val r = root(ctx)
        val f = try { File(r, rel).canonicalFile } catch (e: Exception) { return null }
        if (!f.path.startsWith(r.path + "/") || !f.isFile) return null
        if (f.extension.lowercase() !in TEXT_EXT) return null
        return try {
            val buf = ByteArray(MAX_PREVIEW)
            val n = f.inputStream().use { it.read(buf) }
            if (n <= 0) return "" to false
            if ((0 until n).any { buf[it].toInt() == 0 }) return null
            String(buf, 0, n, Charsets.UTF_8) to (f.length() > MAX_PREVIEW)
        } catch (e: Exception) {
            null
        }
    }
}
