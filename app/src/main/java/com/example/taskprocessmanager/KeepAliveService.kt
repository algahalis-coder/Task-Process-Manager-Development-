package com.example.taskprocessmanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Pengendali ShizukuController yang hidup selama proses aplikasi (bukan hanya selama layar terbuka),
 * agar layanan Shizuku tidak ikut mati bersama layar.
 */
object ShizukuHub {
    private var controller: ShizukuController? = null
    private var users = 0

    @Synchronized
    fun acquire(ctx: Context): ShizukuController {
        users++
        return controller ?: ShizukuController(ctx.applicationContext).also { controller = it }
    }

    @Synchronized
    fun peek(): ShizukuController? = controller

    @Synchronized
    fun release() {
        users = (users - 1).coerceAtLeast(0)
        closeIfIdle()
    }

    /** Dipanggil saat layanan berhenti; menutup sambungan bila tidak ada layar yang memakainya. */
    @Synchronized
    fun closeIfIdle() {
        if (users == 0 && !KeepAliveService.running) {
            controller?.close()
            controller = null
        }
    }
}

/**
 * Layanan latar depan yang ringan: hanya menjaga sambungan ke Shizuku dan memberi tahu bila putus.
 * Tidak membaca proses dan tidak mengubah apa pun di sistem.
 */
class KeepAliveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var statusJob: Job? = null
    private var beatJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val auto = intent?.getBooleanExtra(EXTRA_AUTO, false) == true
        running = true
        ensureChannel()
        val hub = ShizukuHub.acquire(this)
        postForeground(buildNotification(hub.status.value))

        statusJob?.cancel()
        statusJob = scope.launch {
            hub.status.collect { st ->
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIF_ID, buildNotification(st))
                // Mode Lite: layanan hanya membantu sampai sambungan Shizuku normal.
                if (auto && st == ShizukuStatus.READY) stopSelf()
            }
        }
        if (auto) {
            scope.launch {
                delay(AUTO_TIMEOUT_MS)
                stopSelf()
            }
        }
        beatJob?.cancel()
        beatJob = scope.launch {
            while (isActive) {
                delay(30_000L)
                hub.heartbeat()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        ShizukuHub.release()
        super.onDestroy()
    }

    private fun postForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    private fun buildNotification(st: ShizukuStatus): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, KeepAliveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = getString(
            when (st) {
                ShizukuStatus.READY -> R.string.notif_connected
                ShizukuStatus.CONNECTING -> R.string.notif_connecting
                ShizukuStatus.NOT_RUNNING -> R.string.notif_down
                ShizukuStatus.NEED_PERMISSION -> R.string.notif_need_permission
                ShizukuStatus.FAILED -> R.string.notif_failed
                ShizukuStatus.UNSUPPORTED -> R.string.notif_unsupported
            },
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.notif_action_stop), stop).build())
        if (st != ShizukuStatus.READY) {
            val launch = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (launch != null) {
                val pi = PendingIntent.getActivity(this, 2, launch, PendingIntent.FLAG_IMMUTABLE)
                b.addAction(Notification.Action.Builder(null, getString(R.string.notif_action_shizuku), pi).build())
            }
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "keepalive"
        private const val NOTIF_ID = 4101
        private const val EXTRA_AUTO = "auto"
        private const val AUTO_TIMEOUT_MS = 60_000L
        private const val ACTION_STOP = "com.algahalis.taskprocessmanager.STOP_KEEPALIVE"

        @Volatile
        var running = false
            private set

        /** [auto] true = mode Lite: berhenti sendiri begitu Shizuku siap (atau setelah 60 detik). */
        fun start(ctx: Context, auto: Boolean = false) {
            try {
                ctx.startForegroundService(Intent(ctx, KeepAliveService::class.java).putExtra(EXTRA_AUTO, auto))
            } catch (e: Exception) {
                // sistem menolak memulai dari latar belakang; akan dicoba lagi saat aplikasi dibuka
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, KeepAliveService::class.java))
        }
    }
}
