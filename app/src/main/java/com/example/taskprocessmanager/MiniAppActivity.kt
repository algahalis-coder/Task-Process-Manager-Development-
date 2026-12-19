package com.example.taskprocessmanager

import android.app.ActivityManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.util.Rational
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.WindowInsets
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import java.io.ByteArrayInputStream
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Jendela aplikasi mini: proses sendiri (:mini), WebView terkurung. Jaringan, penyimpanan, dan foto/video
 * hanya lewat izin per aplikasi (PermStore). Tidak ada jembatan ke Shizuku/ADB.
 */
class MiniAppActivity : ComponentActivity() {
    private var web: WebView? = null
    private var code: String = ""
    private var appName: String = ""
    private var bg = false

    // ---- Mabar offline (Sandbox Jaringan): hidup selama Mini Aplikasi terbuka ----
    @Volatile private var net: OfflineNet? = null
    private var netRole = 0
    private var netReceiver: BroadcastReceiver? = null
    private var netBgKept = false
    private val netAction get() = "$packageName.NET_STOP"
    private val netNotifId get() = 7500 + (code.hashCode() and 0xFF)

    private fun netEvent(o: JSONObject) {
        val ev = when (o.optString("aksi")) { "chat" -> "tpmchat"; "data", "berkas" -> "tpmserver"; else -> "tpmsocket" }
        runOnUiThread { web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('$ev',{detail:$o}))", null) }
    }

    private fun netStarted() {
        runOnUiThread {
            try {
                val r = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) { net?.stop("hentikan") }
                }
                netReceiver = r
                val f = IntentFilter(netAction)
                if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
                if (!bg) { MiniBg.start(this, code); netBgKept = true }
                val stop = android.app.PendingIntent.getBroadcast(
                    this, 31, Intent(netAction).setPackage(packageName),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val n = MiniNotify.builder(this, code, appName, MiniNotify.K, getString(R.string.net_notif_title), getString(R.string.net_notif_text))
                    .setOngoing(true)
                    .addAction(
                        android.app.Notification.Action.Builder(
                            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_notify), getString(R.string.net_stop), stop,
                        ).build(),
                    )
                    .build()
                (getSystemService(android.app.NotificationManager::class.java)).notify(netNotifId, n)
            } catch (e: Exception) {
                TechLog.write("Mabar: gagal memasang notifikasi: ${e.message}")
            }
        }
    }

    private fun netStopped(reason: String) {
        MiniEvents.major(code, "Mabar berhenti: $reason")
        runOnUiThread {
            try { netReceiver?.let { unregisterReceiver(it) } } catch (e: Exception) { }
            netReceiver = null
            try { (getSystemService(android.app.NotificationManager::class.java)).cancel(netNotifId) } catch (e: Exception) { }
            if (netBgKept && !bg) MiniBg.stop(applicationContext, code)
            netBgKept = false
            net = null
        }
    }
    private var pipAuto = true
    private var hasMedia = false
    private var hasVideo = false
    private var hasPrev = false
    private var hasNext = false
    private var addr = ""
    private var videoW = 16
    private var videoH = 9
    private var gear: GearButton? = null
    private var options: MiniOptions? = null
    private var pipReceiver: BroadcastReceiver? = null

    @Volatile private var trusted = true
    private var dialogShowing = false
    private var game: MiniGame? = null
    private var ui: MiniUi? = null

    private fun gameObj(): MiniGame = game ?: MiniGame(
        this,
        { on, why ->
            MiniEvents.minor(code, "Mode Game ${if (on) "aktif" else "berhenti"} ($why)")
            web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmgame',{detail:{aktif:$on,sebab:'$why'}}))", null)
        },
        { applyKeepOn() },
        { applyOrientation() },
    ).also { game = it }

    private fun uiObj(): MiniUi? = ui ?: rootView?.let { r ->
        MiniUi(this, r, gear) { d ->
            web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmui',{detail:$d}))", null)
        }.also { ui = it }
    }

    private fun askExitGame() {
        if (dialogShowing || pageDlgShowing) return
        dialogShowing = true
        val d = AlertDialog.Builder(this)
            .setTitle(getString(R.string.game_exit_q, appName))
            .setPositiveButton(R.string.game_exit_yes) { _, _ -> finish() }
            .setNegativeButton(R.string.game_exit_no, null)
            .create()
        d.setOnDismissListener { dialogShowing = false }
        d.show()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) game?.reapply()
    }
    private val legacySeen = HashSet<String>()
    // Dialog buatan halaman (TPM.RunDialogs): satu dalam satu waktu, dengan jeda wajib antar dialog
    @Volatile private var pageDlgShowing = false
    @Volatile private var pageDlgLastClose = 0L
    private val deniedHosts = HashSet<String>()
    private val deniedTypes = HashSet<String>()
    private val media = java.util.concurrent.ConcurrentHashMap<Int, Uri>()
    private var mediaCounter = 0

    @Volatile private var netHost: String? = null
    @Volatile private var netAt = 0L

    private fun allowedHost(): String? {
        val now = System.currentTimeMillis()
        if (now - netAt > 3000) {
            netHost = PermStore.get(code, PermStore.INTERNET)
            netAt = now
        }
        return netHost
    }

    // ---- Lokasi satu kali, kamera sistem ----
    private var locRid: String? = null
    @Volatile private var locBusy = false
    private var locLast = 0L
    private val locPerm = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val rid = locRid
        locRid = null
        if (rid != null) {
            if (r.values.any { it }) fetchLocation(rid) else { locBusy = false; locDone(rid, JSONObject().put("ditolak", "izin Android ditolak")) }
        }
    }

    private fun locDone(rid: String, j: JSONObject) {
        runOnUiThread { web?.evaluateJavascript("window.__tpmLocDone&&window.__tpmLocDone(${JSONObject.quote(rid)},$j)", null) }
    }

    private fun fetchLocation(rid: String) {
        runOnUiThread {
            val lm = getSystemService(android.location.LocationManager::class.java)
            val prov = try {
                when {
                    android.os.Build.VERSION.SDK_INT >= 31 && lm.isProviderEnabled(android.location.LocationManager.FUSED_PROVIDER) -> android.location.LocationManager.FUSED_PROVIDER
                    lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) -> android.location.LocationManager.NETWORK_PROVIDER
                    lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) -> android.location.LocationManager.GPS_PROVIDER
                    else -> null
                }
            } catch (e: Exception) { null }
            if (prov == null) { locBusy = false; locDone(rid, JSONObject().put("ditolak", "lokasi perangkat mati")); return@runOnUiThread }
            var done = false
            val cancel = android.os.CancellationSignal()
            fun finish(j: JSONObject) {
                if (done) return
                done = true
                locBusy = false
                locDone(rid, j)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (!done) { try { cancel.cancel() } catch (e: Exception) { }; finish(JSONObject().put("ditolak", "waktu habis")) }
            }, 20000)
            try {
                lm.getCurrentLocation(prov, cancel, mainExecutor) { loc ->
                    if (loc == null) finish(JSONObject().put("ditolak", "lokasi tidak didapat"))
                    else finish(JSONObject().put("ok", true).put("lat", loc.latitude).put("lng", loc.longitude)
                        .put("akurasi", loc.accuracy.toDouble()).put("waktu", loc.time))
                }
            } catch (e: Exception) {
                finish(JSONObject().put("ditolak", "galat"))
            }
        }
    }

    private var camUri: Uri? = null
    private var camRid: String? = null
    private val camLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val rid = camRid
        val uri = camUri
        camRid = null
        camUri = null
        if (rid != null) {
            val j = if (ok && uri != null) {
                val id = ++mediaCounter
                media[id] = uri
                JSONObject().put("ok", true).put("url", "${localBase}__media/$id").put("type", "image/jpeg")
            } else JSONObject().put("ditolak", "dibatalkan")
            runOnUiThread { web?.evaluateJavascript("window.__tpmCamDone&&window.__tpmCamDone(${JSONObject.quote(rid)},$j)", null) }
        }
    }

    private val pickOne = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        deliverMedia(listOfNotNull(u))
    }
    private val pickMany = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { l ->
        deliverMedia(l)
    }

    private var rootView: FrameLayout? = null
    private var customView: View? = null
    private var customCb: android.webkit.WebChromeClient.CustomViewCallback? = null

    /** Layar penuh dari HTML (tombol layar penuh video, requestFullscreen). Keluar lewat Kembali. */
    private fun setFullscreen(on: Boolean) {
        window.insetsController?.let {
            if (on) {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                it.show(WindowInsets.Type.systemBars())
            }
        }
        if (on) requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR else applyOrientation()
        gear?.visibility = if (on || isInPictureInPictureMode) View.GONE else View.VISIBLE
    }

    private fun applyOrientation() {
        requestedOrientation = when (MiniApps.prefStr(code, "orient", "auto")) {
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun applyKeepOn() {
        if (MiniApps.prefBool(code, "keepOn", false)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---- Gambar Dalam Gambar (PiP) ----

    private val pipAction get() = "com.example.taskprocessmanager.MINI_PIP_TOGGLE.$code"

    private fun remote(act: String, icon: Int, label: Int, req: Int): RemoteAction {
        val pi = PendingIntent.getBroadcast(
            this, req, Intent(pipAction).setPackage(packageName).putExtra("act", act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val t = getString(label)
        return RemoteAction(Icon.createWithResource(this, icon), t, t, pi)
    }

    /** Sebelumnya / Putar-Jeda / Selanjutnya; yang pertama dan terakhir hanya bila halaman mendaftarkannya dan HP mengizinkan 3 tombol. */
    private fun pipActions(): List<RemoteAction> {
        val max = try { maxNumPictureInPictureActions } catch (e: Exception) { 1 }
        val list = ArrayList<RemoteAction>()
        if (hasPrev && max >= 3) list.add(remote("prev", R.drawable.ic_pip_prev, R.string.opt_pip_prev, 1))
        list.add(remote("toggle", R.drawable.ic_pip_playpause, R.string.opt_play_pause, 2))
        if (hasNext && max >= 3) list.add(remote("next", R.drawable.ic_pip_next, R.string.opt_pip_next, 3))
        return list
    }

    private fun mediaAction(name: String) {
        MiniEvents.minor(code, "Tombol PiP: $name")
        web?.evaluateJavascript(
            "(function(){var f=window.__tpmMS&&window.__tpmMS['$name'];if(typeof f==='function'){f({action:'$name'})}})()",
            null,
        )
    }

    private fun pipParams(): PictureInPictureParams {
        val ratio = videoW.toDouble() / videoH.toDouble()
        val r = if (ratio in 0.45..2.35) Rational(videoW, videoH) else Rational(16, 9)
        val b = PictureInPictureParams.Builder().setAspectRatio(r)
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(pipAuto && hasVideo)
        if (hasMedia) b.setActions(pipActions())
        return b.build()
    }

    private fun updatePip() {
        try {
            setPictureInPictureParams(pipParams())
        } catch (e: Exception) {
            // PiP tidak tersedia
        }
    }

    private fun enterPip(showError: Boolean) {
        if (!hasVideo && customView == null) {
            if (showError) android.widget.Toast.makeText(this, R.string.opt_pip_no_video, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val ok = try {
            enterPictureInPictureMode(pipParams())
        } catch (e: Exception) {
            false
        }
        if (!ok && showError) android.widget.Toast.makeText(this, R.string.opt_pip_unsupported, android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pipAuto && hasVideo && android.os.Build.VERSION.SDK_INT < 31 && !isInPictureInPictureMode) enterPip(false)
    }

    private var lastScale = 0f
    private var pipChangeAt = 0L
    private var lastVis = ""
    private var lastPaused = ""

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipChangeAt = android.os.SystemClock.uptimeMillis()
        gear?.visibility = if (isInPictureInPictureMode || customView != null) View.GONE else View.VISIBLE
        if (isInPictureInPictureMode) { options?.dismiss(); game?.stop("pip") }
        ui?.setPip(isInPictureInPictureMode)
        val sc = scaleNow()
        TechLog.write("Aplikasi mini $code: PiP=$isInPictureInPictureMode video=$hasVideo skala=$sc semula=$lastScale")
        MiniEvents.major(code, "PiP ${if (isInPictureInPictureMode) "masuk" else "keluar"}: video=$hasVideo skala=$sc semula=$lastScale lebar=${web?.width} tinggi=${web?.height}")
        if (customView == null) web?.evaluateJavascript(if (isInPictureInPictureMode) PIP_ON_JS else PIP_OFF_JS, null)
        watchHandler.removeCallbacks(watch)
        if (isInPictureInPictureMode) {
            watchTicks = 0
            watchHandler.postDelayed(watch, 3000)
        } else {
            // WebView bisa tertinggal pada skala jendela kecil; kembalikan ke skala semula
            watchHandler.postDelayed({ fixScale("setelah 0,5 dtk") }, 500)
            watchHandler.postDelayed({ fixScale("setelah 1,5 dtk") }, 1500)
        }
    }

    @Suppress("DEPRECATION")
    private fun scaleNow(): Float = web?.scale ?: 0f

    private fun fixScale(tag: String) {
        val w = web ?: return
        if (isInPictureInPictureMode) return
        val cur = scaleNow()
        val want = lastScale
        MiniEvents.major(code, "PiP $tag: skala=$cur semula=$want lebar=${w.width}")
        if (want > 0f && cur > 0f && Math.abs(cur - want) / want > 0.05f) {
            try {
                w.zoomBy((want / cur).coerceIn(0.01f, 100f))
                MiniEvents.major(code, "PiP: skala dikembalikan ${cur} -> ${want}")
            } catch (e: Exception) {
                MiniEvents.major(code, "PiP: gagal mengembalikan skala: ${e.message}")
            }
        }
        w.evaluateJavascript("window.dispatchEvent(new Event('resize'))", null)
    }

    // Gaya PiP lewat satu <style> khusus dan kelas sementara; dibersihkan seluruhnya saat PiP selesai.
    private val PIP_ON_JS = """(function(){if(window.__tpmPip)return;var vs=document.querySelectorAll('video'),v=null;
for(var i=0;i<vs.length;i++){if(!vs[i].paused&&!vs[i].ended&&vs[i].videoWidth>0){v=vs[i];break}}
if(!v)return;
var st=document.createElement('style');st.id='__tpm_pip_style';
st.textContent='html.__tpm_pip,html.__tpm_pip body{overflow:hidden!important;background:#000!important}'+
'.__tpm_pip_hide{display:none!important}'+
'.__tpm_pip_full{position:fixed!important;top:0!important;left:0!important;right:0!important;bottom:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;margin:0!important;padding:0!important;transform:none!important;background:#000!important;z-index:2147483647!important;overflow:hidden!important}'+
'video.__tpm_pip_full{object-fit:contain!important}';
(document.head||document.documentElement).appendChild(st);
var el=v;while(el&&el!==document.documentElement){var p=el.parentElement;
if(p){for(var c=p.firstElementChild;c;c=c.nextElementSibling){if(c!==el&&c.tagName!=='SCRIPT'&&c.tagName!=='STYLE'&&c.tagName!=='LINK'){c.classList.add('__tpm_pip_hide')}}}
el.classList.add('__tpm_pip_full');el=p}
document.documentElement.classList.add('__tpm_pip');
window.__tpmPip={x:window.scrollX,y:window.scrollY}})()"""

    private val PIP_OFF_JS = """(function(){var s=window.__tpmPip;
var st=document.getElementById('__tpm_pip_style');if(st)st.remove();
var a=document.querySelectorAll('.__tpm_pip_full,.__tpm_pip_hide');
for(var i=0;i<a.length;i++){a[i].classList.remove('__tpm_pip_full');a[i].classList.remove('__tpm_pip_hide')}
document.documentElement.classList.remove('__tpm_pip');
if(s){window.scrollTo(s.x,s.y);window.__tpmPip=null}})()"""

    private var inboxStamp = 0L

    /** Kiriman baru dari aplikasi lain (APC): beri tahu halaman lewat event 'tpmreceive'. */
    private fun deliverInbox() {
        if (!trusted || code.isEmpty()) return
        val stamp = Apc.inboxStamp(applicationContext, code)
        if (stamp == inboxStamp) return
        inboxStamp = stamp
        val arr = Apc.inboxList(applicationContext, code)
        if (arr != "[]") MiniEvents.minor(code, "Kiriman baru diserahkan ke halaman")
        if (arr != "[]") web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmreceive',{detail:$arr}))", null)
    }

    private val mediaPoll = object : Runnable {
        override fun run() {
            deliverInbox()
            web?.evaluateJavascript(
                "(function(){var vs=document.querySelectorAll('video'),pv=null;" +
                    "for(var i=0;i<vs.length;i++){if(!vs[i].paused&&!vs[i].ended&&vs[i].videoWidth>0){pv=vs[i];break}}" +
                    "var md=document.querySelector('video,audio');" +
                    "return (md?1:0)+','+(pv?1:0)+','+(pv?pv.videoWidth:0)+','+(pv?pv.videoHeight:0)+','+document.visibilityState+','+(md?(md.paused?'jeda':'main'):'-')+','+window.innerWidth+','+(window.__tpmMS&&typeof window.__tpmMS.previoustrack==='function'?1:0)+','+(window.__tpmMS&&typeof window.__tpmMS.nexttrack==='function'?1:0)})()",
            ) { r ->
                val a = r?.trim('"')?.split(",") ?: return@evaluateJavascript
                if (a.size < 4) return@evaluateJavascript
                val m = a[0] == "1"
                val v = a[1] == "1"
                val w = a[2].toIntOrNull() ?: 16
                val h = a[3].toIntOrNull() ?: 9
                if (a.size >= 7) {
                    if (a[4] != lastVis) { MiniEvents.minor(code, "Halaman ${a[4]}"); lastVis = a[4] }
                    if (a[5] != lastPaused) { MiniEvents.minor(code, "Media ${a[5]} (lebar halaman ${a[6]})"); lastPaused = a[5] }
                }
                if (a.size >= 9) {
                    val p = a[7] == "1"
                    val nx = a[8] == "1"
                    if (p != hasPrev || nx != hasNext) {
                        hasPrev = p
                        hasNext = nx
                        MiniEvents.minor(code, "Tombol media halaman: sebelumnya=$p selanjutnya=$nx")
                        updatePip()
                    }
                }
                // saat PiP sedang berjalan, video sudah dibuat memenuhi halaman; jangan ubah ukuran lagi
                if (isInPictureInPictureMode) return@evaluateJavascript
                // catat skala normal; jangan dalam 4 dtk setelah PiP berganti (skala belum stabil)
                if (android.os.SystemClock.uptimeMillis() - pipChangeAt > 4000) {
                    val sc = scaleNow()
                    if (sc > 0f) lastScale = sc
                }
                if (m != hasMedia || v != hasVideo || (v && (w != videoW || h != videoH))) {
                    hasMedia = m
                    hasVideo = v
                    if (v && w > 0 && h > 0) { videoW = w; videoH = h }
                    updatePip()
                }
            }
            if (!isDestroyed) watchHandler.postDelayed(this, 3000)
        }
    }

    // ---- Unduhan: izin Download + situs yang diizinkan; antrean dan karantina di Downloader ----

    private fun toastRes(r: Int) = android.widget.Toast.makeText(this, r, android.widget.Toast.LENGTH_LONG).show()

    private fun onDownload(url: String, ua: String?, cd: String?, mime: String?, nameOverride: String?) {
        val name = nameOverride ?: android.webkit.URLUtil.guessFileName(url, cd, mime)
        if (PermStore.get(code, PermStore.DOWNLOAD) == null) {
            askType(PermStore.DOWNLOAD)
            return
        }
        when {
            url.startsWith("https://") -> {
                val host = try { Uri.parse(url).host } catch (e: Exception) { null }
                if (host == null || !host.equals(allowedHost(), ignoreCase = true)) {
                    MiniEvents.major(code, "Unduhan diblokir (situs tidak diizinkan): $host")
                    toastRes(R.string.dl_blocked_host)
                    return
                }
                val ck = try {
                    (if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) web?.let { WebViewCompat.getProfile(it).cookieManager } else null)
                        ?.getCookie(url) ?: android.webkit.CookieManager.getInstance().getCookie(url)
                } catch (e: Throwable) {
                    android.webkit.CookieManager.getInstance().getCookie(url)
                }
                val ref = web?.url?.takeIf { it.startsWith("https://") && !it.contains(localHost) }
                val agent = ua ?: web?.settings?.userAgentString
                Thread {
                    val id = Downloader.enqueue(applicationContext, code, url, name, agent, ref, ck)
                    runOnUiThread {
                        if (id != null) android.widget.Toast.makeText(this, getString(R.string.dl_started, Downloader.cleanName(name)), android.widget.Toast.LENGTH_SHORT).show()
                        else toastRes(R.string.dl_blocked_other)
                    }
                }.start()
            }
            url.startsWith("data:") && trusted -> {
                val comma = url.indexOf(',')
                if (comma < 0) { toastRes(R.string.dl_blocked_other); return }
                val meta = url.substring(5, comma)
                val body = url.substring(comma + 1)
                Thread {
                    val bytes = try {
                        if (meta.endsWith(";base64")) android.util.Base64.decode(body, android.util.Base64.DEFAULT) else Uri.decode(body).toByteArray()
                    } catch (e: Exception) { null }
                    val ok = bytes != null && Downloader.saveLocal(applicationContext, code, name, bytes)
                    runOnUiThread { if (ok) android.widget.Toast.makeText(this, getString(R.string.dl_saved, Downloader.cleanName(name)), android.widget.Toast.LENGTH_SHORT).show() else toastRes(R.string.dl_blocked_other) }
                }.start()
            }
            url.startsWith("blob:") && trusted -> {
                val js = "(function(){fetch(${JSONObject.quote(url)}).then(function(r){return r.blob()}).then(function(b){" +
                    "if(b.size>$DL_BLOB_MAX)return;var fr=new FileReader();" +
                    "fr.onload=function(){TPM.saveFile(${JSONObject.quote(name)},String(fr.result).split(',')[1]||'')};fr.readAsDataURL(b)})})()"
                web?.evaluateJavascript(js, null)
            }
            else -> toastRes(R.string.dl_blocked_other)
        }
    }

    private fun togglePlayback() {
        val w = web ?: return
        MiniEvents.minor(code, "Putar/Jeda dari jendela PiP")
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.evaluateJavascript("(function(){var m=document.querySelector('video,audio');if(m){if(m.paused)m.play();else m.pause()}})()", null)
        watchHandler.postDelayed({ web?.settings?.mediaPlaybackRequiresUserGesture = true }, 1500)
    }

    private fun exitFullscreen() {
        val v = customView ?: return
        rootView?.removeView(v)
        customView = null
        customCb?.onCustomViewHidden()
        customCb = null
        web?.visibility = View.VISIBLE
        setFullscreen(false)
    }

    private var chooser: android.webkit.ValueCallback<Array<Uri>>? = null
    private val chooserLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        chooser?.onReceiveValue(android.webkit.WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        chooser = null
    }

    private val localHost get() = "${code.lowercase()}.taskpro.localhost"
    private var aid: String? = null
    private val pageBase get() = aid?.let { "/$it/" } ?: "/legacy/html/$addr/"
    private val fileBase get() = aid?.let { "/$it/file/" } ?: "/legacy/file/"
    private val libBase get() = aid?.let { "/$it/file/Lib/" } ?: "/legacy/lib/"
    private val localBase get() = "https://$localHost$pageBase"
    @Volatile private var pendingWeb: String? = null

    private fun deliverMedia(uris: List<Uri>) {
        val arr = JSONArray()
        for (u in uris) {
            val id = ++mediaCounter
            media[id] = u
            arr.put(
                JSONObject().put("url", "${localBase}__media/$id")
                    .put("type", contentResolver.getType(u) ?: "application/octet-stream"),
            )
        }
        web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmmedia',{detail:$arr}))", null)
    }

    private var sessionBegan = false
    private var pendingRestore: MiniSession.Prev? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        code = intent?.data?.host?.uppercase().orEmpty()
        val app = if (code.matches(Regex("[A-Z0-9]{6}"))) MiniApps.get(code) else null
        val html = if (app != null) MiniApps.readHtml(code) else null
        if (app == null || html == null) {
            showMessage(getString(if (code.matches(Regex("[A-Z0-9]{6}")) && app == null) R.string.mini_gone else R.string.mini_load_fail))
            return
        }
        if (MiniApps.runningCount(this) > MiniApps.MAX_RUNNING) {
            showMessage(getString(R.string.mini_too_many))
            return
        }
        appName = app.name
        bg = MiniApps.isBackground(code)
        addr = MiniApps.addr(code)
        aid = MiniApps.aid(code)
        Thread { ServerStore.sweep(applicationContext, code) }.start()
        MiniEvents.major(code, "Dibuka (bg=$bg) alamat=$localHost$pageBase")
        try {
            setTaskDescription(ActivityManager.TaskDescription(app.name, MiniApps.icon(this, code)))
        } catch (e: Throwable) {
            // judul tugas saja gagal; tidak fatal
        }
        title = app.name
        try {
            try {
                WebView.setDataDirectorySuffix("mini")
            } catch (e: Exception) {
                // sudah dipakai di proses ini
            }
            val wv = WebView(this)
            web = wv
            // Data web terpisah per Mini Aplikasi (cookie, localStorage, IndexedDB): satu profil WebView per aplikasi
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    val pn = "mini_" + code.lowercase().filter { it.isLetterOrDigit() }
                    androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(pn)
                    WebViewCompat.setProfile(wv, pn)
                    MiniEvents.minor(code, "Profil web terpisah dipakai: $pn")
                } else {
                    MiniEvents.minor(code, "Profil web terpisah tidak didukung WebView ini; memakai penyimpanan bersama")
                }
            } catch (e: Throwable) {
                MiniEvents.minor(code, "Profil web terpisah gagal dipasang: ${e.message}")
            }
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                mediaPlaybackRequiresUserGesture = true
                setGeolocationEnabled(false)
            }
            if (bg) wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            wv.addJavascriptInterface(Bridge(), "TPM")
            wv.webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    if (customView != null) {
                        callback.onCustomViewHidden()
                        return
                    }
                    customView = view
                    customCb = callback
                    view.setBackgroundColor(Color.BLACK)
                    rootView?.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    web?.visibility = View.INVISIBLE
                    setFullscreen(true)
                }

                override fun onHideCustomView() {
                    exitFullscreen()
                }

                override fun onShowFileChooser(
                    view: WebView,
                    callback: android.webkit.ValueCallback<Array<Uri>>,
                    params: FileChooserParams,
                ): Boolean {
                    chooser?.onReceiveValue(null)
                    chooser = null
                    if (!trusted) { callback.onReceiveValue(null); return true }
                    if (PermStore.get(code, PermStore.ALLOWED_FILE) == null) {
                        callback.onReceiveValue(null)
                        askType(PermStore.ALLOWED_FILE)
                        return true
                    }
                    chooser = callback
                    return try {
                        chooserLauncher.launch(params.createIntent())
                        true
                    } catch (e: Exception) {
                        chooser = null
                        callback.onReceiveValue(null)
                        true
                    }
                }
            }
            wv.webViewClient = object : WebViewClient() {
                private fun isLocal(u: Uri) = u.scheme == "data" || u.scheme == "blob" || u.scheme == "about" ||
                    (u.scheme == "https" && u.host == localHost)

                private fun isAllowedExternal(u: Uri) = u.scheme == "https" && !u.host.isNullOrEmpty() &&
                    u.host.equals(allowedHost(), ignoreCase = true)

                private var fbAt = 0L

                private fun fallback(view: WebView, url: String, why: String) {
                    val u = Uri.parse(url)
                    if (isLocal(u) || !isAllowedExternal(u)) return
                    val now = System.currentTimeMillis()
                    if (now - fbAt < 3000) return
                    fbAt = now
                    pendingWeb = JSONObject().put("url", url).put("sebab", why).toString()
                    MiniEvents.major(code, "Situs tidak tersedia ($why); kembali ke halaman lokal")
                    if (sessionBegan) MiniSession.setUrl(code, "")
                    view.loadDataWithBaseURL(localBase, withCsp(html), "text/html", "utf-8", null)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                    if (request.isForMainFrame) fallback(view, request.url.toString(), "jaringan")
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                    if (request.isForMainFrame && errorResponse.statusCode >= 500) fallback(view, request.url.toString(), "server ${errorResponse.statusCode}")
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (trusted) view.evaluateJavascript(LegacyBridge.script(), null)
                    val u = url?.let { Uri.parse(it) }
                    val pw = pendingWeb
                    if (pw != null && u != null && isLocal(u)) {
                        pendingWeb = null
                        view.postDelayed({ view.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmweb',{detail:$pw}))", null) }, 300)
                    }
                    if (u != null && sessionBegan && System.currentTimeMillis() - fbAt > 3000) {
                        if (isAllowedExternal(u)) MiniSession.setUrl(code, url) else if (isLocal(u)) MiniSession.setUrl(code, "")
                    }
                    val p = pendingRestore
                    if (p != null && u != null && isLocal(u)) {
                        pendingRestore = null
                        view.postDelayed({
                            view.evaluateJavascript(
                                "window.dispatchEvent(new CustomEvent('tpmrestore',{detail:{time:${p.time},data:${org.json.JSONObject.quote(p.data)}}}))",
                                null,
                            )
                        }, 300)
                    }
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                    inboxStamp = 0L
                    trusted = url == null || isLocal(Uri.parse(url))
                    if (trusted) view.evaluateJavascript(LegacyBridge.script(), null)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    if (isLocal(u)) return false
                    if (isAllowedExternal(u)) return false
                    if (u.scheme == "https" && !u.host.isNullOrEmpty()) askInternet(u.host!!, u.toString(), true)
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url
                    if (u.scheme == "https" && u.host == localHost) {
                        val full = u.path.orEmpty()
                        fun serverFile(kind: String, name: String): WebResourceResponse? =
                            net?.serverDir()?.let { ServerStore.serve(it, kind, name) }
                        fun fileRoute(r: String): WebResourceResponse? = when {
                            r.startsWith("Lib/") -> LibraryStore.serve(applicationContext, r.removePrefix("Lib/"))
                            r.startsWith("Server/Assets/") -> serverFile("a", r.removePrefix("Server/Assets/"))
                            r.startsWith("Server/Files/") -> serverFile("f", r.removePrefix("Server/Files/"))
                            else -> null
                        }
                        // Perpustakaan bersama dan Server Virtual (hanya baca), dilayani TPM dari data privatnya
                        if (full.startsWith("/lib/")) return LibraryStore.serve(applicationContext, full.removePrefix("/lib/")) ?: notFound()
                        if (full.startsWith("/legacy/lib/")) return LibraryStore.serve(applicationContext, full.removePrefix("/legacy/lib/")) ?: notFound()
                        if (full.startsWith("/legacy/file/")) return fileRoute(full.removePrefix("/legacy/file/")) ?: notFound()
                        val a = aid
                        if (a != null && full.startsWith("/$a/file/")) return fileRoute(full.removePrefix("/$a/file/")) ?: notFound()
                        val path: String = when {
                            full.startsWith("/legacy/html/$addr/") -> full.removePrefix("/legacy/html/$addr")
                            full.startsWith("/html/$addr/") -> full.removePrefix("/html/$addr")
                            a != null && full.startsWith("/$a/") -> full.removePrefix("/$a")
                            else -> return notFound()
                        }
                        if (path.startsWith("/__media/")) {
                            val uri = path.removePrefix("/__media/").toIntOrNull()?.let { media[it] }
                            val mime = uri?.let { contentResolver.getType(it) } ?: "application/octet-stream"
                            val st = try { uri?.let { contentResolver.openInputStream(it) } } catch (e: Exception) { null }
                            return if (st != null) WebResourceResponse(mime, null, st) else notFound()
                        }
                        val e = MiniApps.packEntry(code, path)
                        return if (e != null) WebResourceResponse(e.second, "utf-8", ByteArrayInputStream(e.first)) else notFound()
                    }
                    val https = u.scheme == "https" && !u.host.isNullOrEmpty()
                    // Halaman situs yang diizinkan sedang tampil: sumber daya pendukung (gambar, font, CSS, skrip)
                    // dari host lain ikut diizinkan; yang statis disimpan di Resource/.
                    if (!request.isForMainFrame && !trusted && https) {
                        if (request.method == "GET") {
                            val kind = MiniCache.kindFor(u, request.requestHeaders["Accept"])
                            if (kind != null) {
                                MiniCache.serve(code, u.toString(), request.requestHeaders, kind)?.let { return it }
                            }
                        }
                        return null
                    }
                    if (isLocal(u) || isAllowedExternal(u)) return null
                    if (https) askInternet(u.host!!, null, request.isForMainFrame)
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }

                private fun notFound() =
                    WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            val root = FrameLayout(this)
            rootView = root
            root.setBackgroundColor(Color.WHITE)
            root.addView(wv, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            root.setOnApplyWindowInsetsListener { v, ins ->
                val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                ins
            }
            setContentView(root)
            pipAuto = MiniApps.prefBool(code, "pip", true)
            applyKeepOn()
            applyOrientation()
            options = MiniOptions(this, code, object : MiniOptions.Actions {
                override fun pip() = enterPip(true)
                override fun reload() { web?.reload() }
                override fun openTpm() {
                    if (pipAuto) enterPip(false)
                    startActivity(Intent(this@MiniAppActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
                override fun bgChanged(on: Boolean) {
                    bg = on
                    if (on) {
                        web?.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                        MiniBg.start(this@MiniAppActivity, code)
                    } else {
                        MiniBg.stop(this@MiniAppActivity, code)
                    }
                }
                override fun clearWebCache() { web?.clearCache(true); MiniEvents.minor(code, "Cache WebView dikosongkan") }
                override fun gameBlocked() { game?.stop("diblokir") }
                override fun uiState(): Int = ui?.takeIf { it.hasAny() }?.let { if (it.userHidden) 0 else 1 } ?: -1
                override fun toggleUi() { ui?.let { it.setUserHidden(!it.userHidden) } }
                override fun netActive(): Boolean = net?.running == true
                override fun stopNet() { net?.stop("hentikan") }
                override fun keepOnChanged() = applyKeepOn()
                override fun orientChanged() = applyOrientation()
                override fun pipPrefChanged() {
                    pipAuto = MiniApps.prefBool(code, "pip", true)
                    updatePip()
                }
                override fun renamed() {
                    MiniApps.get(code)?.let {
                        appName = it.name
                        title = it.name
                        try {
                            setTaskDescription(ActivityManager.TaskDescription(it.name, MiniApps.icon(this@MiniAppActivity, code)))
                        } catch (e: Throwable) {
                            // abaikan
                        }
                    }
                }
            })
            val g = GearButton(this) { options?.showMenu() }
            gear = g
            root.addView(g, g.layoutParamsForRoot())
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    val a = i?.getStringExtra("act")
                    if (a == "stop" || a == "toggle" && MiniNotify.hasMedia(code)) mediaNotifAction(a)
                    else when (a) {
                        "prev" -> mediaAction("previoustrack")
                        "next" -> mediaAction("nexttrack")
                        else -> togglePlayback()
                    }
                }
            }
            pipReceiver = r
            ContextCompat.registerReceiver(this, r, IntentFilter(pipAction), ContextCompat.RECEIVER_NOT_EXPORTED)
            updatePip()
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (customView != null) exitFullscreen()
                    else if (game?.let { it.active && it.confirmExit } == true) askExitGame()
                    else if (wv.canGoBack()) wv.goBack() else finish()
                }
            })
            // Catat fungsi tombol media (sebelumnya/selanjutnya) yang didaftarkan halaman lewat Media Session
            val msScript = "(function(){if(window.__tpmMS)return;var h={};window.__tpmMS=h;try{var ms=navigator.mediaSession;if(!ms)return;" +
                "var o=ms.setActionHandler.bind(ms);ms.setActionHandler=function(a,f){h[a]=f;return o(a,f)}}catch(e){}})();" +
                // Catat nama dari <a download="nama"> karena WebView tidak meneruskannya ke pengunduh
                "(function(){document.addEventListener('click',function(e){try{var a=e.target&&e.target.closest?e.target.closest('a[download]'):null;" +
                "if(a){window.__tpmDlName=a.getAttribute('download')||'';window.__tpmDlT=Date.now();}}catch(x){}},true)})();" +
                // Audio Web: Biasa — AudioContext tanpa latencyHint dibuat 'playback' (jalur suara biasa yang terbaca pengukur Level)
                (if (MiniApps.prefStr(code, "audioweb", "normal") == "normal")
                    "(function(){if(window.__tpmAC)return;window.__tpmAC=1;['AudioContext','webkitAudioContext'].forEach(function(n){var O=window[n];if(!O)return;" +
                        "var W=function(o){var p=o||{};if(p.latencyHint===undefined){p=Object.assign({},p,{latencyHint:'playback'})}return new O(p)};" +
                        "W.prototype=O.prototype;try{Object.defineProperty(W,'name',{value:O.name})}catch(e){}window[n]=W})})();"
                else "") + LegacyBridge.script()
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(wv, msScript, setOf("*"))
                }
            } catch (e: Throwable) {
                MiniEvents.minor(code, "Skrip Media Session tidak terpasang: ${e.message}")
            }
            if (MiniApps.takeWebCacheFlag(applicationContext)) wv.clearCache(true)
            wv.setDownloadListener { url, ua, cd, mime, _ ->
                val weak = url.startsWith("blob:") || url.startsWith("data:")
                if (!weak && !cd.isNullOrEmpty()) {
                    onDownload(url, ua, cd, mime, null)
                } else {
                    // Ambil nama dari atribut download yang diklik barusan (maks 5 detik lalu)
                    wv.evaluateJavascript("(function(){var n=window.__tpmDlName,t=window.__tpmDlT;window.__tpmDlName=null;return (n&&Date.now()-t<5000)?n:''})()") { r ->
                        val n = try { org.json.JSONArray("[" + (r ?: "null") + "]").optString(0, "") } catch (e: Exception) { "" }
                        val nm = if (n == "null") "" else n
                        MiniEvents.minor(code, "Nama unduhan dari atribut download: " + (if (nm.isEmpty()) "(tidak ada)" else nm))
                        onDownload(url, ua, cd, mime, nm.ifEmpty { null })
                    }
                }
            }
            // Pulihkan Sesi Aplikasi: bila sesi sebelumnya tertutup tidak wajar, tawarkan memulihkannya
            val prev = if (MiniSession.enabled(code)) MiniSession.begin(code) else null
            sessionBegan = prev != null
            fun go(restore: Boolean) {
                if (restore && prev != null) {
                    pendingRestore = prev
                    val u = prev.url
                    if (u.startsWith("https://") && Uri.parse(u).host.equals(allowedHost(), ignoreCase = true)) {
                        wv.loadUrl(u)
                        return
                    }
                }
                wv.loadDataWithBaseURL(localBase, withCsp(html), "text/html", "utf-8", null)
            }
            if (prev != null && prev.abnormal) {
                MiniEvents.major(code, "Sesi sebelumnya tertutup tidak wajar; menawarkan pemulihan")
                AlertDialog.Builder(this)
                    .setTitle(appName)
                    .setMessage(R.string.sess_q)
                    .setCancelable(false)
                    .setPositiveButton(R.string.sess_yes) { _, _ ->
                        MiniEvents.major(code, "Sesi dipulihkan")
                        go(true)
                    }
                    .setNegativeButton(R.string.sess_no) { _, _ ->
                        MiniSession.discard(code)
                        MiniEvents.major(code, "Sesi sebelumnya dibuang (mulai baru)")
                        go(false)
                    }
                    .show()
            } else {
                go(false)
            }
        } catch (e: Throwable) {
            TechLog.write("Aplikasi mini $code gagal dimuat: ${e.message}")
            showMessage(getString(R.string.mini_load_fail))
        }
    }

    /** Larang iframe dari situs luar di halaman lokal, supaya jembatan izin tidak bisa dipakai pihak ketiga. */
    private fun withCsp(html: String): String {
        val meta = "<meta http-equiv=\"Content-Security-Policy\" content=\"frame-src 'self' blob: data:\">"
        val m = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
            ?: Regex("<html[^>]*>", RegexOption.IGNORE_CASE).find(html)
        return if (m != null) html.substring(0, m.range.last + 1) + meta + html.substring(m.range.last + 1) else meta + html
    }

    private fun showMessage(msg: String) {
        val t = TextView(this)
        t.text = msg
        t.setPadding(48, 96, 48, 48)
        setContentView(t)
    }

    // ---- dialog izin (dibuat oleh aplikasi sendiri, tidak bisa dipalsukan oleh HTML) ----

    private fun askInternet(host: String, url: String?, mainFrame: Boolean) {
        runOnUiThread {
            if (dialogShowing || isFinishing || host in deniedHosts) return@runOnUiThread
            dialogShowing = true
            val old = PermStore.get(code, PermStore.INTERNET)
            var msg = getString(R.string.mini_perm_internet_q, appName, host)
            if (old != null) msg += "\n\n" + getString(R.string.mini_perm_internet_replace, old)
            AlertDialog.Builder(this)
                .setTitle(R.string.mini_perm_title)
                .setMessage(msg)
                .setPositiveButton(R.string.mini_allow) { _, _ ->
                    if (PermStore.grant(code, PermStore.INTERNET, host.lowercase())) {
                        netAt = 0
                        if (mainFrame && url != null) web?.loadUrl(url) else web?.reload()
                    }
                }
                .setNegativeButton(R.string.mini_deny) { _, _ -> deniedHosts.add(host) }
                .setOnDismissListener { dialogShowing = false }
                .show()
        }
    }

    /** Android 13+: izin notifikasi sistem untuk aplikasi ini (berlaku untuk semua Mini Aplikasi). */
    private fun askAndroidNotif() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            try { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4711) } catch (e: Exception) { }
        }
    }

    /** Tombol dari notifikasi media (sebelumnya, putar/jeda, selanjutnya, berhenti). */
    private fun mediaNotifAction(act: String?) {
        when (act) {
            "prev" -> mediaAction("previoustrack")
            "next" -> mediaAction("nexttrack")
            "stop" -> {
                MiniEvents.minor(code, "Tombol Berhenti dari notifikasi media")
                web?.evaluateJavascript(
                    "(function(){var f=window.__tpmMS&&window.__tpmMS['stop'];if(typeof f==='function'){f({action:'stop'})}else{var m=document.querySelector('video,audio');if(m)m.pause()}})()",
                    null,
                )
                MiniNotify.clearMedia(applicationContext, code)
            }
            else -> {
                togglePlayback()
                MiniNotify.mediaToggled(applicationContext, code)
            }
        }
    }

    private fun askType(type: String) {
        runOnUiThread {
            if (dialogShowing || isFinishing || type in deniedTypes) return@runOnUiThread
            dialogShowing = true
            var msg = when (type) {
                PermStore.STORAGE -> getString(R.string.mini_perm_storage_q, appName)
                PermStore.DOWNLOAD -> getString(R.string.mini_perm_download_q, appName)
                PermStore.NOTIFY -> getString(R.string.mini_perm_notify_q, appName)
                PermStore.NOTIFY_STICKY -> getString(R.string.mini_perm_notify_sticky_q, appName)
                PermStore.SYSINFO -> getString(R.string.mini_perm_sysinfo_q, appName)
                PermStore.MABAR -> getString(R.string.mini_perm_mabar_q, appName)
                PermStore.LOCATION -> getString(R.string.mini_perm_location_q, appName)
                PermStore.CAMERA -> getString(R.string.mini_perm_camera_q, appName)
                PermStore.VIBRATE -> getString(R.string.mini_perm_vibrate_q, appName)
                else -> getString(R.string.mini_perm_media_q, appName)
            }
            if (type == PermStore.STORAGE && PermStore.get(code, PermStore.INTERNET) != null) {
                msg += "\n\n" + getString(R.string.mini_perm_storage_net)
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.mini_perm_title)
                .setMessage(msg)
                .setPositiveButton(R.string.mini_allow) { _, _ ->
                    if (PermStore.grant(code, type, "1")) {
                        if (type == PermStore.ALLOWED_FILE) {
                            android.widget.Toast.makeText(this, R.string.mini_perm_retry, android.widget.Toast.LENGTH_LONG).show()
                        }
                        if (type == PermStore.DOWNLOAD) {
                            android.widget.Toast.makeText(this, R.string.dl_perm_retry, android.widget.Toast.LENGTH_LONG).show()
                        }
                        if (type == PermStore.NOTIFY) askAndroidNotif()
                        web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmperm',{detail:'$type'}))", null)
                    }
                }
                .setNegativeButton(R.string.mini_deny) { _, _ -> deniedTypes.add(type) }
                .setOnDismissListener { dialogShowing = false }
                .show()
        }
    }

    override fun onPause() {
        super.onPause()
        if (!(bg || pipAuto || isInPictureInPictureMode)) {
            web?.onPause()
        } else {
            // tetap hidup di latar belakang: jangan biarkan WebView dan timer-nya tertidur
            web?.onResume()
            web?.resumeTimers()
        }
        if (code.isNotEmpty()) Thread { MiniApps.mirror(code) }.start()
    }

    private val watchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var watchTicks = 0
    private val watch = object : Runnable {
        override fun run() {
            val am = getSystemService(android.media.AudioManager::class.java)
            val pm = getSystemService(android.os.PowerManager::class.java)
            TechLog.write(
                "Aplikasi mini $code: +${watchTicks * 10}s musik=${am.isMusicActive} layar=${pm.isInteractive} service=${MiniBg.slotOf(code) >= 0}",
            )
            // keadaan halaman (hanya dibaca): terlihat/tersembunyi dan apakah media-nya dijeda
            web?.evaluateJavascript(
                "(function(){var m=document.querySelector('video,audio');" +
                    "return document.visibilityState+'|'+(m?('paused='+m.paused+',t='+Math.floor(m.currentTime)+',ended='+m.ended):'tanpa-media')})()",
            ) { r ->
                TechLog.write("Aplikasi mini $code: halaman=$r")
                MiniEvents.minor(code, "Keadaan halaman: $r")
            }
            watchTicks++
            if (watchTicks <= 36) watchHandler.postDelayed(this, 10_000)
        }
    }

    override fun onStop() {
        super.onStop()
        watchHandler.removeCallbacks(mediaPoll)
        if (!bg && !isInPictureInPictureMode) web?.onPause()
        if (bg && code.isNotEmpty()) {
            TechLog.write("Aplikasi mini $code ditinggalkan (latar belakang aktif)")
            watchTicks = 0
            watchHandler.removeCallbacks(watch)
            watchHandler.postDelayed(watch, 3000)
        }
    }

    override fun onStart() {
        super.onStart()
        watchHandler.removeCallbacks(watch)
        watchHandler.removeCallbacks(mediaPoll)
        watchHandler.post(mediaPoll)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (bg && code.isNotEmpty()) TechLog.write("Aplikasi mini $code: onTrimMemory level $level")
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
        deliverInbox()
        if (bg && code.isNotEmpty()) MiniBg.start(this, code)
    }

    override fun onDestroy() {
        if (isFinishing && sessionBegan && code.isNotEmpty()) MiniSession.markClean(code)
        watchHandler.removeCallbacks(mediaPoll)
        game?.stop("tutup", false)
        net?.stop("tutup")
        options?.dismiss()
        try { pipReceiver?.let { unregisterReceiver(it) } } catch (e: Exception) { }
        if (bg && code.isNotEmpty()) TechLog.write("Aplikasi mini $code ditutup (isFinishing=$isFinishing)")
        MiniEvents.major(code, "Ditutup (isFinishing=$isFinishing)")
        if (bg && isFinishing && code.isNotEmpty()) MiniBg.stop(this, code)
        if (isFinishing && code.isNotEmpty()) MiniNotify.onClosed(applicationContext, code)
        web?.destroy()
        web = null
        super.onDestroy()
    }

    /** Jembatan untuk HTML lokal: data sendiri, baca penyimpanan (izin), pemilih foto (izin). */
    private inner class Bridge {
        private val nameOk = Regex("[A-Za-z0-9_.-]{1,64}")
        private val dir: File get() = MiniApps.dataDir(code)

        private fun file(name: String): File? =
            if (trusted && nameOk.matches(name) && name != "info.json" && name != "App" && name != "Resource" && !name.startsWith(".")) File(dir, name)
            else null

        @JavascriptInterface
        fun save(name: String, value: String): Boolean = try {
            val f = file(name)
            if (f == null || value.length > 1_000_000 || (dir.list()?.size ?: 0) >= 200) false
            else { dir.mkdirs(); f.writeText(value); true }
        } catch (e: Exception) {
            false
        }

        @JavascriptInterface
        fun load(name: String): String? = try {
            file(name)?.takeIf { it.isFile }?.readText()
        } catch (e: Exception) {
            null
        }

        @JavascriptInterface
        fun remove(name: String): Boolean = try {
            file(name)?.takeIf { it.isFile }?.delete() ?: false
        } catch (e: Exception) {
            false
        }

        @JavascriptInterface
        fun list(): String {
            val a = JSONArray()
            if (trusted) dir.listFiles()?.filter { it.isFile && nameOk.matches(it.name) && it.name != "info.json" }
                ?.map { it.name }?.sorted()?.forEach { a.put(it) }
            return a.toString()
        }

        // ---- Jembatan dialog ----
        private var dlgSpec: JSONObject? = null
        private var dlgSpecAt = 0L
        private var dlgIcon = 0
        private var dlgWait = 5

        /** Versi jembatan, untuk memeriksa fitur yang tersedia. */
        @JavascriptInterface
        fun api(): Int = LegacyBridge.API_LEVEL

        /** Dicatat bila halaman memakai nama lama (lihat LegacyBridge). */
        @JavascriptInterface
        fun LegacyUsed(old: String, new: String) {
            if (trusted && old.length <= 64 && new.length <= 64 && legacySeen.add(old)) {
                MiniEvents.minor(code, "Memakai nama lama TPM.$old; sebaiknya TPM.$new")
            }
        }

        /** Isi dialog (JSON) dari pembungkus TPM.DialogContent. */
        @JavascriptInterface
        fun DialogContentRaw(json: String): Boolean = try {
            if (!trusted || json.length > 40_000) false
            else { dlgSpec = MiniDialog.sanitize(JSONObject(json)); dlgSpecAt = System.currentTimeMillis(); true }
        } catch (e: Exception) {
            false
        }

        /** Ikon dialog: 0 tanpa ikon, 1..25 bawaan, 26..35 tambahan dari aplikasi. */
        @JavascriptInterface
        fun DialogIcons(id: Int): Boolean {
            if (!trusted) return false
            dlgIcon = if (id in 0..MiniDialog.CUSTOM_MAX) id else 0
            return true
        }

        /** Jeda wajib setelah satu dialog ditutup, dalam detik. TPM menjaga batas bawah dan atas. */
        @JavascriptInterface
        fun WaitTaskDialogs(seconds: Int): Boolean {
            if (!trusted) return false
            dlgWait = seconds.coerceIn(DLG_MIN_WAIT, DLG_MAX_WAIT)
            return true
        }

        /** Tampilkan dialog. Mengembalikan JSON status segera; hasil dialog dikirim lewat window.__tpmDlgDone(id, hasil). */
        @JavascriptInterface
        fun DialogRunRaw(rid: String): String {
            fun no(why: String, extra: JSONObject? = null): String {
                MiniEvents.minor(code, "Dialog ditolak: $why")
                return (extra ?: JSONObject()).put("ditolak", why).toString()
            }
            if (!trusted) return no("tidak diizinkan")
            if (rid.length > 40) return no("galat")
            val spec = dlgSpec
            if (spec == null || System.currentTimeMillis() - dlgSpecAt > 60_000L) { dlgSpec = null; return no("kosong") }
            if (pageDlgShowing || dialogShowing) return no("sedang tampil")
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return no("tidak tampil")
            val wait = maxOf(DLG_MIN_WAIT, dlgWait) * 1000L
            val left = pageDlgLastClose + wait - System.currentTimeMillis()
            if (left > 0) return no("menunggu", JSONObject().put("sisa", (left + 999) / 1000))
            val icon = dlgIcon
            dlgSpec = null
            pageDlgShowing = true
            runOnUiThread {
                try {
                    val custom = if (icon in MiniDialog.CUSTOM_MIN..MiniDialog.CUSTOM_MAX)
                        spec.optJSONObject("ikon")?.optString(icon.toString(), "")?.let { MiniDialog.loadCustom(code, it) } else null
                    MiniDialog.show(this@MiniAppActivity, appName, MiniApps.icon(applicationContext, code), spec, icon, custom) { r ->
                        pageDlgShowing = false
                        pageDlgLastClose = System.currentTimeMillis()
                        MiniEvents.minor(code, "Dialog selesai (tombol ${r.optInt("tombol")})")
                        web?.evaluateJavascript("window.__tpmDlgDone&&window.__tpmDlgDone(${JSONObject.quote(rid)},$r)", null)
                    }
                } catch (e: Throwable) {
                    pageDlgShowing = false
                    pageDlgLastClose = System.currentTimeMillis()
                    web?.evaluateJavascript("window.__tpmDlgDone&&window.__tpmDlgDone(${JSONObject.quote(rid)},{\"ditolak\":\"galat\"})", null)
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        /** Apakah izin ("Storage", "Media", "Internet") sudah diberikan. */
        @JavascriptInterface
        fun can(type: String): Boolean {
            val t = alias(type)
            return trusted && t in PermStore.TYPES && PermStore.get(code, t) != null
        }

        private fun alias(type: String) = if (type == "Media" || type == "File") PermStore.ALLOWED_FILE else type

        /** Minta izin "Storage" atau "Media"; jawaban lewat dialog, lalu event 'tpmperm'. */
        @JavascriptInterface
        fun request(type: String) {
            val t = alias(type)
            if (trusted && t != PermStore.INTERNET && t in PermStore.TYPES && PermStore.get(code, t) == null) askType(t)
        }

        private val storageRoot = File("/storage/emulated/0")

        private fun resolve(rel: String): File? {
            if (!trusted || PermStore.get(code, PermStore.STORAGE) == null || !AppFolders.hasAccess()) return null
            return try {
                val rootC = storageRoot.canonicalFile
                val f = File(rootC, rel.trimStart('/')).canonicalFile
                if (f.path != rootC.path && !f.path.startsWith(rootC.path + "/")) return null
                val blocked = listOf(
                    File(AppFolders.root, ".lib32"), File(AppFolders.root, ".kamus"), File(AppFolders.root, ".downet"), AppFolders.appsData,
                ).map { it.canonicalPath }
                if (blocked.any { f.path == it || f.path.startsWith("$it/") }) return null
                // Folder unduhan: hanya subfolder milik aplikasi ini yang boleh dibaca
                val files = Downloader.dest.canonicalFile.path
                if (f.path == files) return null
                if (f.path.startsWith("$files/")) {
                    val own = File(files, code.filter { it.isLetterOrDigit() }).path
                    if (!(f.path == own || f.path.startsWith("$own/"))) return null
                }
                f
            } catch (e: Exception) {
                null
            }
        }

        /** Daftar isi folder (hanya baca), JSON: [{name, dir, size}]. Kosong bila tanpa izin. */
        @JavascriptInterface
        fun storageList(rel: String): String {
            val a = JSONArray()
            try {
                resolve(rel)?.takeIf { it.isDirectory }?.listFiles()?.sortedBy { it.name }?.take(2000)?.forEach {
                    a.put(JSONObject().put("name", it.name).put("dir", it.isDirectory).put("size", it.length()))
                }
            } catch (e: Exception) {
                // kosong
            }
            return a.toString()
        }

        @JavascriptInterface
        fun storageText(rel: String): String? = try {
            resolve(rel)?.takeIf { it.isFile && it.length() <= 2_000_000 }?.readText()
        } catch (e: Exception) {
            null
        }

        @JavascriptInterface
        fun storageBase64(rel: String): String? = try {
            resolve(rel)?.takeIf { it.isFile && it.length() <= 5_000_000 }
                ?.let { android.util.Base64.encodeToString(it.readBytes(), android.util.Base64.NO_WRAP) }
        } catch (e: Exception) {
            null
        }

        /** Simpan file buatan halaman (base64) ke Download/Task Process Manager/Files lewat karantina. Butuh izin Download. */
        @JavascriptInterface
        fun saveFile(name: String, base64: String): Boolean {
            if (!trusted) return false
            if (PermStore.get(code, PermStore.DOWNLOAD) == null) { askType(PermStore.DOWNLOAD); return false }
            if (base64.length > 28_000_000) return false
            val ok = try {
                Downloader.saveLocal(applicationContext, code, name, android.util.Base64.decode(base64, android.util.Base64.DEFAULT))
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (ok) android.widget.Toast.makeText(this@MiniAppActivity, getString(R.string.dl_saved, Downloader.cleanName(name)), android.widget.Toast.LENGTH_SHORT).show()
                else toastRes(R.string.dl_blocked_other)
            }
            return ok
        }

        /** Mulai unduhan dari alamat https situs yang diizinkan (antre, segmen paralel, karantina). */
        @JavascriptInterface
        fun download(url: String, name: String) {
            if (!trusted) return
            runOnUiThread { onDownload(url, null, null, null, name.ifEmpty { null }) }
        }

        // ---- Koneksi Aplikasi (APC): hanya data, dijaga kebijakan; tanpa Shizuku/ADB ----

        /** Kiriman masuk dari aplikasi lain, JSON: [{id, from, fromLabel, type, text|name,size, ts}]. */
        @JavascriptInterface
        fun inbox(): String = if (trusted) Apc.inboxList(applicationContext, code) else "[]"

        @JavascriptInterface
        fun inboxFile(id: String): String? = if (trusted) Apc.inboxFileBase64(applicationContext, code, id) else null

        @JavascriptInterface
        fun inboxRemove(id: String): Boolean = trusted && Apc.inboxRemove(applicationContext, code, id)

        /** Aplikasi yang tersambung lewat APC, JSON: [{pkg, label, dir, types}]. */
        @JavascriptInterface
        fun connections(): String {
            val a = JSONArray()
            if (trusted) {
                for (c in Apc.conns(code)) {
                    a.put(
                        JSONObject().put("pkg", if (c.pkg == Apc.TPM) packageName else c.pkg).put("label", c.label)
                            .put("dir", c.dir).put("types", JSONArray(c.types.toList())),
                    )
                }
            }
            return a.toString()
        }

        /** Kirim teks / tautan / file (nama file di data aplikasi ini) ke aplikasi yang diizinkan. */
        @JavascriptInterface
        fun send(pkg: String, type: String, data: String): Boolean {
            if (!trusted || type !in Apc.TYPES) return false
            val target = if (pkg == Apc.TPM) packageName else pkg
            if (!Apc.allowed(applicationContext, code, target, Apc.OUT, type)) {
                TechLog.write("APC: kirim $type dari $code ke $target diblokir")
                return false
            }
            if (target == packageName) {
                TechLog.write("APC: Task Process Manager belum menerima kiriman data")
                return false
            }
            return try {
                val i = Intent(Intent.ACTION_SEND).setPackage(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (type == Apc.FILE) {
                    val f = file(data)?.takeIf { it.isFile } ?: return false
                    val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
                        ?: "application/octet-stream"
                    val uri = androidx.core.content.FileProvider.getUriForFile(this@MiniAppActivity, "$packageName.files", f)
                    i.setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    i.setType("text/plain").putExtra(Intent.EXTRA_TEXT, data.take(200_000))
                }
                startActivity(i)
                TechLog.write("APC: aplikasi mini $code mengirim $type ke $target")
                true
            } catch (e: Exception) {
                TechLog.write("APC: gagal mengirim ke $target: ${e.message}")
                false
            }
        }

        /** Buka aplikasi lain yang diizinkan (arah keluar). */
        @JavascriptInterface
        fun openApp(pkg: String): Boolean {
            if (!trusted) return false
            val target = if (pkg == Apc.TPM) packageName else pkg
            if (!Apc.allowed(applicationContext, code, target, Apc.OUT, null)) {
                TechLog.write("APC: buka $target dari $code diblokir")
                return false
            }
            return try {
                val i = packageManager.getLaunchIntentForPackage(target)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
                startActivity(i)
                true
            } catch (e: Exception) {
                false
            }
        }

        // ---- Notifikasi: lewat TPM, bernama aplikasi, dibatasi lajunya; butuh izin Notifikasi ----

        /** Izin sudah ada dan notifikasi Android aktif? Bila belum: tanya izin, atau minta izin sistem. */
        private fun notifyGate(sticky: Boolean = false): Boolean {
            if (!trusted) return false
            if (PermStore.get(code, PermStore.NOTIFY) == null) { askType(PermStore.NOTIFY); return false }
            if (sticky && PermStore.get(code, PermStore.NOTIFY_STICKY) == null) { askType(PermStore.NOTIFY_STICKY); return false }
            if (!MiniNotify.ready(applicationContext)) {
                runOnUiThread { askAndroidNotif() }
                MiniEvents.minor(code, "Notifikasi ditolak: izin notifikasi Android belum aktif")
                return false
            }
            return true
        }

        /** Notifikasi biasa. */
        @JavascriptInterface
        fun NotifyService(title: String, text: String): Boolean =
            notifyGate() && MiniNotify.normal(applicationContext, code, appName, title, text)

        /** Notifikasi latar belakang yang bisa disapu. */
        @JavascriptInterface
        fun NotifyServiceBack(title: String, text: String): Boolean =
            notifyGate() && MiniNotify.back(applicationContext, code, appName, title, text)

        /** Notifikasi latar belakang yang tidak bisa disapu; butuh persetujuan terpisah, selalu ada tombol Hentikan. */
        @JavascriptInterface
        fun NotifyServiceBackFalse(title: String, text: String): Boolean =
            notifyGate(sticky = true) && MiniSticky.start(applicationContext, code, appName, title, text)

        /** Hanya ikon kecil di bilah status. */
        @JavascriptInterface
        fun NotifyMainIcon(): Boolean =
            notifyGate() && MiniNotify.icon(applicationContext, code, appName)

        /** Info / progres (0-99 berjalan, 100 selesai, negatif = tak tentu); id yang sama memperbarui. */
        @JavascriptInterface
        fun NotifyInfo(id: String, title: String, text: String, progress: Int): Boolean =
            notifyGate() && MiniNotify.info(applicationContext, code, appName, id, title, text, progress)

        /** Notifikasi senyap. */
        @JavascriptInterface
        fun NotifyServiceSilent(title: String, text: String): Boolean =
            notifyGate() && MiniNotify.silent(applicationContext, code, appName, title, text)

        /** Notifikasi pemutar media (sampul hanya dari berkas lokal aplikasi ini). Panggil lagi untuk memperbarui. */
        @JavascriptInterface
        fun NotifyMediaPlayService(title: String, artist: String, cover: String, playing: Boolean): Boolean =
            notifyGate() && MiniNotify.mediaPlay(applicationContext, code, appName, title, artist, cover, playing)

        /** Hapus semua notifikasi aplikasi ini. */
        @JavascriptInterface
        fun NotifyClear() {
            if (trusted) MiniNotify.clearAll(applicationContext, code)
        }

        // ---- Pulihkan Sesi Aplikasi ----

        /** Simpan keadaan halaman (teks, maks 256 KB) untuk dipulihkan jika aplikasi tertutup tidak wajar. */
        @JavascriptInterface
        fun SaveRestoreSessions(text: String): Boolean = trusted && MiniSession.enabled(code) && MiniSession.saveData(code, text)

        /** Ambil keadaan yang disimpan lewat SaveRestoreSessions ("" bila belum ada). */
        @JavascriptInterface
        fun LoadRestoreSessions(): String = if (trusted) MiniSession.loadData(code) else ""

        // ---- Runtime (hanya baca): proses Task HTML Applications, induknya, dan Kejadian milik sendiri ----

        /** Info proses :mini ("Task HTML Applications") yang menjalankan aplikasi ini. */
        @JavascriptInterface
        fun RuntimeServiceParent(): String = if (trusted) MiniRuntime.own() else "{}"

        /** Info proses utama Task Process Manager (induk). */
        @JavascriptInterface
        fun RuntimeServiceParentMain(): String = if (trusted) MiniRuntime.main(applicationContext) else "{}"

        private fun eventsJson(filter: String, limit: Int, contains: String?): String {
            val a = JSONArray()
            if (!trusted) return a.toString()
            val f = filter.lowercase()
            MiniEvents.read(code)
                .filter { f == "semua" || f == "all" || (f == "besar" && it.major) || (f == "kecil" && !it.major) || (f != "besar" && f != "kecil") }
                .filter { contains == null || it.msg.contains(contains, ignoreCase = true) }
                .take(limit.coerceIn(1, 500))
                .forEach { a.put(JSONObject().put("day", it.day).put("time", it.time).put("major", it.major).put("msg", it.msg)) }
            return a.toString()
        }

        /** Nama lama; dipertahankan (Legacy Bridge). Sebaiknya TPM.ReadLogShow("Events"). */
        @JavascriptInterface
        fun RuntimeServiceMainEvents(filter: String, limit: Int): String {
            if (trusted && legacySeen.add("RuntimeServiceMainEvents")) MiniEvents.minor(code, "Memakai nama lama TPM.RuntimeServiceMainEvents; sebaiknya TPM.ReadLogShow(\"Events\")")
            return eventsJson(filter, limit, null)
        }

        /** Baca log milik aplikasi ini. Hanya jenis yang ada di daftar putih; selain itu Access Denied. */
        @JavascriptInterface
        fun ReadLogShowRaw(type: String, filter: String, limit: Int): String {
            if (!trusted) return JSONObject().put("ditolak", "Access Denied").toString()
            return when (type.trim().lowercase()) {
                "events" -> eventsJson(filter, limit, null)
                "unduhan" -> eventsJson(filter, limit, "unduhan")
                "notifikasi" -> eventsJson(filter, limit, "notifikasi")
                else -> {
                    MiniEvents.minor(code, "Access Denied: ReadLogShow(${type.take(40)})")
                    JSONObject().put("ditolak", "Access Denied").toString()
                }
            }
        }

        // ---- Mode Game dan UI di atas halaman ----
        private fun <T> onUi(f: () -> T): T? {
            val ft = java.util.concurrent.FutureTask(java.util.concurrent.Callable { f() })
            runOnUiThread(ft)
            return try { ft.get(2, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { null }
        }

        @JavascriptInterface
        fun StartGameModeRaw(json: String): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            if (MiniApps.prefStr(code, "gamemode", "allow") == "block") return JSONObject().put("ditolak", "diblokir").toString()
            val o = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
            return (onUi { gameObj().start(o) } ?: JSONObject().put("ditolak", "galat")).toString()
        }

        @JavascriptInterface
        fun EndGameModeRaw(): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            onUi { game?.stop("selesai") }
            return JSONObject().put("ok", true).toString()
        }

        @JavascriptInterface
        fun CreateUIRaw(json: String): String {
            if (!trusted || json.length > 20_000) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            val arr = try { JSONArray(json) } catch (e: Exception) { return JSONObject().put("ditolak", "galat").toString() }
            return (onUi { uiObj()?.create(arr) } ?: JSONObject().put("ditolak", "galat")).toString()
        }

        @JavascriptInterface
        fun UpdateUIRaw(id: String, json: String): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            val o = try { JSONObject(json) } catch (e: Exception) { return JSONObject().put("ditolak", "galat").toString() }
            return (onUi { ui?.update(id, o) } ?: JSONObject().put("ditolak", "tidak ada")).toString()
        }

        @JavascriptInterface
        fun RemoveUI(id: String): Boolean = trusted && onUi { ui?.remove(id) ?: false } == true

        @JavascriptInterface
        fun ClearUI(): Boolean {
            if (!trusted) return false
            onUi { ui?.clear() }
            return true
        }

        // ---- Perpustakaan bersama: hanya baca; pemasangan hanya dengan persetujuan pengguna ----
        private fun libMissing(e: LibraryStore.Entry) = LibraryStore.closure(e).filter { !LibraryStore.isInstalled(applicationContext, it) }

        private fun libLoad(spec: String, wantModel: Boolean): JSONObject {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan")
            val e = LibraryStore.find(spec) ?: return JSONObject().put("ada", false).put("alasan", "tidak ada di daftar")
            if (wantModel && e.kind != "model") return JSONObject().put("ada", false).put("alasan", "bukan model")
            val missing = libMissing(e)
            if (missing.isNotEmpty()) {
                return JSONObject().put("ada", false).put("alasan", "belum terpasang").put("bisaDipasang", true)
                    .put("ukuran", missing.sumOf { it.size }).put("butuh", JSONArray(missing.map { it.name }))
            }
            val cl = LibraryStore.closure(e)
            cl.forEach { LibraryStore.touch(applicationContext, it, code) }
            val base = LibraryStore.baseUrl(localHost, e, libBase)
            val files = JSONArray()
            e.files.forEach { files.put(JSONObject().put("path", it.path).put("url", base + it.path)) }
            val o = LibraryStore.statusJson(applicationContext, e).put("ada", true).put("url", base + e.main).put("berkas", files)
            if (e.model != null) o.put("model", base + e.model)
            return o
        }

        /** Daftar isi perpustakaan: [{nama, versi, jenis, judul, ukuran, terpasang, butuh}]. Hanya baca. */
        @JavascriptInterface
        fun ListLibraryRaw(): String = if (!trusted) "[]" else LibraryStore.list(applicationContext).toString()

        /** Info satu item tanpa memuatnya. */
        @JavascriptInterface
        fun LibraryObjectRaw(spec: String): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            val e = LibraryStore.find(spec) ?: return JSONObject().put("ada", false).put("alasan", "tidak ada di daftar").toString()
            val files = JSONArray()
            e.files.forEach { files.put(JSONObject().put("path", it.path).put("ukuran", it.size)) }
            return LibraryStore.statusJson(applicationContext, e).put("ada", true)
                .put("bisaDipasang", libMissing(e).isNotEmpty()).put("utama", e.main).put("berkas", files).toString()
        }

        @JavascriptInterface
        fun LoadLibraryObjectRaw(spec: String): String = libLoad(spec, false).toString()

        @JavascriptInterface
        fun LoadModelObjectRaw(spec: String): String = libLoad(spec, true).toString()

        /** Skrip yang dibutuhkan sebuah item (urut) dan, bila ada, alamat modelnya. */
        @JavascriptInterface
        fun LibraryScriptModelRaw(spec: String): String {
            val r = libLoad(spec, false)
            if (!r.optBoolean("ada")) return r.toString()
            val e = LibraryStore.find(spec) ?: return r.toString()
            val sk = JSONArray()
            LibraryStore.closure(e).filter { it.kind == "lib" || it.kind == "script" }
                .forEach { sk.put(LibraryStore.baseUrl(localHost, it, libBase) + it.main) }
            val o = JSONObject().put("ada", true).put("nama", e.name).put("versi", e.ver).put("skrip", sk)
            r.optString("model").takeIf { it.isNotEmpty() }?.let { o.put("model", it) }
            return o.toString()
        }

        @Volatile private var libBusy = false

        /** Minta memasang item yang belum ada. Dialog persetujuan selalu muncul; hasil lewat window.__tpmLibDone(id, hasil). */
        @JavascriptInterface
        fun RequestLibraryObjectRaw(spec: String, rid: String): String {
            fun no(why: String, extra: JSONObject? = null): String {
                MiniEvents.minor(code, "Library ditolak: $why")
                return (extra ?: JSONObject()).put("ditolak", why).toString()
            }
            if (!trusted) return no("tidak diizinkan")
            if (rid.length > 40) return no("galat")
            val e = LibraryStore.find(spec) ?: return no("tidak ada di daftar")
            val missing = libMissing(e)
            if (missing.isEmpty()) return JSONObject().put("ok", true).put("selesai", true).toString()
            if (libBusy) return no("sedang memasang")
            if (pageDlgShowing || dialogShowing) return no("sedang tampil")
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return no("tidak tampil")
            val left = pageDlgLastClose + maxOf(DLG_MIN_WAIT, dlgWait) * 1000L - System.currentTimeMillis()
            if (left > 0) return no("menunggu", JSONObject().put("sisa", (left + 999) / 1000))
            val size = missing.sumOf { it.size }
            val sizeTxt = android.text.format.Formatter.formatShortFileSize(applicationContext, size)
            var msg = getString(R.string.lib_ask_msg, missing.joinToString { it.title }, sizeTxt)
            if (size > LibraryStore.BIG) msg += "\n" + getString(R.string.lib_ask_big)
            val dspec = MiniDialog.sanitize(
                JSONObject().put("judul", getString(R.string.lib_ask_title)).put("isi", msg)
                    .put("tombol", JSONArray().put(getString(R.string.lib_yes)).put(getString(R.string.lib_no))),
            )
            pageDlgShowing = true
            runOnUiThread {
                try {
                    MiniDialog.show(this@MiniAppActivity, appName, MiniApps.icon(applicationContext, code), dspec, 0, null) { r ->
                        pageDlgShowing = false
                        pageDlgLastClose = System.currentTimeMillis()
                        if (r.optInt("tombol", -1) != 0) {
                            MiniEvents.minor(code, "Library: pemasangan ${e.key} dibatalkan pengguna")
                            web?.evaluateJavascript("window.__tpmLibDone&&window.__tpmLibDone(${JSONObject.quote(rid)},{\"ada\":false,\"ditolak\":\"dibatalkan\"})", null)
                            return@show
                        }
                        libBusy = true
                        MiniEvents.major(code, "Library: memasang ${e.key} (disetujui pengguna)")
                        val ctx = applicationContext
                        Thread {
                            val res = LibraryStore.install(ctx, e) { pct ->
                                runOnUiThread {
                                    web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmlib',{detail:{nama:${JSONObject.quote(e.name)},status:'mengunduh',persen:$pct}}))", null)
                                }
                            }
                            libBusy = false
                            MiniEvents.major(code, "Library: ${e.key} " + (if (res.ok) "terpasang" else "gagal (${res.why})"))
                            val out = if (res.ok) libLoad(spec, false) else JSONObject().put("ada", false).put("gagal", res.why)
                            runOnUiThread {
                                web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('tpmlib',{detail:{nama:${JSONObject.quote(e.name)},status:'${if (res.ok) "siap" else "gagal"}',persen:${if (res.ok) 100 else 0}}}))", null)
                                web?.evaluateJavascript("window.__tpmLibDone&&window.__tpmLibDone(${JSONObject.quote(rid)},$out)", null)
                            }
                        }.start()
                    }
                } catch (t: Throwable) {
                    pageDlgShowing = false
                    pageDlgLastClose = System.currentTimeMillis()
                    web?.evaluateJavascript("window.__tpmLibDone&&window.__tpmLibDone(${JSONObject.quote(rid)},{\"ditolak\":\"galat\"})", null)
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        // ---- Mabar offline (Sandbox Jaringan): halaman hanya memakai protokol ruangan, tanpa soket atau alamat IP ----
        /** Peran: 1 tuan rumah, 0 tamu. v = -1 membaca. Terkunci selama mabar aktif. */
        @JavascriptInterface
        fun HostRoomStatusRaw(v: Int): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            if (v == -1) return JSONObject().put("status", netRole).toString()
            if (v != 0 && v != 1) return JSONObject().put("ditolak", "nilai harus 0 atau 1").toString()
            if (net?.running == true) return JSONObject().put("ditolak", "terkunci selama mabar aktif").toString()
            netRole = v
            return JSONObject().put("ok", true).put("status", v).toString()
        }

        @JavascriptInterface
        fun StartOfflineWirelessRaw(json: String): String {
            fun no(why: String): String {
                MiniEvents.minor(code, "Mabar ditolak: $why")
                return JSONObject().put("ditolak", why).toString()
            }
            if (!trusted) return no("tidak diizinkan")
            if (PermStore.get(code, PermStore.MABAR) == null) { askType(PermStore.MABAR); return no("izin") }
            if (net?.running == true) return no("sudah aktif")
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return no("tidak tampil")
            val o = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
            val game = o.optString("game", "").lowercase()
            val nick = o.optString("nama", "Pemain")
            val n = OfflineNet(applicationContext, code, { netEvent(it) }, { netStopped(it) })
            val r = if (netRole == 1) n.startHost(game, nick, o.optString("ruangan", nick), o.optInt("maks", 4), o.optBoolean("otomatis", true))
            else n.startGuest(game, nick)
            if (r.optBoolean("ok")) {
                net = n
                MiniEvents.major(code, "Mabar dimulai sebagai " + (if (netRole == 1) "tuan rumah" else "tamu"))
                netStarted()
            }
            return r.toString()
        }

        @JavascriptInterface
        fun ListOfflineWirelessRaw(): String {
            val n = net
            return if (!trusted || n == null || !n.running || n.isHost) "[]" else n.list().toString()
        }

        /** Tamu: {id, kode} lalu hasil lewat window.__tpmNetDone. Tuan rumah: {id, terima:true|false} untuk tamu yang menunggu. */
        @JavascriptInterface
        fun ConnectSocketRaw(json: String, rid: String): String {
            if (!trusted || rid.length > 40) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            val n = net
            if (n == null || !n.running) return JSONObject().put("ditolak", "mabar belum dimulai").toString()
            val o = try { JSONObject(json) } catch (e: Exception) { return JSONObject().put("ditolak", "galat").toString() }
            if (n.isHost) {
                return n.decide(o.optString("id"), o.optBoolean("terima", false)).put("selesai", true).toString()
            }
            return n.connect(o.optString("id"), o.optString("kode")) { r ->
                runOnUiThread { web?.evaluateJavascript("window.__tpmNetDone&&window.__tpmNetDone(${JSONObject.quote(rid)},$r)", null) }
            }.toString()
        }

        @JavascriptInterface
        fun SendSocketRaw(dataJson: String, to: String): String {
            val n = net
            if (!trusted || n == null) return JSONObject().put("ditolak", "mabar belum dimulai").toString()
            return n.send(dataJson, to).toString()
        }

        @JavascriptInterface
        fun EndOfflineWirelessRaw(): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            net?.stop("selesai")
            return JSONObject().put("ok", true).toString()
        }

        // ---- Chat, Server Virtual, ServerInfo ----
        private fun netJ(f: (OfflineNet) -> JSONObject): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            val n = net
            if (n == null || !n.running) return JSONObject().put("ditolak", "mabar belum dimulai").toString()
            return try { f(n).toString() } catch (e: Exception) { JSONObject().put("ditolak", "galat").toString() }
        }

        @JavascriptInterface
        fun SendChatRaw(teks: String, to: String): String = netJ { it.sendChat(teks.take(2000), to.take(8)) }

        @JavascriptInterface
        fun ChatHistoryRaw(): String = netJ { JSONObject().put("ok", true).put("riwayat", it.chatHistory()) }

        @JavascriptInterface
        fun MuteChatRaw(id: String, on: Boolean): String = netJ { it.mute(id.take(8), on) }

        @JavascriptInterface
        fun ServerSaveRaw(k: String, v: String): String = netJ { it.serverSave(k.take(60), v.take(10000)) }

        @JavascriptInterface
        fun ServerDeleteRaw(k: String): String = netJ { it.serverDelete(k.take(60)) }

        @JavascriptInterface
        fun ServerLoadRaw(k: String): String = netJ { n ->
            val v = n.serverLoad(k.take(60))
            if (v == null) JSONObject().put("ada", false) else JSONObject().put("ada", true).put("nilai", try { org.json.JSONTokener(v).nextValue() ?: JSONObject.NULL } catch (e: Exception) { JSONObject.NULL })
        }

        @JavascriptInterface
        fun ServerKeysRaw(): String = netJ { JSONObject().put("ok", true).put("kunci", it.serverKeys()) }

        @JavascriptInterface
        fun ClientSaveRaw(k: String, v: String): String = netJ { it.clientSave(k.take(60), v.take(70000)) }

        @JavascriptInterface
        fun ClientLoadRaw(k: String): String = netJ { n ->
            val v = n.clientLoad(k.take(60))
            if (v == null) JSONObject().put("ada", false) else JSONObject().put("ada", true).put("nilai", try { org.json.JSONTokener(v).nextValue() ?: JSONObject.NULL } catch (e: Exception) { JSONObject.NULL })
        }

        private fun addServerFile(kind: String, name: String, b64: String): String = netJ { n ->
            if (b64.length > 3_000_000) return@netJ JSONObject().put("ditolak", "ukuran melebihi batas")
            val bytes = try { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) } catch (e: Exception) { return@netJ JSONObject().put("ditolak", "base64 tidak sah") }
            n.addFile(kind, name, bytes)
        }

        @JavascriptInterface
        fun ServerAssetAddRaw(name: String, b64: String): String = addServerFile("a", name.take(80), b64)

        @JavascriptInterface
        fun ServerFileAddRaw(name: String, b64: String): String = addServerFile("f", name.take(80), b64)

        private fun serverList(kind: String): String = netJ { n ->
            val src = n.fileList(kind)
            val out = JSONArray()
            val dir = if (kind == "a") "Assets" else "Files"
            for (i in 0 until src.length()) {
                val o = src.getJSONObject(i)
                out.put(o.put("url", "https://$localHost${fileBase}Server/$dir/${o.optString("nama")}"))
            }
            JSONObject().put("ok", true).put("daftar", out)
        }

        @JavascriptInterface
        fun ServerAssetListRaw(): String = serverList("a")

        @JavascriptInterface
        fun ServerFileListRaw(): String = serverList("f")

        @JavascriptInterface
        fun ServerInfoRaw(): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            val n = net ?: return JSONObject().put("aktif", false).toString()
            return n.info().toString()
        }

        @JavascriptInterface
        fun KickPlayerRaw(id: String): String = netJ { it.kick(id.take(8)) }

        @JavascriptInterface
        fun ServerForgetRaw(id: String): String {
            if (!trusted) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            if (PermStore.get(code, PermStore.MABAR) == null) { askType(PermStore.MABAR); return JSONObject().put("ditolak", "izin").toString() }
            if (net?.running == true && net?.serverId() == id) return JSONObject().put("ditolak", "sedang dipakai").toString()
            return JSONObject().put(if (ServerStore.forget(applicationContext, code, id)) "ok" else "ditolak", true).toString()
        }

        // ---- Bagikan, Salin, Getar, Lokasi, Kamera ----
        @Volatile private var shareLast = 0L
        @Volatile private var vibUntil = 0L

        private fun resumed() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

        @JavascriptInterface
        fun ShareRaw(json: String): String {
            fun no(w: String) = JSONObject().put("ditolak", w).toString()
            if (!trusted) return no("tidak diizinkan")
            val o = try { JSONObject(json) } catch (e: Exception) { return no("galat") }
            val t = o.optString("teks").filter { !it.isISOControl() || it == '\n' }.take(5000)
            if (t.isBlank()) return no("kosong")
            if (!resumed()) return no("tidak tampil")
            val now = System.currentTimeMillis()
            if (now - shareLast < 3000) return no("terlalu cepat")
            shareLast = now
            val title = o.optString("judul").filter { !it.isISOControl() }.take(80)
            runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t)
                    startActivity(Intent.createChooser(i, title.ifEmpty { getString(R.string.share_title) }))
                } catch (e: Exception) {
                    MiniEvents.minor(code, "Bagikan gagal: ${e.message}")
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        @JavascriptInterface
        fun CopyRaw(text: String): String {
            fun no(w: String) = JSONObject().put("ditolak", w).toString()
            if (!trusted) return no("tidak diizinkan")
            val t = text.filter { !it.isISOControl() || it == '\n' }.take(5000)
            if (t.isEmpty()) return no("kosong")
            if (!resumed()) return no("tidak tampil")
            val now = System.currentTimeMillis()
            if (now - shareLast < 1500) return no("terlalu cepat")
            shareLast = now
            runOnUiThread {
                try {
                    getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("TPM", t))
                    android.widget.Toast.makeText(this@MiniAppActivity, R.string.copied, android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    MiniEvents.minor(code, "Salin gagal: ${e.message}")
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        @JavascriptInterface
        fun VibrateRaw(json: String): String {
            fun no(w: String) = JSONObject().put("ditolak", w).toString()
            if (!trusted) return no("tidak diizinkan")
            if (PermStore.get(code, PermStore.VIBRATE) == null) { askType(PermStore.VIBRATE); return no("izin") }
            val now = System.currentTimeMillis()
            if (now < vibUntil) return no("masih bergetar")
            val pat = try {
                val v = org.json.JSONTokener(json).nextValue()
                when (v) {
                    is JSONArray -> (0 until minOf(v.length(), 10)).map { v.optLong(it, 0).coerceIn(0, 1000) }
                    is Number -> listOf(0L, v.toLong().coerceIn(1, 1000))
                    else -> return no("galat")
                }
            } catch (e: Exception) { return no("galat") }
            val list = if (pat.size % 2 == 1) listOf(0L) + pat else pat
            val total = list.sum()
            if (total <= 0 || total > 2000) return no("maksimal 2 detik")
            vibUntil = now + total
            runOnUiThread {
                try {
                    val vib = getSystemService(android.os.VibratorManager::class.java).defaultVibrator
                    vib.vibrate(android.os.VibrationEffect.createWaveform(list.toLongArray(), -1))
                } catch (e: Exception) {
                    MiniEvents.minor(code, "Getar gagal: ${e.message}")
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        /** Satu kali baca lokasi; hasil lewat window.__tpmLocDone. */
        @JavascriptInterface
        fun ReadLocationRaw(rid: String): String {
            fun no(w: String) = JSONObject().put("ditolak", w).toString()
            if (!trusted || rid.length > 40) return no("tidak diizinkan")
            if (PermStore.get(code, PermStore.LOCATION) == null) { askType(PermStore.LOCATION); return no("izin") }
            if (!resumed()) return no("tidak tampil")
            val now = System.currentTimeMillis()
            if (locBusy) return no("sedang berjalan")
            if (now - locLast < 5000) return no("terlalu cepat")
            locLast = now
            locBusy = true
            val granted = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) fetchLocation(rid)
            else {
                locRid = rid
                runOnUiThread {
                    try {
                        locPerm.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                    } catch (e: Exception) { locBusy = false; locRid = null; locDone(rid, JSONObject().put("ditolak", "galat")) }
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        /** Foto lewat kamera sistem (aplikasi ini tidak memegang izin kamera); hasil lewat window.__tpmCamDone. */
        @JavascriptInterface
        fun TakePhotoRaw(rid: String): String {
            fun no(w: String) = JSONObject().put("ditolak", w).toString()
            if (!trusted || rid.length > 40) return no("tidak diizinkan")
            if (PermStore.get(code, PermStore.CAMERA) == null) { askType(PermStore.CAMERA); return no("izin") }
            if (!resumed()) return no("tidak tampil")
            if (camRid != null) return no("sedang berjalan")
            val dir = File(cacheDir, "photos")
            dir.mkdirs()
            val old = System.currentTimeMillis() - 3_600_000L
            dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
            val f = File(dir, "p${System.currentTimeMillis()}.jpg")
            val uri = try { androidx.core.content.FileProvider.getUriForFile(this@MiniAppActivity, "$packageName.files", f) } catch (e: Exception) { return no("galat") }
            camRid = rid
            camUri = uri
            runOnUiThread {
                try { camLauncher.launch(uri) } catch (e: Exception) {
                    camRid = null
                    camUri = null
                    web?.evaluateJavascript("window.__tpmCamDone&&window.__tpmCamDone(${JSONObject.quote(rid)},{\"ditolak\":\"kamera tidak tersedia\"})", null)
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        // ---- Baca info sistem (angka total, tanpa nama aplikasi) ----
        @Volatile private var rdBusy = false
        @Volatile private var rdResult: JSONObject? = null
        @Volatile private var rdAt = 0L
        @Volatile private var rdLast = 0L
        @Volatile private var rdWaiter: String? = null

        @JavascriptInterface
        fun ReadRequestRaw(listJson: String): String {
            fun no(why: String) = JSONObject().put("ditolak", why).toString()
            if (!trusted) return no("tidak diizinkan")
            val kinds = try {
                val a = JSONArray(listJson)
                (0 until minOf(a.length(), 6)).map { a.optString(it, "").lowercase() }.filter { it in setOf("memory", "cpu", "network") }.distinct()
            } catch (e: Exception) {
                emptyList()
            }
            if (kinds.isEmpty()) return no("jenis")
            if (PermStore.get(code, PermStore.SYSINFO) == null) { askType(PermStore.SYSINFO); return no("izin") }
            val now = System.currentTimeMillis()
            if (rdBusy) return no("sedang berjalan")
            if (now - rdLast < 500) return no("menunggu")
            rdLast = now
            rdBusy = true
            rdResult = null
            rdAt = now
            val ctx = applicationContext
            Thread {
                val o = JSONObject()
                try {
                    if ("memory" in kinds) o.put("memory", SysInfo.memory(ctx))
                    if ("cpu" in kinds) o.put("cpu", SysInfo.cpu(ctx))
                    if ("network" in kinds) o.put("network", SysInfo.network())
                } catch (e: Throwable) {
                    o.put("galat", e.message ?: "gagal")
                }
                rdResult = o
                rdBusy = false
                val w = rdWaiter
                if (w != null) {
                    rdWaiter = null
                    rdResult = null
                    runOnUiThread { web?.evaluateJavascript("window.__tpmReadDone&&window.__tpmReadDone(${JSONObject.quote(w)},$o)", null) }
                }
            }.start()
            return JSONObject().put("ok", true).toString()
        }

        @JavascriptInterface
        fun ReadReceiveRaw(rid: String): String {
            if (!trusted || rid.length > 40) return JSONObject().put("ditolak", "tidak diizinkan").toString()
            if (rdBusy) { rdWaiter = rid; return JSONObject().put("ok", true).put("menunggu", true).toString() }
            val r = rdResult
            if (r == null || System.currentTimeMillis() - rdAt > 30_000L) { rdResult = null; return JSONObject().put("ditolak", "kosong").toString() }
            rdResult = null
            return JSONObject().put("ok", true).put("data", r).toString()
        }

        /** Buka pemilih foto/video; hasil lewat event 'tpmmedia' berisi [{url, type}]. */
        @JavascriptInterface
        fun pickMedia(multiple: Boolean) {
            if (!trusted) return
            if (PermStore.get(code, PermStore.ALLOWED_FILE) == null) { askType(PermStore.ALLOWED_FILE); return }
            runOnUiThread {
                val req = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                if (multiple) pickMany.launch(req) else pickOne.launch(req)
            }
        }
    }

    companion object {
        const val DLG_MIN_WAIT = 3
        const val DLG_MAX_WAIT = 60

        private const val DL_BLOB_MAX = 20L * 1024 * 1024
    }
}
