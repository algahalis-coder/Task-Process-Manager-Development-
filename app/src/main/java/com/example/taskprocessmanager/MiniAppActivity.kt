package com.example.taskprocessmanager

import android.app.ActivityManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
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
import java.io.ByteArrayInputStream
import java.io.File
import org.json.JSONArray

/**
 * Jendela aplikasi mini: proses sendiri (:mini), WebView terkurung. Tanpa jaringan, tanpa akses berkas
 * umum, dan tidak ada jembatan ke Shizuku. Satu-satunya jembatan hanya ke folder data miliknya sendiri.
 */
class MiniAppActivity : ComponentActivity() {
    private var web: WebView? = null
    private var code: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        code = intent?.data?.host?.uppercase().orEmpty()
        val app = if (code.matches(Regex("[A-Z0-9]{6}"))) MiniApps.get(code) else null
        val html = if (app != null) MiniApps.readHtml(code) else null
        if (app == null || html == null) {
            showMessage(getString(R.string.mini_load_fail))
            return
        }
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
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                mediaPlaybackRequiresUserGesture = true
            }
            wv.addJavascriptInterface(Store(File(AppFolders.appsData, code)), "TPM")
            wv.webViewClient = object : WebViewClient() {
                private fun allowed(u: Uri) = u.scheme == "data" || u.scheme == "blob" || u.scheme == "about" ||
                    (u.scheme == "https" && u.host == "miniapp.local")

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !allowed(request.url)

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (allowed(request.url)) null
                    else WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            val root = FrameLayout(this)
            root.setBackgroundColor(Color.WHITE)
            root.addView(wv, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            root.setOnApplyWindowInsetsListener { v, ins ->
                val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                ins
            }
            setContentView(root)
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (wv.canGoBack()) wv.goBack() else finish()
                }
            })
            wv.loadDataWithBaseURL("https://miniapp.local/", html, "text/html", "utf-8", null)
        } catch (e: Throwable) {
            TechLog.write("Aplikasi mini $code gagal dimuat: ${e.message}")
            showMessage(getString(R.string.mini_load_fail))
        }
    }

    private fun showMessage(msg: String) {
        val t = TextView(this)
        t.text = msg
        t.setPadding(48, 96, 48, 48)
        setContentView(t)
    }

    override fun onPause() {
        super.onPause()
        web?.onPause()
        if (code.isNotEmpty()) Thread { MiniApps.mirror(code) }.start()
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }

    /** Jembatan data: hanya membaca dan menulis di folder data aplikasi mini ini. */
    private class Store(private val dir: File) {
        private val nameOk = Regex("[A-Za-z0-9_.-]{1,64}")

        private fun file(name: String): File? =
            if (nameOk.matches(name) && name != "info.json" && !name.startsWith(".")) File(dir, name) else null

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
            file(name)?.delete() ?: false
        } catch (e: Exception) {
            false
        }

        @JavascriptInterface
        fun list(): String {
            val a = JSONArray()
            dir.list()?.filter { nameOk.matches(it) && it != "info.json" }?.sorted()?.forEach { a.put(it) }
            return a.toString()
        }
    }
}
