package com.example.taskprocessmanager

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager

/**
 * Aplikasi yang tidak boleh dihentikan atau dibekukan karena HP bisa jadi susah dipakai:
 * peluncur layar utama, keyboard yang dipakai, Telepon, SMS, Pengaturan, SystemUI, Shizuku, dan aplikasi ini.
 */
fun protectedPackages(ctx: Context): Set<String> {
    val set = HashSet<String>()
    set += listOf(
        "android",
        "com.android.settings",
        "com.android.systemui",
        "com.android.phone",
        "com.android.server.telecom",
        SHIZUKU_PACKAGE,
        ctx.packageName,
    )
    try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ctx.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.let { set += it }
    } catch (e: Exception) {
        // abaikan
    }
    try {
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')?.takeIf { it.isNotEmpty() }?.let { set += it }
    } catch (e: Exception) {
        // abaikan
    }
    try {
        ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let { set += it }
    } catch (e: Exception) {
        // abaikan
    }
    try {
        Telephony.Sms.getDefaultSmsPackage(ctx)?.let { set += it }
    } catch (e: Exception) {
        // abaikan
    }
    return set
}
