package com.example.taskprocessmanager

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** Membungkus Context agar memakai bahasa pilihan pengguna ("" = ikuti sistem). */
object LocaleHelper {

    fun wrap(base: Context, tag: String): Context {
        if (tag.isEmpty()) return base
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(cfg)
    }

    /** Context berbahasa sesuai pengaturan tersimpan (untuk teks di luar Compose). */
    fun localized(base: Context): Context = wrap(base, SettingsStore(base).load().language)
}
