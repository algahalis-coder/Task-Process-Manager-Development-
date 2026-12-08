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
    /** Kunci Aplikasi: mati secara bawaan. */
    val lockEnabled: Boolean = false,
    /** 0 = kunci layar / sidik jari HP, 1 = PIN milik aplikasi. */
    val lockSource: Int = 0,
    val lockOpen: Boolean = true,
    val lockMode: Boolean = true,
    val lockTree: Boolean = true,
    val lockSystem: Boolean = true,
    val lockFolder: Boolean = true,
    /** Kolom Baca/Tulis disk per proses. */
    val colDisk: Boolean = true,
    /** Kolom Unduh/Unggah per aplikasi (eksperimental, lebih berat). */
    val colNet: Boolean = false,
    /** Meteran level suara di tab Audio (butuh izin Rekam Audio). */
    val audioLevel: Boolean = false,
    /** Layanan latar depan yang menjaga sambungan ke Shizuku. */
    val keepAlive: Boolean = true,
    /** Kolom PSS (opsional, lebih berat). */
    val colPss: Boolean = false,
    /** Mode Lite: lebih hemat. Pilihan lain di atas disimpan dan kembali saat pindah ke Biasa. */
    val lite: Boolean = false,
    /** Tampilkan nama asli proses, abaikan deskripsi dari kamus. */
    val showOriginal: Boolean = false,
) {
    val effDisk: Boolean get() = colDisk && !lite
    val effNet: Boolean get() = colNet && !lite
    val effPss: Boolean get() = colPss && !lite
    val effAudioLevel: Boolean get() = audioLevel && !lite
    val effInterval: Long get() = if (lite) LITE_INTERVAL_MS else intervalMs
}

const val LITE_INTERVAL_MS = 3000L

class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): AppSettings = AppSettings(
        intervalMs = prefs.getLong("interval", 2000L),
        themeMode = prefs.getInt("theme", 0),
        logEnabled = prefs.getBoolean("log", true),
        language = prefs.getString("language", "") ?: "",
        treeMode = prefs.getInt("tree_mode", 0),
        lockEnabled = prefs.getBoolean("lock_enabled", false),
        lockSource = prefs.getInt("lock_source", 0),
        lockOpen = prefs.getBoolean("lock_open", true),
        lockMode = prefs.getBoolean("lock_mode", true),
        lockTree = prefs.getBoolean("lock_tree", true),
        lockSystem = prefs.getBoolean("lock_system", true),
        lockFolder = prefs.getBoolean("lock_folder", true),
        colDisk = prefs.getBoolean("col_disk", true),
        colNet = prefs.getBoolean("col_net", false),
        audioLevel = prefs.getBoolean("audio_level", false),
        keepAlive = prefs.getBoolean("keep_alive", true),
        colPss = prefs.getBoolean("col_pss", false),
        lite = prefs.getBoolean("lite", false),
        showOriginal = prefs.getBoolean("show_original", false),
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putLong("interval", s.intervalMs)
            .putInt("theme", s.themeMode)
            .putBoolean("log", s.logEnabled)
            .putString("language", s.language)
            .putInt("tree_mode", s.treeMode)
            .putBoolean("lock_enabled", s.lockEnabled)
            .putInt("lock_source", s.lockSource)
            .putBoolean("lock_open", s.lockOpen)
            .putBoolean("lock_mode", s.lockMode)
            .putBoolean("lock_tree", s.lockTree)
            .putBoolean("lock_system", s.lockSystem)
            .putBoolean("lock_folder", s.lockFolder)
            .putBoolean("col_disk", s.colDisk)
            .putBoolean("col_net", s.colNet)
            .putBoolean("audio_level", s.audioLevel)
            .putBoolean("keep_alive", s.keepAlive)
            .putBoolean("col_pss", s.colPss)
            .putBoolean("lite", s.lite)
            .putBoolean("show_original", s.showOriginal)
            .apply()
    }
}
