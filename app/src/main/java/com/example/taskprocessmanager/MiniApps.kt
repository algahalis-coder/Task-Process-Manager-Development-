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

    private fun htmlFile(code: String) = File(AppFolders.apps, "$code.html")
    private fun dataDir(code: String) = File(AppFolders.appsData, code)
    private fun mirrorDir(code: String) = File(File(AppFolders.database, "miniapps"), code)

    private fun newCode(): String {
        val rnd = SecureRandom()
        while (true) {
            val c = (1..6).map { ALPHABET[rnd.nextInt(ALPHABET.length)] }.joinToString("")
            if (!dataDir(c).exists() && !htmlFile(c).exists() && !File(AppFolders.tmp, "miniapp-$c").exists()) return c
        }
    }

    fun readHtml(code: String): String? = try {
        val f = htmlFile(code)
        if (f.isFile && f.length() <= MAX_HTML) f.readText(Charsets.UTF_8) else null
    } catch (e: Exception) {
        null
    }

    fun get(code: String): MiniApp? = try {
        val j = JSONObject(File(dataDir(code), "info.json").readText())
        MiniApp(code, j.optString("name", code), j.optLong("created"))
    } catch (e: Exception) {
        null
    }

    fun list(): List<MiniApp> = try {
        if (!AppFolders.hasAccess()) emptyList()
        else AppFolders.appsData.listFiles()?.filter { it.isDirectory }
            ?.mapNotNull { get(it.name) }?.sortedBy { it.created } ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeInfo(app: MiniApp) {
        val j = JSONObject().put("code", app.code).put("name", app.name).put("created", app.created)
        File(dataDir(app.code), "info.json").writeText(j.toString())
    }

    fun create(ctx: Context, src: File): MiniResult {
        if (!AppFolders.hasAccess()) return MiniResult.NoAccess
        if (runningCount(ctx) >= MAX_RUNNING) return MiniResult.TooMany
        return try {
            if (!src.isFile || src.length() > MAX_HTML) return MiniResult.Failed
            if (!AppFolders.ensure(AppFolders.apps) || !AppFolders.ensure(AppFolders.appsData)) return MiniResult.Failed
            val code = newCode()
            if (!AppFolders.ensure(dataDir(code))) return MiniResult.Failed
            src.copyTo(htmlFile(code), overwrite = false)
            val name = src.nameWithoutExtension.trim().take(40).ifEmpty { code }
            val app = MiniApp(code, name, System.currentTimeMillis())
            writeInfo(app)
            TechLog.write("Aplikasi mini dibuat: $code ($name)")
            MiniResult.Created(app)
        } catch (e: Exception) {
            TechLog.write("Gagal membuat aplikasi mini: ${e.message}")
            MiniResult.Failed
        }
    }

    fun rename(code: String, name: String): Boolean {
        return try {
            val app = get(code)
            val n = name.trim().take(40)
            if (app == null || n.isEmpty()) {
                false
            } else {
                writeInfo(app.copy(name = n))
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /** Hapus = pindahkan html dan datanya ke .lib32/TMP/miniapp-<Kode>/ supaya bisa dipulihkan. */
    fun delete(code: String): Boolean {
        return try {
            val dest = File(AppFolders.tmp, "miniapp-$code")
            if (!AppFolders.ensure(AppFolders.tmp) || dest.exists()) {
                false
            } else {
                dest.mkdirs()
                val h = htmlFile(code)
                if (h.exists()) h.renameTo(File(dest, "app.html"))
                dataDir(code).renameTo(File(dest, "data"))
                mirrorDir(code).deleteRecursively()
                true
            }
        } catch (e: Exception) {
            TechLog.write("Gagal menghapus aplikasi mini: ${e.message}")
            false
        }
    }

    fun restore(dir: File): Boolean = try {
        val code = dir.name.removePrefix("miniapp-")
        if (!AppFolders.ensure(AppFolders.apps) || !AppFolders.ensure(AppFolders.appsData)) false
        else if (dataDir(code).exists() || htmlFile(code).exists()) false
        else {
            File(dir, "app.html").takeIf { it.exists() }?.renameTo(htmlFile(code))
            File(dir, "data").takeIf { it.exists() }?.renameTo(dataDir(code))
            dir.deleteRecursively()
            true
        }
    } catch (e: Exception) {
        false
    }

    /** Salin data penting ke .lib32/Database/miniapps bila ukurannya wajar (maks 5 MB). */
    fun mirror(code: String) {
        try {
            val src = dataDir(code)
            if (!src.isDirectory) return
            val files = src.walkTopDown().filter { it.isFile }.toList()
            if (files.sumOf { it.length() } > MIRROR_CAP) return
            val dst = mirrorDir(code)
            if (!AppFolders.ensure(dst)) return
            dst.deleteRecursively()
            src.copyRecursively(dst, overwrite = true)
        } catch (e: Exception) {
            TechLog.write("Gagal menyalin data aplikasi mini: ${e.message}")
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
        val d = ctx.packageManager.getApplicationIcon(ctx.packageName)
        val w = d.intrinsicWidth.coerceIn(1, 192)
        val h = d.intrinsicHeight.coerceIn(1, 192)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, w, h)
        d.draw(Canvas(bmp))
        return bmp
    }
}
