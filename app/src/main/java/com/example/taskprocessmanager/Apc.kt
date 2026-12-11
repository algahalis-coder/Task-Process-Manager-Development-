package com.example.taskprocessmanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.core.app.NotificationCompat
import java.io.File
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

/**
 * APC (App Policies Connections / Kebijakan Koneksi Aplikasi).
 * Mengatur aplikasi mana yang boleh mengirim ke / menerima dari sebuah Mini Aplikasi.
 * Hanya pertukaran DATA (teks, tautan, file). Tidak ada jalur perintah sistem, tidak ada Shizuku/ADB.
 * Kebijakan disimpan terenkripsi: .lib32/.permission/Policy_APC.<Kode>.html.piv
 */
object Apc {
    const val TEXT = "text"
    const val LINK = "link"
    const val FILE = "file"
    val TYPES = listOf(TEXT, LINK, FILE)
    const val IN = "in"
    const val OUT = "out"
    const val BOTH = "both"

    /** Penanda untuk Task Process Manager sendiri (selalu satu aplikasi, pengirimnya pasti). */
    const val TPM = "@tpm"

    const val CODE_TTL_MS = 2 * 60_000L
    private const val LOCK_MS = 10 * 60_000L
    private const val REQ_TTL_MS = 10 * 60_000L
    const val CHANNEL = "apc_request"

    class Conn(val pkg: String, val label: String, val dir: String, val types: Set<String>)

    fun policyName(code: String) = "Policy_APC.$code.html.piv"

    // ---------- kebijakan ----------

    private fun defaultConns() = listOf(Conn(TPM, "Task Process Manager", BOTH, TYPES.toSet()))

    private fun parse(j: JSONObject): List<Conn> {
        val a = j.optJSONArray("conns") ?: return emptyList()
        val out = ArrayList<Conn>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val ts = HashSet<String>()
            val ta = o.optJSONArray("types")
            if (ta != null) for (k in 0 until ta.length()) ta.optString(k).takeIf { it in TYPES }?.let { ts.add(it) }
            val d = o.optString("dir")
            if (o.optString("pkg").isEmpty() || d !in listOf(IN, OUT, BOTH)) continue
            out.add(Conn(o.optString("pkg"), o.optString("label"), d, ts))
        }
        return out
    }

    private fun write(code: String, conns: List<Conn>): Boolean {
        val a = JSONArray()
        for (c in conns) {
            a.put(
                JSONObject().put("pkg", c.pkg).put("label", c.label).put("dir", c.dir)
                    .put("types", JSONArray(c.types.toList())),
            )
        }
        val j = JSONObject().put("code", code).put("conns", a)
        return PermStore.writeRaw(policyName(code), j)
    }

    /** Pastikan berkas kebijakan ada dan sah; kalau belum / rusak, dibuat dengan bawaan (hanya TPM). */
    fun ensure(code: String) {
        val j = PermStore.readRaw(policyName(code))
        if (j == null || j.optString("code") != code) write(code, defaultConns())
    }

    fun conns(code: String): List<Conn> {
        val j = PermStore.readRaw(policyName(code))
        return if (j == null || j.optString("code") != code) defaultConns() else parse(j)
    }

    fun addConn(code: String, c: Conn): Boolean {
        val list = conns(code).filter { it.pkg != c.pkg } + c
        MiniEvents.major(code, "APC: koneksi ke ${c.pkg} disimpan (${c.dir}, ${c.types.joinToString(",")})")
        return write(code, list)
    }

    fun removeConn(code: String, pkg: String): Boolean {
        MiniEvents.major(code, "APC: koneksi ke $pkg dicabut")
        return write(code, conns(code).filter { it.pkg != pkg })
    }

    fun files(code: String): List<File> = File(PermStore.dir, policyName(code)).takeIf { it.isFile }?.let { listOf(it) } ?: emptyList()

    private fun norm(ctx: Context, pkg: String) = if (pkg == TPM) ctx.packageName else pkg

    /** Boleh? arah "in" = aplikasi pkg mengirim ke Mini Aplikasi, "out" = Mini Aplikasi mengirim ke pkg. */
    fun allowed(ctx: Context, code: String, pkg: String?, dir: String, type: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        val c = conns(code).firstOrNull { norm(ctx, it.pkg) == pkg } ?: return false
        if (!(c.dir == BOTH || c.dir == dir)) return false
        return type == null || type in c.types
    }

    // ---------- TaskCode ----------

    private fun stateFile(ctx: Context) = File(ctx.filesDir, "apc_state.json")
    private fun reqFile(ctx: Context) = File(ctx.filesDir, "apc_req.json")

    private fun readState(ctx: Context): JSONObject = try {
        JSONObject(stateFile(ctx).readText())
    } catch (e: Exception) {
        JSONObject()
    }

    private fun writeState(ctx: Context, j: JSONObject) {
        try { stateFile(ctx).writeText(j.toString()) } catch (e: Exception) { /* abaikan */ }
    }

    /** Buat TaskCode baru (menggantikan yang lama). Berlaku 2 menit, sekali pakai. Mengembalikan (kode, waktu kedaluwarsa). */
    @Synchronized
    fun newCode(ctx: Context): Pair<String, Long> {
        val r = SecureRandom()
        fun d(n: Int) = (1..n).map { r.nextInt(10) }.joinToString("")
        val code = "TC-${d(3)}-${d(3)}"
        val exp = System.currentTimeMillis() + CODE_TTL_MS
        val st = readState(ctx)
        writeState(ctx, st.put("code", code).put("exp", exp).put("fails", 0))
        TechLog.write("APC: TaskCode dibuat")
        return code to exp
    }

    fun cancelCode(ctx: Context) {
        writeState(ctx, readState(ctx).put("code", "").put("exp", 0))
    }

    enum class Redeem { OK, WRONG, EXPIRED, LOCKED, NONE }

    /** Dipanggil dari Mini Aplikasi (dialog bawaan, bukan HTML). Kode benar -> kirim notifikasi untuk TPM. */
    @Synchronized
    fun redeem(ctx: Context, input: String, miniCode: String): Redeem {
        val now = System.currentTimeMillis()
        val st = readState(ctx)
        if (st.optLong("lock") > now) {
            TechLog.write("APC: percobaan ditolak (terkunci) dari aplikasi mini $miniCode")
            return Redeem.LOCKED
        }
        val code = st.optString("code")
        if (code.isEmpty()) return Redeem.NONE
        if (st.optLong("exp") < now) {
            writeState(ctx, st.put("code", ""))
            return Redeem.EXPIRED
        }
        val given = input.trim().uppercase().replace(" ", "")
        val want = code.uppercase()
        val ok = given == want || given == want.replace("-", "")
        if (!ok) {
            val f = st.optInt("fails") + 1
            st.put("fails", f)
            MiniEvents.minor(miniCode, "APC: TaskCode salah ($f)")
            if (f >= 3) {
                st.put("lock", now + LOCK_MS).put("fails", 0).put("code", "")
                TechLog.write("APC: 3 kali salah, dikunci 10 menit")
                MiniEvents.major(miniCode, "APC: 3 kali salah, dikunci 10 menit")
            }
            writeState(ctx, st)
            return if (f >= 3) Redeem.LOCKED else Redeem.WRONG
        }
        writeState(ctx, st.put("code", "").put("exp", 0).put("fails", 0))
        val id = java.lang.Long.toString(now, 36) + java.lang.Long.toString(SecureRandom().nextInt(1 shl 20).toLong(), 36)
        addReq(ctx, id, miniCode, now)
        notifyRequest(ctx, id, miniCode)
        TechLog.write("APC: TaskCode dipakai aplikasi mini $miniCode, menunggu persetujuan di TPM")
        MiniEvents.major(miniCode, "APC: TaskCode dipakai, menunggu persetujuan di TPM")
        return Redeem.OK
    }

    class Req(val id: String, val mini: String, val ts: Long)

    private fun readReqs(ctx: Context): MutableList<Req> {
        val out = ArrayList<Req>()
        try {
            val a = JSONArray(reqFile(ctx).readText())
            val now = System.currentTimeMillis()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (now - o.getLong("ts") < REQ_TTL_MS) out.add(Req(o.getString("id"), o.getString("mini"), o.getLong("ts")))
            }
        } catch (e: Exception) {
            // kosong
        }
        return out
    }

    private fun saveReqs(ctx: Context, list: List<Req>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("mini", it.mini).put("ts", it.ts)) }
        try { reqFile(ctx).writeText(a.toString()) } catch (e: Exception) { /* abaikan */ }
    }

    @Synchronized
    private fun addReq(ctx: Context, id: String, mini: String, ts: Long) {
        saveReqs(ctx, readReqs(ctx) + Req(id, mini, ts))
    }

    @Synchronized
    fun request(ctx: Context, id: String): Req? = readReqs(ctx).firstOrNull { it.id == id }

    @Synchronized
    fun resolveReq(ctx: Context, id: String) {
        saveReqs(ctx, readReqs(ctx).filter { it.id != id })
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id.hashCode())
    }

    @Synchronized
    fun firstRequest(ctx: Context): Req? = readReqs(ctx).firstOrNull()

    private fun notifyRequest(ctx: Context, id: String, miniCode: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, ctx.getString(R.string.apc_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                        enableVibration(true)
                    },
                )
            }
            val open = Intent(ctx, MainActivity::class.java)
                .putExtra(EXTRA_REQ, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = PendingIntent.getActivity(
                ctx, id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val name = MiniApps.get(miniCode)?.name ?: miniCode
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_opt_tpm)
                .setContentTitle(ctx.getString(R.string.apc_notif_title))
                .setContentText(ctx.getString(R.string.apc_notif_text, name))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(id.hashCode(), n)
        } catch (e: Exception) {
            TechLog.write("APC: gagal menampilkan notifikasi: ${e.message}")
        }
    }

    const val EXTRA_REQ = "apc_req"

    // ---------- Kotak masuk (di penyimpanan pribadi aplikasi, bukan folder bersama) ----------

    private const val MAX_ITEMS = 50
    private const val MAX_FILE = 10L * 1024 * 1024
    private const val MAX_TOTAL = 30L * 1024 * 1024
    private const val MAX_TEXT = 200_000

    private fun inboxDir(ctx: Context, code: String) = File(File(ctx.filesDir, "apc_inbox"), code)

    private fun safeName(n: String) = n.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifEmpty { "file" }

    /** Simpan kiriman. Mengembalikan id, atau null bila ditolak (terlalu besar / penuh). */
    @Synchronized
    fun inboxAdd(ctx: Context, code: String, from: String, type: String, text: String?, uri: Uri?): String? {
        return try {
            val dir = inboxDir(ctx, code)
            dir.mkdirs()
            prune(dir)
            val id = java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString(SecureRandom().nextInt(1 shl 16).toLong(), 36)
            val j = JSONObject().put("id", id).put("from", from).put("type", type).put("ts", System.currentTimeMillis())
            if (type == FILE) {
                if (uri == null) return null
                val name = safeName(uri.lastPathSegment?.substringAfterLast('/') ?: "file")
                val fdir = File(dir, "files").apply { mkdirs() }
                val dest = File(fdir, "${id}_$name")
                var size = 0L
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            size += n
                            if (size > MAX_FILE) { dest.delete(); TechLog.write("APC: file terlalu besar, ditolak"); return null }
                            out.write(buf, 0, n)
                        }
                    }
                } ?: return null
                if (totalSize(dir) > MAX_TOTAL) { dest.delete(); TechLog.write("APC: kotak masuk penuh, ditolak"); return null }
                j.put("name", name).put("size", size).put("file", dest.name)
            } else {
                j.put("text", (text ?: "").take(MAX_TEXT))
            }
            File(dir, "$id.json").writeText(j.toString())
            MiniEvents.major(code, "APC: kiriman $type dari $from diterima")
            id
        } catch (e: Exception) {
            TechLog.write("APC: gagal menyimpan kiriman: ${e.message}")
            null
        }
    }

    private fun totalSize(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun prune(dir: File) {
        val items = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return
        val over = items.size - (MAX_ITEMS - 1)
        if (over > 0) items.take(over).forEach { removeItem(dir, it.name.removeSuffix(".json")) }
    }

    private fun removeItem(dir: File, id: String) {
        try {
            val f = File(dir, "$id.json")
            val fn = try { JSONObject(f.readText()).optString("file") } catch (e: Exception) { "" }
            if (fn.isNotEmpty()) File(File(dir, "files"), fn).delete()
            f.delete()
        } catch (e: Exception) {
            // abaikan
        }
    }

    private val idOk = Regex("[a-z0-9]{1,24}")

    /** Daftar kiriman (tanpa isi file) sebagai JSON array. Isi nama aplikasi pengirim agar mudah dibaca. */
    fun inboxList(ctx: Context, code: String): String {
        val a = JSONArray()
        try {
            inboxDir(ctx, code).listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
                val j = JSONObject(f.readText())
                j.remove("file")
                val from = j.optString("from")
                j.put("fromLabel", conns(code).firstOrNull { norm(ctx, it.pkg) == from }?.label?.ifEmpty { null } ?: from)
                a.put(j)
            }
        } catch (e: Exception) {
            // kosong
        }
        return a.toString()
    }

    fun inboxStamp(ctx: Context, code: String): Long = inboxDir(ctx, code).lastModified()

    fun inboxRemove(ctx: Context, code: String, id: String): Boolean {
        if (!idOk.matches(id)) return false
        removeItem(inboxDir(ctx, code), id)
        return true
    }

    fun inboxFileBase64(ctx: Context, code: String, id: String): String? = try {
        if (!idOk.matches(id)) null
        else {
            val dir = inboxDir(ctx, code)
            val fn = JSONObject(File(dir, "$id.json").readText()).optString("file")
            val f = File(File(dir, "files"), fn)
            if (fn.isEmpty() || !f.isFile || f.length() > MAX_FILE) null
            else Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        }
    } catch (e: Exception) {
        null
    }

    fun purge(ctx: Context, code: String) {
        try { inboxDir(ctx, code).deleteRecursively() } catch (e: Exception) { /* abaikan */ }
    }

    // ---------- jenis data ----------

    private val urlRe = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)
    fun textType(s: String) = if (urlRe.matches(s.trim())) LINK else TEXT
}
