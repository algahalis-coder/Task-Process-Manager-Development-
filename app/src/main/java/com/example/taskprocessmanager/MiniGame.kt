package com.example.taskprocessmanager

import android.app.Activity
import android.os.PowerManager
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Mode Game untuk Mini Aplikasi (TPM.StartGameMode / EndGameMode). Hanya memengaruhi jendela aplikasi itu sendiri:
 * layar penuh, layar menyala, orientasi, performa stabil, frame rate. Semua dikembalikan saat mode berakhir.
 * Tombol gear TPM tidak pernah disembunyikan oleh mode ini.
 */
class MiniGame(
    private val act: Activity,
    private val onChange: (Boolean, String) -> Unit,
    private val restoreKeepOn: () -> Unit,
    private val restoreOrient: () -> Unit,
) {
    var active = false
        private set
    var confirmExit = false
        private set
    private var fs = false
    private var keep = false
    private var orient = false
    private var perf = false
    private var fps = false

    /** Dipanggil di thread UI. */
    fun start(o: JSONObject): JSONObject {
        if (active) stop("diganti", false)
        val on = JSONArray()
        val off = JSONArray()
        val w = act.window

        if (o.optBoolean("layarPenuh", true)) {
            fs = true
            hideBars()
            val lp = w.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            w.attributes = lp
            on.put("layarPenuh")
        }
        if (o.optBoolean("layarMenyala", true)) {
            keep = true
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            on.put("layarMenyala")
        }
        val ori = o.optString("orientasi", "").lowercase()
        if (ori == "landscape" || ori == "portrait") {
            orient = true
            act.requestedOrientation = if (ori == "landscape") android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            on.put("orientasi")
        }
        if (o.optBoolean("performa", true)) {
            val pm = act.getSystemService(PowerManager::class.java)
            if (pm != null && pm.isSustainedPerformanceModeSupported) {
                perf = true
                w.setSustainedPerformanceMode(true)
                on.put("performa")
            } else off.put("performa")
        }
        val fpsOpt = o.opt("fps") ?: "max"
        try {
            val rates = act.display?.supportedModes?.map { it.refreshRate } ?: emptyList()
            val want = when (fpsOpt) {
                is Number -> fpsOpt.toFloat().coerceIn(24f, 240f)
                else -> rates.maxOrNull() ?: 0f
            }
            if (rates.isNotEmpty() && want > 0f) {
                val lp = w.attributes
                lp.preferredRefreshRate = want
                w.attributes = lp
                fps = true
                on.put("fps")
            } else off.put("fps")
        } catch (e: Throwable) {
            off.put("fps")
        }
        confirmExit = o.optBoolean("konfirmasiKeluar", true)
        if (confirmExit) on.put("konfirmasiKeluar")
        active = true
        onChange(true, "mulai")
        return JSONObject().put("ok", true).put("aktif", on).put("tidakDidukung", off)
    }

    /** Dipanggil di thread UI. */
    fun stop(why: String, notify: Boolean = true) {
        if (!active) return
        active = false
        confirmExit = false
        val w = act.window
        if (fs) {
            fs = false
            w.insetsController?.show(WindowInsets.Type.systemBars())
            val lp = w.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            w.attributes = lp
        }
        if (keep) { keep = false; restoreKeepOn() }
        if (orient) { orient = false; restoreOrient() }
        if (perf) { perf = false; try { w.setSustainedPerformanceMode(false) } catch (e: Throwable) { } }
        if (fps) {
            fps = false
            val lp = w.attributes
            lp.preferredRefreshRate = 0f
            w.attributes = lp
        }
        if (notify) onChange(false, why)
    }

    private fun hideBars() {
        act.window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** Layar penuh bisa terlepas setelah dialog atau papan ketik; pasang lagi saat jendela kembali fokus. */
    fun reapply() {
        if (active && fs) hideBars()
    }
}
