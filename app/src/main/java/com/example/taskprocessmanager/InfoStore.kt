package com.example.taskprocessmanager

import android.content.Context
import org.json.JSONObject

/** Catatan "Informasi" buatan pengguna: kunci (paket atau nama proses) ke teks catatan. */
class InfoStore(context: Context) {

    private val prefs = context.getSharedPreferences("info_notes", Context.MODE_PRIVATE)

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
