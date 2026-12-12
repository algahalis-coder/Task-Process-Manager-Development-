package com.example.taskprocessmanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri

/**
 * Notifikasi milik Mini Aplikasi. Semuanya lewat TPM: nama aplikasi selalu tampil (setSubText),
 * tanpa tombol buatan halaman, dengan batas laju, dan satu saluran per aplikasi per jenis
 * sehingga bisa dibisukan dari pengaturan Android. Tidak menyentuh Shizuku/ADB.
 */
object MiniNotify {
    const val N = "n" // biasa
    const val S = "s" // senyap
    const val B = "b" // latar belakang, bisa disapu
    const val K = "k" // latar belakang, tidak bisa disapu (service)
    const val I = "i" // info / progres
    const val M = "m" // pemutar media
    const val C = "c" // hanya ikon
    private val ALL = listOf(N, S, B, K, I, M, C)

    fun pipAction(code: String) = "com.example.taskprocessmanager.MINI_PIP_TOGGLE.$code"

    private val hits = HashMap<String, ArrayDeque<Long>>()
    private val infoIds = HashMap<String, MutableSet<String>>()
    private var rolling = 0

    private class MediaState(
        val session: MediaSession,
        var appName: String,
        var title: String = "",
        var artist: String = "",
        var cover: Bitmap? = null,
        var playing: Boolean = false,
    )

    private val media = HashMap<String, MediaState>()

    fun hasMedia(code: String): Boolean = synchronized(media) { media.containsKey(code) }

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    private fun nid(code: String, kind: String, extra: String): Int =
        100000 + ((("$code/$kind/$extra").hashCode()) and 0x7fffffff) % 800000

    /** Notifikasi Android aktif untuk aplikasi ini (izin sistem POST_NOTIFICATIONS di Android 13+). */
    fun ready(ctx: Context): Boolean = try {
        nm(ctx).areNotificationsEnabled()
    } catch (e: Exception) {
        false
    }

    @Synchronized
    private fun allow(code: String, bucket: String, perMin: Int, perDay: Int): Boolean {
        val q = hits.getOrPut("$code/$bucket") { ArrayDeque() }
        val now = System.currentTimeMillis()
        while (q.isNotEmpty() && now - q.first() > 86_400_000L) q.removeFirst()
        val lastMin = q.count { now - it < 60_000L }
        if (lastMin >= perMin || q.size >= perDay) {
            MiniEvents.minor(code, "Notifikasi ditolak (batas laju: $bucket)")
            return false
        }
        q.addLast(now)
        return true
    }

    private fun channel(ctx: Context, code: String, appName: String, kind: String): String {
        val id = "mn_${code}_$kind"
        val label = ctx.getString(
            when (kind) {
                N -> R.string.notif_ch_normal
                S -> R.string.notif_ch_silent
                B -> R.string.notif_ch_back
                K -> R.string.notif_ch_sticky
                I -> R.string.notif_ch_info
                M -> R.string.notif_ch_media
                else -> R.string.notif_ch_icon
            },
        )
        val ch = NotificationChannel(
            id, "$appName · $label",
            if (kind == N) NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_LOW,
        )
        if (kind != N) {
            ch.setSound(null, null)
            ch.enableVibration(false)
        }
        nm(ctx).createNotificationChannel(ch)
        return id
    }

    /** Dasar semua notifikasi: ikon TPM, nama aplikasi di subteks, ketuk = buka Mini Aplikasi itu. */
    fun builder(ctx: Context, code: String, appName: String, kind: String, title: String, text: String): Notification.Builder {
        val open = PendingIntent.getActivity(
            ctx, nid(code, kind, "open"),
            Intent(ctx, MiniAppActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("${MiniApps.SCHEME}://$code"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(ctx, channel(ctx, code, appName, kind))
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title.take(80))
            .setContentText(text.take(300))
            .setSubText(appName)
            .setContentIntent(open)
    }

    private fun post(ctx: Context, id: Int, n: Notification) {
        nm(ctx).notify(id, n)
    }

    fun normal(ctx: Context, code: String, appName: String, title: String, text: String): Boolean {
        if (!ready(ctx) || !allow(code, N, 5, 100)) return false
        val slot = synchronized(this) { rolling = (rolling + 1) % 5; rolling }
        post(ctx, nid(code, N, slot.toString()), builder(ctx, code, appName, N, title, text).setAutoCancel(true).build())
        MiniEvents.minor(code, "Notifikasi biasa: ${title.take(40)}")
        return true
    }

    fun silent(ctx: Context, code: String, appName: String, title: String, text: String): Boolean {
        if (!ready(ctx) || !allow(code, S, 5, 100)) return false
        val slot = synchronized(this) { rolling = (rolling + 1) % 5; rolling }
        post(ctx, nid(code, S, slot.toString()), builder(ctx, code, appName, S, title, text).setAutoCancel(true).setOnlyAlertOnce(true).build())
        MiniEvents.minor(code, "Notifikasi senyap: ${title.take(40)}")
        return true
    }

    /** Latar belakang yang bisa disapu; satu per aplikasi (yang baru menggantikan yang lama). */
    fun back(ctx: Context, code: String, appName: String, title: String, text: String): Boolean {
        if (!ready(ctx) || !allow(code, B, 10, 200)) return false
        post(ctx, nid(code, B, ""), builder(ctx, code, appName, B, title, text).setAutoCancel(true).setOnlyAlertOnce(true).build())
        MiniEvents.minor(code, "Notifikasi latar belakang: ${title.take(40)}")
        return true
    }

    /** Hanya ikon kecil di bilah status; isinya cuma nama aplikasi. */
    fun icon(ctx: Context, code: String, appName: String): Boolean {
        if (!ready(ctx) || !allow(code, C, 5, 50)) return false
        post(ctx, nid(code, C, ""), builder(ctx, code, appName, C, appName, "").setAutoCancel(true).setOnlyAlertOnce(true).build())
        MiniEvents.minor(code, "Notifikasi ikon")
        return true
    }

    /** Info/progres: id yang sama memperbarui yang lama. progress 0-99 berjalan, 100 selesai, negatif = tak tentu. Maks 5 id. */
    fun info(ctx: Context, code: String, appName: String, id: String, title: String, text: String, progress: Int): Boolean {
        if (!ready(ctx)) return false
        val key = id.take(32).ifEmpty { "x" }
        synchronized(this) {
            val set = infoIds.getOrPut(code) { HashSet() }
            if (key !in set && set.size >= 5) {
                MiniEvents.minor(code, "Notifikasi info ditolak (maks 5 id)")
                return false
            }
            set.add(key)
        }
        if (!allow(code, I, 30, 3000)) return false
        val b = builder(ctx, code, appName, I, title, text).setOnlyAlertOnce(true)
        if (progress in 0..99) {
            b.setProgress(100, progress, false).setOngoing(true)
        } else if (progress < 0) {
            b.setProgress(0, 0, true).setOngoing(true)
        } else {
            b.setAutoCancel(true).setTimeoutAfter(15_000L)
        }
        post(ctx, nid(code, I, key), b.build())
        if (progress == 0 || progress >= 100) MiniEvents.minor(code, "Notifikasi info '$key' progres $progress")
        return true
    }

    // ---- Pemutar media ----

    private fun mediaIntent(ctx: Context, code: String, act: String, req: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, nid(code, M, act) + req,
            Intent(pipAction(code)).setPackage(ctx.packageName).putExtra("act", act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun newSession(ctx: Context, code: String): MediaSession {
        val s = MediaSession(ctx, "tpm_$code")
        fun send(act: String) {
            ctx.sendBroadcast(Intent(pipAction(code)).setPackage(ctx.packageName).putExtra("act", act))
        }
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = send("toggle")
            override fun onPause() = send("toggle")
            override fun onSkipToNext() = send("next")
            override fun onSkipToPrevious() = send("prev")
            override fun onStop() = send("stop")
        })
        return s
    }

    private fun postMedia(ctx: Context, code: String, st: MediaState) {
        val acts = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP
        st.session.setPlaybackState(
            PlaybackState.Builder().setActions(acts)
                .setState(
                    if (st.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (st.playing) 1f else 0f,
                ).build(),
        )
        val md = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, st.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, st.artist)
        st.cover?.let { md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        st.session.setMetadata(md.build())
        st.session.isActive = true

        fun act(icon: Int, label: Int, a: String, req: Int) =
            Notification.Action.Builder(Icon.createWithResource(ctx, icon), ctx.getString(label), mediaIntent(ctx, code, a, req)).build()
        val b = builder(ctx, code, st.appName, M, st.title, st.artist)
            .setStyle(
                Notification.MediaStyle().setMediaSession(st.session.sessionToken).setShowActionsInCompactView(0, 1, 2),
            )
            .addAction(act(R.drawable.ic_pip_prev, R.string.opt_pip_prev, "prev", 1))
            .addAction(act(R.drawable.ic_pip_playpause, R.string.notif_play_pause, "toggle", 2))
            .addAction(act(R.drawable.ic_pip_next, R.string.opt_pip_next, "next", 3))
            .addAction(act(R.drawable.ic_media_stop, R.string.mini_bg_stop, "stop", 4))
            .setOngoing(st.playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setDeleteIntent(mediaIntent(ctx, code, "stop", 5))
        st.cover?.let { b.setLargeIcon(it) }
        post(ctx, nid(code, M, ""), b.build())
    }

    /** Sampul hanya dari berkas lokal Mini Aplikasi itu sendiri (paket), bukan dari tautan luar. */
    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / sample > 600 || o.outHeight / sample > 600) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Sampul bawaan TPM: ikon Mini Aplikasi di atas latar polos, supaya kartu media tidak pernah kosong. */
    private fun defaultCover(ctx: Context, code: String): Bitmap? = try {
        val size = 320
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(android.graphics.Color.rgb(43, 43, 53))
        val icon = MiniApps.icon(ctx, code)
        val s = 176
        c.drawBitmap(icon, null, android.graphics.Rect((size - s) / 2, (size - s) / 2, (size + s) / 2, (size + s) / 2), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        bmp
    } catch (e: Throwable) {
        null
    }

    private fun loadCover(code: String, rel: String): Bitmap? {
        // Gambar kecil buatan halaman sendiri: data:image/jpeg|png|webp;base64,... (maks ~500 KB); tautan luar tidak diterima
        if (rel.startsWith("data:image/")) {
            return try {
                val comma = rel.indexOf(',')
                val head = rel.substring(0, comma.coerceAtLeast(0)).lowercase()
                if (comma < 0 || rel.length > 700_000 || !head.contains(";base64") ||
                    !(head.startsWith("data:image/jpeg") || head.startsWith("data:image/png") || head.startsWith("data:image/webp"))
                ) return null
                decodeSampled(android.util.Base64.decode(rel.substring(comma + 1), android.util.Base64.DEFAULT))
            } catch (e: Exception) {
                null
            }
        }
        if (rel.isBlank() || rel.contains("://") || rel.contains("..")) return null
        return try {
            val e = MiniApps.packEntry(code, rel.trimStart('/')) ?: return null
            if (!e.second.startsWith("image/") || e.first.size > 2_000_000) return null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(e.first, 0, e.first.size, o)
            var sample = 1
            while (o.outWidth / sample > 600 || o.outHeight / sample > 600) sample *= 2
            BitmapFactory.decodeByteArray(e.first, 0, e.first.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: Exception) {
            null
        }
    }

    fun mediaPlay(ctx: Context, code: String, appName: String, title: String, artist: String, coverRel: String, playing: Boolean): Boolean {
        if (!ready(ctx) || !allow(code, M, 20, 1500)) return false
        val st = synchronized(media) {
            media.getOrPut(code) { MediaState(newSession(ctx, code), appName) }
        }
        st.appName = appName
        if (title.take(80) != st.title) st.cover = null // lagu baru: jangan pakai sampul lagu sebelumnya
        st.title = title.take(80)
        st.artist = artist.take(80)
        st.playing = playing
        st.cover = loadCover(code, coverRel) ?: st.cover ?: defaultCover(ctx, code)
        postMedia(ctx, code, st)
        MiniEvents.minor(code, "Notifikasi media: ${title.take(40)} (${if (playing) "diputar" else "jeda"})")
        return true
    }

    /** Dipanggil setelah tombol Putar/Jeda ditekan dari notifikasi: balik status dan perbarui. */
    fun mediaToggled(ctx: Context, code: String) {
        val st = synchronized(media) { media[code] } ?: return
        st.playing = !st.playing
        postMedia(ctx, code, st)
    }

    // ---- Pembersihan ----

    private fun cancelKinds(ctx: Context, code: String, kinds: List<String>) {
        try {
            val m = nm(ctx)
            val prefixes = kinds.map { "mn_${code}_$it" }
            m.activeNotifications.filter { it.notification.channelId in prefixes }.forEach { m.cancel(it.id) }
        } catch (e: Exception) {
            // abaikan
        }
    }

    private fun releaseMedia(code: String) {
        val st = synchronized(media) { media.remove(code) } ?: return
        try {
            st.session.isActive = false
            st.session.release()
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun clearMedia(ctx: Context, code: String) {
        cancelKinds(ctx, code, listOf(M))
        releaseMedia(code)
    }

    /** Mini Aplikasi ditutup: yang bergantung pada proses berjalan (latar, menetap, media, info, ikon) ikut hilang. */
    fun onClosed(ctx: Context, code: String) {
        cancelKinds(ctx, code, listOf(B, K, M, I, C))
        MiniSticky.stop(ctx, code)
        releaseMedia(code)
        synchronized(this) { infoIds.remove(code) }
    }

    /** Hapus semua notifikasi aplikasi ini (dipanggil halaman lewat NotifyClear, atau saat izin dicabut). */
    fun clearAll(ctx: Context, code: String) {
        cancelKinds(ctx, code, ALL)
        MiniSticky.requestStop(ctx, code)
        releaseMedia(code)
        synchronized(this) { infoIds.remove(code) }
    }

    /** Izin dicabut (bisa dari proses utama): notifikasi yang bersangkutan dihentikan. */
    fun onRevoked(ctx: Context, code: String, type: String) {
        val c = ctx.applicationContext
        if (type == PermStore.NOTIFY) {
            clearAll(c, code)
        } else if (type == PermStore.NOTIFY_STICKY) {
            cancelKinds(c, code, listOf(K))
            MiniSticky.requestStop(c, code)
        }
    }
}
