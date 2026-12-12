package com.example.taskprocessmanager

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder

/**
 * Notifikasi latar belakang yang tidak bisa disapu (NotifyServiceBackFalse). Menempel pada service
 * di latar depan supaya Android pun tidak membiarkannya disapu. Satu per Mini Aplikasi (maks 3).
 * Selalu ada tombol Hentikan; hilang saat aplikasi ditutup atau izin dicabut.
 */
abstract class MiniStickyService : Service() {
    abstract val slot: Int
    private var current: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getStringExtra("code")
        if (code == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_STOP) {
            // diminta dari proses lain: abaikan bila service ini sedang melayani aplikasi berbeda
            if (current == null || current == code) {
                MiniEvents.major(code, "Notifikasi menetap dihentikan")
                MiniSticky.release(code)
                try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Exception) { }
                stopSelf()
            }
            return START_NOT_STICKY
        }
        val name = intent.getStringExtra("name") ?: code
        val title = intent.getStringExtra("title") ?: name
        val text = intent.getStringExtra("text") ?: ""
        val stop = PendingIntent.getService(
            this, 20 + slot,
            Intent(this, javaClass).setAction(ACTION_STOP).putExtra("code", code),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = MiniNotify.builder(this, code, name, MiniNotify.K, title, text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.app.Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat_notify), getString(R.string.mini_bg_stop), stop,
                ).build(),
            )
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(7200 + slot, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(7200 + slot, n)
            }
            current = code
        } catch (e: Exception) {
            TechLog.write("Notifikasi menetap GAGAL startForeground: ${e.javaClass.simpleName} ${e.message}")
            MiniSticky.release(code)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_STOP = "com.example.taskprocessmanager.MINI_STICKY_STOP"
    }
}

class MiniStickyService1 : MiniStickyService() { override val slot = 0 }
class MiniStickyService2 : MiniStickyService() { override val slot = 1 }
class MiniStickyService3 : MiniStickyService() { override val slot = 2 }

object MiniSticky {
    private val slots = arrayOfNulls<String>(3)
    private val classes = arrayOf<Class<*>>(MiniStickyService1::class.java, MiniStickyService2::class.java, MiniStickyService3::class.java)

    @Synchronized
    private fun claim(code: String): Int {
        val i = slots.indexOf(code)
        if (i >= 0) return i
        val free = slots.indexOfFirst { it == null }
        if (free >= 0) slots[free] = code
        return free
    }

    @Synchronized
    fun release(code: String) {
        val i = slots.indexOf(code)
        if (i >= 0) slots[i] = null
    }

    fun start(ctx: Context, code: String, appName: String, title: String, text: String): Boolean {
        if (!MiniNotify.ready(ctx)) return false
        val s = claim(code)
        if (s < 0) {
            MiniEvents.minor(code, "Notifikasi menetap ditolak (slot penuh)")
            return false
        }
        return try {
            ctx.startForegroundService(
                Intent(ctx, classes[s]).putExtra("code", code).putExtra("name", appName)
                    .putExtra("title", title.take(80)).putExtra("text", text.take(300)),
            )
            MiniEvents.major(code, "Notifikasi menetap menyala (slot ${s + 1})")
            true
        } catch (e: Exception) {
            TechLog.write("Gagal memulai notifikasi menetap: ${e.message}")
            release(code)
            false
        }
    }

    /** Dari proses :mini. */
    fun stop(ctx: Context, code: String) {
        val i = synchronized(this) { slots.indexOf(code) }
        if (i >= 0) {
            ctx.stopService(Intent(ctx, classes[i]))
            release(code)
        }
    }

    /** Dari proses mana pun (mis. proses utama saat izin dicabut): minta tiap service berhenti bila melayani aplikasi ini. */
    fun requestStop(ctx: Context, code: String) {
        for (c in classes) {
            try {
                ctx.startService(Intent(ctx, c).setAction(MiniStickyService.ACTION_STOP).putExtra("code", code))
            } catch (e: Exception) {
                // layanan tidak berjalan atau tidak boleh dimulai dari latar; abaikan
            }
        }
    }
}
