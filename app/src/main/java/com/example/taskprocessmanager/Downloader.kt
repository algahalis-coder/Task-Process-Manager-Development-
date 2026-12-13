package com.example.taskprocessmanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/**
 * Unduhan Mini Aplikasi: antrean, paralel (segmen), karantina di .downet, lanjut otomatis.
 * Alur: .downet/<id>/seg01.crdwn ... -> merged.crdwn (karantina, diperiksa) -> Download/Task Process Manager/Files/.
 * Hanya mengunduh data; tidak ada Shizuku/ADB dan tidak mengubah sistem.
 */
object Downloader {
    const val MAX_FILE = 200L * 1024 * 1024
    const val MAX_FILES = 2
    private const val MIN_SEG_BYTES = 256L * 1024
    private const val IDLE_STOP_MS = 15 * 60_000L
    private const val RETRY_GAP_MS = 20_000L
    const val ACTION_CANCEL = "com.example.taskprocessmanager.DL_CANCEL"
    const val EXTRA_ID = "id"
    const val CHANNEL = "downloads"
    const val FG_ID = 7300

    private val FLAGGED_EXT = setOf("apk", "apks", "xapk", "apkm", "sh", "bat", "cmd", "exe", "msi", "jar", "dex", "so", "scr", "vbs", "ps1")

    val root: File get() = File(AppFolders.root, ".downet")
    val dest: File get() = File(android.os.Environment.getExternalStorageDirectory(), "Download/Task Process Manager/Files")

    private class Job { val cancelled = AtomicBoolean(false) }
    private class FatalDl(msg: String) : Exception(msg)

    private val jobs = ConcurrentHashMap<String, Job>()
    val workers = Executors.newCachedThreadPool()
    @Volatile private var lastActivity = System.currentTimeMillis()

    // ---------- pengaturan ----------

    fun segments(ctx: Context): Int = ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE).getInt("seg", 10).coerceIn(1, 16)

    fun setSegments(ctx: Context, n: Int) {
        ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE).edit().putInt("seg", n.coerceIn(1, 16)).apply()
    }

    // ---------- nama ----------

    fun cleanName(n: String): String {
        var s = n.substringAfterLast('/').substringAfterLast('\\')
        s = s.replace(Regex("[\\p{Cntrl}<>:\"|?*]"), "_").trim().trimStart('.')
        if (s.length > 120) {
            val ext = s.substringAfterLast('.', "")
            s = s.take(100) + if (ext.isNotEmpty() && ext.length <= 10) ".$ext" else ""
        }
        return s.ifEmpty { "download" }
    }

    private fun uniqueTarget(dir: File, name: String): File {
        var t = File(dir, name)
        var n = 1
        val stem = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        while (t.exists()) {
            t = File(dir, "$stem ($n)$ext")
            n++
        }
        return t
    }

    private fun newId(): String {
        val r = SecureRandom()
        return java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString(r.nextInt(1 shl 20).toLong(), 36)
    }

    private fun readInfo(dir: File): JSONObject? = try {
        JSONObject(File(dir, "info.json").readText())
    } catch (e: Exception) {
        null
    }

    private fun writeInfo(dir: File, j: JSONObject) {
        try { File(dir, "info.json").writeText(j.toString()) } catch (e: Exception) { /* abaikan */ }
    }

    // ---------- permintaan ----------

    /** Antrekan unduhan https dari situs yang diizinkan. Mengembalikan id, atau null bila ditolak. */
    fun enqueue(ctx: Context, code: String, url: String, name: String, ua: String?, referer: String?, cookie: String?): String? {
        return try {
            if (!AppFolders.hasAccess() || !url.startsWith("https://")) return null
            if (PermStore.get(code, PermStore.DOWNLOAD) == null) return null
            val host = URL(url).host
            if (host.isNullOrEmpty() || !host.equals(PermStore.get(code, PermStore.INTERNET), ignoreCase = true)) return null
            val id = newId()
            val dir = File(root, id)
            if (!AppFolders.ensure(dir)) return null
            val clean = cleanName(name)
            val j = JSONObject().put("id", id).put("code", code).put("url", url).put("name", clean)
                .put("ua", ua.orEmpty()).put("ref", referer.orEmpty()).put("state", "queued").put("t", System.currentTimeMillis())
            if (!cookie.isNullOrEmpty()) j.put("ck", PermStore.sealB64(id, cookie) ?: "")
            writeInfo(dir, j)
            MiniEvents.major(code, "Unduhan diantrekan: $clean dari $host")
            TechLog.write("Unduhan diantrekan ($code): $clean dari $host")
            start(ctx)
            id
        } catch (e: Exception) {
            TechLog.write("Unduhan gagal diantrekan: ${e.message}")
            null
        }
    }

    /** File yang dibuat halaman sendiri (blob/data): lewat karantina yang sama, tanpa jaringan. */
    fun saveLocal(ctx: Context, code: String, name: String, bytes: ByteArray): Boolean {
        return try {
            if (!AppFolders.hasAccess() || PermStore.get(code, PermStore.DOWNLOAD) == null) return false
            if (bytes.size > MAX_FILE) return false
            val id = newId()
            val dir = File(root, id)
            if (!AppFolders.ensure(dir)) return false
            val merged = File(dir, "merged.crdwn")
            merged.writeBytes(bytes)
            val info = JSONObject().put("id", id).put("code", code).put("name", cleanName(name))
            val saved = finalizeFile(ctx, dir, info, merged, bytes.size.toLong())
            MiniEvents.major(code, "File dari halaman disimpan: ${saved.name} (${saved.length()} byte)")
            true
        } catch (e: Exception) {
            MiniEvents.major(code, "File dari halaman gagal disimpan: ${e.message}")
            false
        }
    }

    fun start(ctx: Context) {
        try {
            ctx.startForegroundService(Intent(ctx, DownloadService::class.java))
        } catch (e: Exception) {
            TechLog.write("Gagal memulai layanan unduhan: ${e.message}")
        }
    }

    /** Dipanggil saat TPM dibuka: unduhan yang belum selesai dilanjutkan otomatis. */
    fun resumePending(ctx: Context) {
        try {
            if (AppFolders.hasAccess() && pendingCount() > 0) start(ctx)
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun pendingCount(): Int = root.listFiles()?.count { it.isDirectory && File(it, "info.json").isFile } ?: 0

    fun activeCount(): Int = jobs.size

    fun shouldStop(): Boolean {
        if (activeCount() > 0) return false
        val p = pendingCount()
        return p == 0 || System.currentTimeMillis() - lastActivity > IDLE_STOP_MS
    }

    fun cancel(ctx: Context, id: String) {
        val job = jobs[id]
        if (job != null) {
            job.cancelled.set(true)
        } else {
            val dir = File(root, id)
            val code = readInfo(dir)?.optString("code").orEmpty()
            dir.deleteRecursively()
            nm(ctx).cancel(id.hashCode())
            if (code.isNotEmpty()) MiniEvents.major(code, "Unduhan dibatalkan")
        }
    }

    /** Bersihkan sisa unduhan yang tidak disentuh lebih dari 7 hari. */
    fun cleanup() {
        try {
            val now = System.currentTimeMillis()
            root.listFiles()?.filter { it.isDirectory && !jobs.containsKey(it.name) && now - it.lastModified() > 7 * 86_400_000L }
                ?.forEach { it.deleteRecursively() }
        } catch (e: Exception) {
            // abaikan
        }
    }

    // ---------- antrean ----------

    @Synchronized
    fun pump(ctx: Context) {
        if (!AppFolders.hasAccess()) return
        val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: return
        val app = ctx.applicationContext
        for (d in dirs) {
            if (jobs.size >= MAX_FILES) break
            val id = d.name
            if (jobs.containsKey(id)) continue
            val j = readInfo(d) ?: continue
            if (j.optString("state") == "paused" && System.currentTimeMillis() - j.optLong("fail") < RETRY_GAP_MS) continue
            val job = Job()
            jobs[id] = job
            lastActivity = System.currentTimeMillis()
            workers.execute {
                try {
                    runJob(app, id, job)
                } finally {
                    jobs.remove(id)
                    lastActivity = System.currentTimeMillis()
                }
            }
        }
    }

    // ---------- jaringan ----------

    private class Conn(val c: HttpURLConnection, val url: String)

    private fun open(info: JSONObject, cookie: String?, urlStr: String, range: String?): Conn {
        var u = urlStr
        val origHost = URL(info.optString("url")).host
        var hops = 0
        while (true) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.requestMethod = "GET"
            c.setRequestProperty("Accept-Encoding", "identity")
            info.optString("ua").takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("User-Agent", it) }
            info.optString("ref").takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Referer", it) }
            if (range != null) c.setRequestProperty("Range", range)
            if (!cookie.isNullOrEmpty() && URL(u).host.equals(origHost, ignoreCase = true)) c.setRequestProperty("Cookie", cookie)
            val code = c.responseCode
            if (code in 300..399 && code != 304) {
                val loc = c.getHeaderField("Location") ?: throw IOException("redirect tanpa tujuan")
                c.disconnect()
                val next = URL(URL(u), loc).toString()
                if (!next.startsWith("https://")) throw FatalDl("redirect bukan https")
                if (++hops > 5) throw FatalDl("terlalu banyak redirect")
                u = next
                continue
            }
            return Conn(c, u)
        }
    }

    private fun segFile(dir: File, idx: Int) = File(dir, "seg%02d.crdwn".format(idx + 1))

    private fun segment(info: JSONObject, cookie: String?, dir: File, idx: Int, n: Int, total: Long, ranges: Boolean, written: AtomicLong, job: Job) {
        val f = segFile(dir, idx)
        val chunk = if (ranges) total / n else 0L
        val start = if (ranges) idx * chunk else 0L
        val end = if (ranges) (if (idx == n - 1) total - 1 else start + chunk - 1) else total - 1
        val len = if (end >= start) end - start + 1 else -1L
        var attempt = 0
        while (!job.cancelled.get()) {
            var have = f.length()
            if (!ranges && have > 0) {
                written.addAndGet(-have)
                f.delete()
                have = 0
            }
            if (len >= 0 && have >= len) {
                if (have == len) return
                written.addAndGet(-have)
                f.delete()
                have = 0
            }
            try {
                val range = if (ranges) "bytes=${start + have}-$end" else null
                val cn = open(info, cookie, info.optString("final"), range)
                val code = cn.c.responseCode
                if (code in 400..499) throw FatalDl("HTTP $code")
                if ((ranges && code != 206) || (!ranges && code != 200)) throw IOException("HTTP $code")
                cn.c.inputStream.use { ins ->
                    FileOutputStream(f, true).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (job.cancelled.get()) return
                            val r = ins.read(buf)
                            if (r < 0) break
                            out.write(buf, 0, r)
                            if (written.addAndGet(r.toLong()) > MAX_FILE) throw FatalDl("melebihi batas ${MAX_FILE / 1024 / 1024} MB")
                        }
                    }
                }
                cn.c.disconnect()
                if (len >= 0 && f.length() < len) throw IOException("terputus")
                return
            } catch (e: IOException) {
                if (job.cancelled.get()) return
                attempt++
                if (attempt >= 5) throw e
                Thread.sleep(1500L * attempt)
            }
        }
    }

    // ---------- satu unduhan ----------

    private fun runJob(ctx: Context, id: String, job: Job) {
        val dir = File(root, id)
        val info = readInfo(dir) ?: return
        val code = info.optString("code")
        val name = info.optString("name")
        val cookie = info.optString("ck").takeIf { it.isNotEmpty() }?.let { PermStore.openB64(id, it) }
        info.put("state", "running")
        writeInfo(dir, info)
        try {
            if (!info.has("total")) {
                val cn = open(info, cookie, info.optString("url"), "bytes=0-0")
                val c = cn.c.responseCode
                if (c in 400..499) throw FatalDl("HTTP $c")
                var total = -1L
                var ranges = false
                if (c == 206) {
                    total = cn.c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1L
                    ranges = total > 0
                } else if (c == 200) {
                    total = cn.c.contentLengthLong
                } else {
                    throw IOException("HTTP $c")
                }
                cn.c.disconnect()
                if (total > MAX_FILE) throw FatalDl("terlalu besar (${total / 1024 / 1024} MB)")
                val n = if (ranges && total >= 2 * MIN_SEG_BYTES) minOf(segments(ctx).toLong(), total / MIN_SEG_BYTES).toInt().coerceAtLeast(1) else 1
                info.put("final", cn.url).put("total", total).put("ranges", ranges).put("n", n)
                writeInfo(dir, info)
                MiniEvents.major(code, "Unduhan mulai: $name (${if (total > 0) "${total / 1024} KB" else "ukuran tidak diketahui"}, $n segmen, resume=$ranges)")
            }
            val total = info.optLong("total", -1L)
            val ranges = info.optBoolean("ranges", false)
            val n = info.optInt("n", 1).coerceAtLeast(1)
            val written = AtomicLong((0 until n).sumOf { segFile(dir, it).length() })
            val pool = Executors.newFixedThreadPool(n)
            val futures = (0 until n).map { i -> pool.submit { segment(info, cookie, dir, i, n, total, ranges, written, job) } }
            var lastNotify = 0L
            while (futures.any { !it.isDone }) {
                Thread.sleep(300)
                lastActivity = System.currentTimeMillis()
                if (job.cancelled.get()) break
                if (lastActivity - lastNotify > 1000) {
                    lastNotify = lastActivity
                    notifyProgress(ctx, id, name, written.get(), total)
                }
            }
            pool.shutdown()
            if (job.cancelled.get()) {
                pool.shutdownNow()
                dir.deleteRecursively()
                nm(ctx).cancel(id.hashCode())
                MiniEvents.major(code, "Unduhan dibatalkan: $name")
                return
            }
            for (f in futures) {
                try {
                    f.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    throw e.cause ?: e
                }
            }
            // karantina: gabungkan lalu periksa
            val merged = File(dir, "merged.crdwn")
            merged.outputStream().use { out ->
                for (i in 0 until n) {
                    val s = segFile(dir, i)
                    s.inputStream().use { it.copyTo(out) }
                    s.delete()
                }
            }
            val saved = finalizeFile(ctx, dir, info, merged, total)
            val flagged = saved.extension.lowercase() in FLAGGED_EXT
            notifyDone(ctx, id, saved, flagged)
            MiniEvents.major(code, "Unduhan selesai: ${saved.name} (${saved.length()} byte)${if (flagged) " [jenis berisiko]" else ""}")
            TechLog.write("Unduhan selesai ($code): ${saved.name}")
        } catch (e: FatalDl) {
            dir.deleteRecursively()
            notifyText(ctx, id, name, ctx.getString(R.string.dl_failed, e.message ?: ""))
            MiniEvents.major(code, "Unduhan gagal: $name – ${e.message}")
        } catch (e: Exception) {
            // jaringan putus dan semacamnya: simpan, lanjut otomatis nanti
            info.put("state", "paused").put("fail", System.currentTimeMillis())
            writeInfo(dir, info)
            notifyText(ctx, id, name, ctx.getString(R.string.dl_paused))
            MiniEvents.major(code, "Unduhan terputus: $name – ${e.message}")
        }
    }

    /** Periksa file karantina lalu pindahkan ke folder Download. Mengembalikan file hasil. */
    private fun finalizeFile(ctx: Context, dir: File, info: JSONObject, file: File, expected: Long): File {
        if (expected > 0 && file.length() != expected) throw FatalDl("ukuran tidak cocok")
        if (file.length() > MAX_FILE) throw FatalDl("terlalu besar")
        // Tiap Mini Aplikasi punya subfolder sendiri: Files/<Kode>/ (aplikasi lain tidak bisa membacanya)
        val owner = info.optString("code").filter { it.isLetterOrDigit() }
        val outDir = if (owner.isNotEmpty()) File(dest, owner) else dest
        if (!AppFolders.ensure(outDir)) throw FatalDl("folder tujuan tidak bisa dibuat")
        val target = uniqueTarget(outDir, cleanName(info.optString("name")))
        if (!file.renameTo(target)) {
            file.copyTo(target)
            file.delete()
        }
        dir.deleteRecursively()
        return target
    }

    // ---------- notifikasi ----------

    private fun nm(ctx: Context) = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun ensureChannel(ctx: Context) {
        val m = nm(ctx)
        if (m.getNotificationChannel(CHANNEL) == null) {
            m.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.dl_channel), NotificationManager.IMPORTANCE_LOW))
        }
    }

    fun foregroundNotification(ctx: Context): Notification {
        ensureChannel(ctx)
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_opt_tpm)
            .setContentTitle(ctx.getString(R.string.dl_fg))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun cancelAction(ctx: Context, id: String): NotificationCompat.Action {
        val pi = PendingIntent.getService(
            ctx, id.hashCode(),
            Intent(ctx, DownloadService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Action(0, ctx.getString(R.string.dl_cancel), pi)
    }

    private fun notifyProgress(ctx: Context, id: String, name: String, done: Long, total: Long) {
        try {
            ensureChannel(ctx)
            val b = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_opt_tpm)
                .setContentTitle(name)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(cancelAction(ctx, id))
            if (total > 0) {
                val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                b.setProgress(100, pct, false).setContentText("$pct%")
            } else {
                b.setProgress(0, 0, true).setContentText(android.text.format.Formatter.formatShortFileSize(ctx, done))
            }
            nm(ctx).notify(id.hashCode(), b.build())
        } catch (e: Exception) {
            // abaikan
        }
    }

    private fun notifyText(ctx: Context, id: String, name: String, text: String) {
        try {
            ensureChannel(ctx)
            nm(ctx).notify(
                id.hashCode(),
                NotificationCompat.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.ic_opt_tpm)
                    .setContentTitle(name)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .build(),
            )
        } catch (e: Exception) {
            // abaikan
        }
    }

    private fun notifyDone(ctx: Context, id: String, file: File, flagged: Boolean) {
        try {
            ensureChannel(ctx)
            val b = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_opt_tpm)
                .setContentTitle(file.name)
                .setContentText(ctx.getString(if (flagged) R.string.dl_flagged else R.string.dl_done))
                .setAutoCancel(true)
            if (!flagged) {
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                val pi = PendingIntent.getActivity(ctx, id.hashCode(), view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                b.addAction(0, ctx.getString(R.string.dl_open), pi)
            }
            nm(ctx).notify(id.hashCode(), b.build())
        } catch (e: Exception) {
            // abaikan
        }
    }
}

/** Layanan foreground (dataSync) yang menjalankan antrean unduhan; berhenti sendiri saat tidak ada pekerjaan. */
class DownloadService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var cb: ConnectivityManager.NetworkCallback? = null
    @Volatile private var ticking = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            val c = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Downloader.workers.execute { Downloader.pump(applicationContext) }
                }
            }
            cm.registerDefaultNetworkCallback(c)
            cb = c
        } catch (e: Exception) {
            // tanpa pemantau jaringan, antrean tetap dicoba berkala
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            Downloader.workers.execute {
                Downloader.pump(applicationContext)
                if (Downloader.shouldStop()) {
                    ticking = false
                    h.post {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                } else {
                    h.postDelayed(this, 3000)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(Downloader.FG_ID, Downloader.foregroundNotification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent?.action == Downloader.ACTION_CANCEL) {
            intent.getStringExtra(Downloader.EXTRA_ID)?.let { id -> Downloader.workers.execute { Downloader.cancel(applicationContext, id) } }
        }
        if (!ticking) {
            ticking = true
            h.post(tick)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        try { cb?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } } catch (e: Exception) { /* abaikan */ }
        super.onDestroy()
    }
}
