package com.example.taskprocessmanager

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/**
 * Izin Aplikasi Mini, disimpan terenkripsi (AES-256-GCM, kunci di Android Keystore) sebagai berkas .piv
 * di .lib32/.permission/. Berkas rusak, diubah, atau disalin ke aplikasi lain dianggap TIDAK ADA izin.
 * Tidak ada jenis izin Shizuku/ADB.
 */
object PermStore {
    const val INTERNET = "Internet"
    const val STORAGE = "Storage"
    const val ALLOWED_FILE = "AllowedFile"
    const val DOWNLOAD = "Download"
    const val NOTIFY = "Notify"
    const val NOTIFY_STICKY = "NotifySticky"
    const val SYSINFO = "SysInfo"
    const val MABAR = "Mabar"
    const val LOCATION = "Location"
    const val CAMERA = "Camera"
    const val VIBRATE = "Vibrate"
    val TYPES = listOf(INTERNET, STORAGE, ALLOWED_FILE, DOWNLOAD, NOTIFY, NOTIFY_STICKY, SYSINFO, MABAR, LOCATION, CAMERA, VIBRATE)

    private const val ALIAS = "tpm_piv_key"
    private val MAGIC = byteArrayOf('P'.code.toByte(), 'I'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())

    val dir: File get() = File(AppFolders.lib, ".permission")

    fun fileName(code: String, type: String) = "Access_$type.$code.html.piv"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        synchronized(this) {
            (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            g.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return g.generateKey()
        }
    }

    private fun seal(name: String, plain: ByteArray): ByteArray {
        // Keystore membuat IV sendiri (IV dari luar ditolak pada kunci yang IV-nya acak)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(name.toByteArray())
        val ct = c.doFinal(plain)
        val iv = c.iv
        if (iv.size != 12) throw IllegalStateException("IV tidak 12 byte")
        return MAGIC + iv + ct
    }

    private fun open(name: String, data: ByteArray): ByteArray? {
        if (data.size < 4 + 12 + 16 || !data.copyOfRange(0, 4).contentEquals(MAGIC)) return null
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(4, 16)))
        c.updateAAD(name.toByteArray())
        return c.doFinal(data, 16, data.size - 16)
    }

    /** Satu baris terenkripsi (base64) untuk berkas kejadian; AAD = nama berkas. */
    fun sealB64(aad: String, text: String): String? = try {
        android.util.Base64.encodeToString(seal(aad, text.toByteArray()), android.util.Base64.NO_WRAP)
    } catch (e: Exception) {
        null
    }

    fun openB64(aad: String, line: String): String? {
        return try {
            val plain = open(aad, android.util.Base64.decode(line.trim(), android.util.Base64.NO_WRAP)) ?: return null
            String(plain)
        } catch (e: Exception) {
            null
        }
    }

    /** Tulis / baca berkas .piv bebas (dipakai Kebijakan Koneksi Aplikasi). Terenkripsi sama seperti izin. */
    fun writeRaw(name: String, json: JSONObject): Boolean = try {
        if (!AppFolders.ensure(dir)) false
        else { File(dir, name).writeBytes(seal(name, json.toString().toByteArray())); true }
    } catch (e: Exception) {
        TechLog.write("Gagal menyimpan $name: ${e.message}")
        false
    }

    fun readRaw(name: String): JSONObject? {
        return try {
            val f = File(dir, name)
            if (!AppFolders.hasAccess() || !f.isFile || f.length() > 65536) return null
            val plain = open(name, f.readBytes()) ?: return null
            JSONObject(String(plain))
        } catch (e: Exception) {
            null
        }
    }

    /** Nilai izin (untuk Internet: nama situs), atau null bila tidak ada / tidak sah. */
    fun get(code: String, type: String): String? {
        return try {
            if (!AppFolders.hasAccess()) return null
            val name = fileName(code, type)
            val f = File(dir, name)
            if (!f.isFile || f.length() > 4096) return null
            val j = JSONObject(String(open(name, f.readBytes()) ?: return null))
            if (j.optString("code") != code || j.optString("type") != type) null else j.optString("value").ifEmpty { null }
        } catch (e: Exception) {
            null
        }
    }

    fun grant(code: String, type: String, value: String): Boolean {
        return try {
            if (!AppFolders.ensure(dir)) return false
            val name = fileName(code, type)
            val j = JSONObject().put("code", code).put("type", type).put("value", value)
            File(dir, name).writeBytes(seal(name, j.toString().toByteArray()))
            if (value.isNotEmpty()) {
                TechLog.write("Izin $type diberikan ke aplikasi mini $code")
                MiniEvents.major(code, "Izin $type diberikan")
            }
            true
        } catch (e: Exception) {
            TechLog.write("Gagal menyimpan izin: ${e.message}")
            false
        }
    }

    /** Mencabut = menulis ulang berkas dengan isi "belum ada izin"; berkasnya tetap ada. */
    fun revoke(code: String, type: String) {
        grant(code, type, "")
        TechLog.write("Izin $type dicabut dari aplikasi mini $code")
        MiniEvents.major(code, "Izin $type dicabut")
    }

    private fun valid(code: String, type: String): Boolean {
        return try {
            val name = fileName(code, type)
            val f = File(dir, name)
            if (!f.isFile || f.length() > 4096) return false
            val j = JSONObject(String(open(name, f.readBytes()) ?: return false))
            j.optString("code") == code && j.optString("type") == type
        } catch (e: Exception) {
            false
        }
    }

    /** Izin Media lama digabung ke AllowedFile: izin yang sudah diberikan ikut pindah. */
    private fun migrateMedia(code: String) {
        try {
            val name = "Access_Media.$code.html.piv"
            val f = File(dir, name)
            if (!f.isFile) return
            val granted = try {
                val j = JSONObject(String(open(name, f.readBytes()) ?: ByteArray(0)))
                j.optString("code") == code && j.optString("value").isNotEmpty()
            } catch (e: Exception) {
                false
            }
            if (granted && get(code, ALLOWED_FILE) == null) grant(code, ALLOWED_FILE, "1")
            f.delete()
        } catch (e: Exception) {
            // dicoba lagi lain waktu
        }
    }

    /** Pastikan ketiga berkas ada dan sah. Yang hilang, rusak, atau diubah dibuat ulang sebagai "tanpa izin". */
    fun ensureFiles(code: String) {
        if (!AppFolders.ensure(dir)) return
        migrateMedia(code)
        for (t in TYPES) if (!valid(code, t)) grant(code, t, "")
    }

    fun granted(code: String): Map<String, String> =
        TYPES.mapNotNull { t -> get(code, t)?.let { t to it } }.toMap()

    fun files(code: String): List<File> =
        TYPES.map { File(dir, fileName(code, it)) }.filter { it.isFile }
}
