package com.example.taskprocessmanager

import android.content.Context

data class AppSettings(
    /** Jeda pembaruan data dalam milidetik (1000, 2000, atau 5000). */
    val intervalMs: Long = 2000L,
    /** 0 = ikuti sistem, 1 = terang, 2 = gelap. */
    val themeMode: Int = 0,
    val logEnabled: Boolean = true,
    /** "" = ikuti bahasa sistem, "en" = English, "id" = Indonesia. */
    val language: String = "",
    /** 0 = Pohon Aplikasi (bawaan), 1 = Pohon Asli (PPID sungguhan). */
    val treeMode: Int = 0,
)

class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): AppSettings = AppSettings(
        intervalMs = prefs.getLong("interval", 2000L),
        themeMode = prefs.getInt("theme", 0),
        logEnabled = prefs.getBoolean("log", true),
        language = prefs.getString("language", "") ?: "",
        treeMode = prefs.getInt("tree_mode", 0),
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putLong("interval", s.intervalMs)
            .putInt("theme", s.themeMode)
            .putBoolean("log", s.logEnabled)
            .putString("language", s.language)
            .putInt("tree_mode", s.treeMode)
            .apply()
    }
}
