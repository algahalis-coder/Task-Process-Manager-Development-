package com.example.taskprocessmanager

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Cache sumber daya pendukung dari situs yang diizinkan (gambar, ikon, font, CSS) di
 * data/<Kode>/Resource/{Asset,Style}. Skrip tidak disimpan (folder Script disiapkan, kosong).
 * Bila gagal apa pun, mengembalikan null supaya WebView memuat sendiri seperti biasa.
 */
object MiniCache {
    private const val TTL = 7L * 24 * 3600 * 1000
    private const val CAP = 50L * 1024 * 1024
    private const val MAX_FILE = 5L * 1024 * 1024
    private val assetExt = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp", "woff", "woff2", "ttf", "otf", "eot")
    private val skipHeaders = setOf("cookie", "authorization", "host", "range", "if-none-match", "if-modified-since", "accept-encoding", "connection", "content-length")

    /** "Asset", "Style", atau null bila jenisnya tidak disimpan. */
    fun kindFor(u: Uri, accept: String?): String? {
        val ext = u.path.orEmpty().substringAfterLast('.', "").lowercase()
        return when {
            ext in assetExt -> "Asset"
            ext == "css" -> "Style"
            accept != null && accept.startsWith("image/") -> "Asset"
            else -> null
        }
    }

    private fun key(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun resp(mime: String, bytes: ByteArray) = WebResourceResponse(
        mime, null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(bytes),
    )

    private fun download(url: String, headers: Map<String, String>): Pair<ByteArray, String>? {
        var u = url
        repeat(4) {
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 8000
                c.readTimeout = 8000
                for ((k, v) in headers) if (k.lowercase() !in skipHeaders) c.setRequestProperty(k, v)
                val code = c.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = c.getHeaderField("Location") ?: return null
                    u = URL(URL(u), loc).toString()
                    if (!u.startsWith("https://")) return null
                    return@repeat
                }
                if (code != 200) return null
                val mime = (c.contentType ?: "").substringBefore(';').trim().lowercase()
                if (!(mime.startsWith("image/") || mime.startsWith("font/") || mime == "text/css" || mime.contains("font"))) return null
                if (c.contentLengthLong > MAX_FILE) return null
                val bytes = c.inputStream.use { it.readBytes() }
                return if (bytes.size > MAX_FILE) null else bytes to mime
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    fun serve(code: String, url: String, headers: Map<String, String>, kind: String): WebResourceResponse? {
        return try {
            val dir = File(MiniApps.resourceDir(code), kind)
            if (!AppFolders.hasAccess() || !AppFolders.ensure(dir)) return null
            val k = key(url)
            val data = File(dir, k)
            val meta = File(dir, "$k.mime")
            val have = data.isFile && meta.isFile
            if (have && System.currentTimeMillis() - data.lastModified() < TTL) {
                return resp(meta.readText(), data.readBytes())
            }
            val d = try { download(url, headers) } catch (e: Exception) { null }
            if (d != null) {
                data.writeBytes(d.first)
                meta.writeText(d.second)
                trim(code)
                return resp(d.second, d.first)
            }
            if (have) resp(meta.readText(), data.readBytes()) else null
        } catch (e: Exception) {
            null
        }
    }

    @Synchronized
    private fun trim(code: String) {
        val files = listOf("Asset", "Style", "Script").flatMap { d ->
            File(MiniApps.resourceDir(code), d).walkTopDown().filter { it.isFile }.toList()
        }
        var total = files.sumOf { it.length() }
        if (total <= CAP) return
        for (f in files.filter { !it.name.endsWith(".mime") }.sortedBy { it.lastModified() }) {
            if (total <= CAP) break
            total -= f.length()
            f.delete()
            File(f.parentFile, f.name + ".mime").let { m -> total -= m.length(); m.delete() }
        }
    }
}
