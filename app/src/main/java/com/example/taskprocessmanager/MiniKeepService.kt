package com.example.taskprocessmanager

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder

/**
 * Penjaga Mini Aplikasi yang diizinkan jalan di latar belakang (misalnya memutar musik).
 * Satu service per aplikasi (maks 3) supaya masing-masing punya notifikasi dan tombol Hentikan sendiri.
 * Tidak ada yang jalan diam-diam: notifikasi selalu tampil, dan semuanya berhenti saat aplikasi ditutup.
 */
abstract class MiniKeepService : Service() {
    private var wake: android.os.PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun releaseWake() {
        try { wake?.takeIf { it.isHeld }?.release() } catch (e: Exception) { }
        wake = null
    }

    override fun onDestroy() {
        releaseWake()
        TechLog.write("Service latar belakang berhenti (${javaClass.simpleName})")
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getStringExtra("code")
        if (code == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_STOP) {
            TechLog.write("Hentikan ditekan untuk aplikasi mini $code")
            closeApp(code)
            MiniBg.release(code)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val app = MiniApps.get(code)
        val slot = MiniBg.slotOf(code)
        if (app == null || slot < 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.mini_bg_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val flagsPi = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(
            this, slot,
            Intent(this, javaClass).setAction(ACTION_STOP).putExtra("code", code), flagsPi,
        )
        val open = PendingIntent.getActivity(
            this, 10 + slot,
            Intent(this, MiniAppActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("${MiniApps.SCHEME}://$code"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK),
            flagsPi,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(app.name)
            .setContentText(getString(R.string.mini_bg_running))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_notify),
                    getString(R.string.mini_bg_stop), stop,
                ).build(),
            )
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(7100 + slot, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(7100 + slot, n)
            }
            TechLog.write("Service latar belakang jalan untuk $code (slot $slot)")
        } catch (e: Exception) {
            TechLog.write("Service latar belakang GAGAL startForeground: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake == null) {
            try {
                wake = getSystemService(android.os.PowerManager::class.java)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "tpm:mini$slot")
                    .also { it.acquire(6 * 60 * 60 * 1000L) }
            } catch (e: Exception) {
                TechLog.write("Wake lock gagal: ${e.message}")
            }
        }
        return START_NOT_STICKY
    }

    private fun closeApp(code: String) {
        try {
            (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).appTasks
                .filter { it.taskInfo.baseIntent?.data?.host.equals(code, ignoreCase = true) }
                .forEach { it.finishAndRemoveTask() }
        } catch (e: Exception) {
            // abaikan
        }
    }

    companion object {
        const val ACTION_STOP = "com.example.taskprocessmanager.MINI_STOP"
        private const val CHANNEL = "mini_bg"
    }
}

class MiniKeepService1 : MiniKeepService()
class MiniKeepService2 : MiniKeepService()
class MiniKeepService3 : MiniKeepService()

/** Pembagi slot service (satu per aplikasi yang berjalan di latar belakang). Hidup di proses :mini. */
object MiniBg {
    private val slots = arrayOfNulls<String>(3)
    private val classes = arrayOf<Class<*>>(MiniKeepService1::class.java, MiniKeepService2::class.java, MiniKeepService3::class.java)

    @Synchronized
    fun slotOf(code: String): Int = slots.indexOf(code)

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

    fun start(ctx: Context, code: String) {
        val s = claim(code)
        if (s < 0) return
        try {
            MiniEvents.major(code, "Latar belakang menyala (slot ${s + 1})")
            ctx.startForegroundService(Intent(ctx, classes[s]).putExtra("code", code))
        } catch (e: Exception) {
            TechLog.write("Gagal memulai service latar belakang: ${e.message}")
        }
    }

    fun stop(ctx: Context, code: String) {
        val i = slotOf(code)
        if (i >= 0) {
            MiniEvents.major(code, "Latar belakang dimatikan")
            ctx.stopService(Intent(ctx, classes[i]))
            release(code)
        }
    }
}
