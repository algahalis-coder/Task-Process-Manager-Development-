package com.example.taskprocessmanager

import android.content.Context
import org.json.JSONObject

/**
 * Menyimpan nama label buatan pengguna. Kuncinya adalah nama paket (untuk aplikasi yang dikenali)
 * atau nama proses (untuk proses lain), bukan PID, jadi tetap berlaku setelah proses dimulai ulang.
 */
class LabelStore(context: Context) {

    private val prefs = context.getSharedPreferences("labels", Context.MODE_PRIVATE)

    fun load(): Map<String, String> {
        val raw = prefs.getString("map", null) ?: return emptyMap()
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { o.getString(it) }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun save(map: Map<String, String>) {
        prefs.edit().putString("map", JSONObject(map).toString()).apply()
    }
}
