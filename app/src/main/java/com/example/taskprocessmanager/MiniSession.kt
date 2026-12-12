package com.example.taskprocessmanager

import java.io.File
import org.json.JSONObject

/**
 * Pulihkan Sesi Aplikasi: seperti Chrome setelah ditutup paksa. Setiap Mini Aplikasi menulis penanda "sedang berjalan"
 * saat dibuka dan menghapusnya saat ditutup dengan benar. Kalau penanda masih ada saat dibuka lagi, sesi sebelumnya
 * tertutup tidak wajar, dan pengguna ditawari memulihkannya. Berkas: Resource/Session/state.json (sesi milik aplikasi itu saja).
 */
object MiniSession {
    private const val MAX_DATA = 256 * 1024

    class Prev(val abnormal: Boolean, val time: Long, val url: String, val data: String)

    private val live = HashSet<String>() // aplikasi yang masih berjalan di proses ini (mis. activity dibuat ulang)

    private fun file(code: String) = File(File(MiniApps.resourceDir(code), "Session"), "state.json")

    @Synchronized
    private fun read(code: String): JSONObject = try {
        JSONObject(file(code).readText())
    } catch (e: Exception) {
        JSONObject()
    }

    @Synchronized
    private fun write(code: String, j: JSONObject) {
        try {
            val f = file(code)
            if (!AppFolders.ensure(f.parentFile!!)) return
            val tmp = File(f.parentFile, "state.json.tmp")
            tmp.writeText(j.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(j.toString())
                tmp.delete()
            }
        } catch (e: Exception) {
            TechLog.write("Gagal menulis sesi $code: ${e.message}")
        }
    }

    fun enabled(code: String) = MiniApps.prefBool(code, "restore", true)

    fun setEnabled(code: String, on: Boolean) {
        MiniApps.setPrefBool(code, "restore", on)
        if (!on) synchronized(this) { live.remove(code); file(code).delete() }
    }

    /** Dipanggil saat aplikasi dibuka. Mengembalikan keadaan sesi sebelumnya dan menandai sesi baru sedang berjalan. */
    @Synchronized
    fun begin(code: String): Prev {
        val j = read(code)
        val abnormal = j.optBoolean("running", false) && code !in live
        val prev = Prev(abnormal, j.optLong("time"), j.optString("url"), j.optString("data"))
        live.add(code)
        j.put("running", true).put("time", System.currentTimeMillis())
        write(code, j)
        return prev
    }

    /** Ditutup dengan benar. Data sesi yang disimpan halaman tetap ada. */
    @Synchronized
    fun markClean(code: String) {
        live.remove(code)
        val f = file(code)
        if (!f.isFile) return
        val j = read(code)
        j.put("running", false).put("url", "")
        write(code, j)
    }

    /** "Mulai Baru": buang data dan alamat sesi sebelumnya. */
    @Synchronized
    fun discard(code: String) {
        val j = read(code)
        j.put("url", "").put("data", "")
        write(code, j)
    }

    @Synchronized
    fun setUrl(code: String, url: String) {
        val j = read(code)
        if (j.optString("url") == url) return
        j.put("url", url)
        write(code, j)
    }

    /** Disimpan oleh halaman (TPM.SaveRestoreSessions). */
    @Synchronized
    fun saveData(code: String, text: String): Boolean {
        if (text.length > MAX_DATA) return false
        val j = read(code)
        j.put("data", text)
        write(code, j)
        return true
    }

    fun loadData(code: String): String = read(code).optString("data")
}
