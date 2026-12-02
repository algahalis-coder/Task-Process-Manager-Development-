package com.example.taskprocessmanager

import android.content.Context
import org.json.JSONObject

/** Mode per aplikasi (kunci = nama paket). Mode Normal tidak disimpan. */
object Modes {
    const val NORMAL = 0
    const val EFFICIENCY = 1
    const val SLEEPING = 2
    const val FROZEN = 3
    const val FREE = 4

    /** Urutan tampil di dialog Mode. */
    val all = listOf(EFFICIENCY, SLEEPING, FROZEN, FREE, NORMAL)

    fun nameRes(mode: Int): Int = when (mode) {
        EFFICIENCY -> R.string.mode_efficiency
        SLEEPING -> R.string.mode_sleeping
        FROZEN -> R.string.mode_frozen
        FREE -> R.string.mode_free
        else -> R.string.mode_normal
    }

    fun shortRes(mode: Int): Int = when (mode) {
        EFFICIENCY -> R.string.mode_short_efficiency
        SLEEPING -> R.string.mode_short_sleeping
        FROZEN -> R.string.mode_short_frozen
        FREE -> R.string.mode_short_free
        else -> R.string.mode_short_normal
    }

    fun descRes(mode: Int): Int = when (mode) {
        EFFICIENCY -> R.string.mode_desc_efficiency
        SLEEPING -> R.string.mode_desc_sleeping
        FROZEN -> R.string.mode_desc_frozen
        FREE -> R.string.mode_desc_free
        else -> R.string.mode_desc_normal
    }

    fun confirmRes(mode: Int): Int = when (mode) {
        EFFICIENCY -> R.string.mode_confirm_efficiency
        SLEEPING -> R.string.mode_confirm_sleeping
        FROZEN -> R.string.mode_confirm_frozen
        FREE -> R.string.mode_confirm_free
        else -> R.string.mode_confirm_normal
    }
}

class ModeStore(context: Context) {

    private val prefs = context.getSharedPreferences("modes", Context.MODE_PRIVATE)

    fun load(): Map<String, Int> {
        val raw = prefs.getString("map", null) ?: return emptyMap()
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { o.getInt(it) }.filterValues { it != Modes.NORMAL }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun save(map: Map<String, Int>) {
        prefs.edit().putString("map", JSONObject(map.filterValues { it != Modes.NORMAL }).toString()).apply()
    }
}
