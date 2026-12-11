package com.example.taskprocessmanager

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * Pintu masuk kiriman dari aplikasi lain (menu Bagikan). Hanya menerima bila Kebijakan Koneksi Aplikasi (APC)
 * Mini Aplikasi tujuan mengizinkan aplikasi pengirim. Pengirim tak dikenal selalu diblokir.
 */
class ApcShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            handle()
        } catch (e: Exception) {
            TechLog.write("APC: gagal memproses kiriman: ${e.message}")
            finish()
        }
    }

    private fun sender(): String? {
        val r = referrer ?: return null
        return if (r.scheme == "android-app") r.host?.takeIf { it.isNotEmpty() } else null
    }

    @Suppress("DEPRECATION")
    private fun handle() {
        val from = sender()
        val stream: Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val type = when {
            stream != null -> Apc.FILE
            !text.isNullOrBlank() -> Apc.textType(text)
            else -> { finish(); return }
        }
        val eligible = MiniApps.list().filter { Apc.allowed(this, it.code, from, Apc.IN, type) }
        val shortcut = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)?.removePrefix("share-")?.uppercase()
        val target = if (shortcut != null) eligible.firstOrNull { it.code == shortcut } else null
        when {
            from == null || eligible.isEmpty() || (shortcut != null && target == null) -> {
                TechLog.write("APC: kiriman $type dari ${from ?: "tidak dikenal"} diblokir")
                shortcut?.let { MiniEvents.major(it, "APC: kiriman $type dari ${from ?: "tidak dikenal"} diblokir") }
                Toast.makeText(this, R.string.apc_blocked, Toast.LENGTH_LONG).show()
                finish()
            }
            target != null -> deliver(target, from, type, text, stream)
            eligible.size == 1 -> deliver(eligible[0], from, type, text, stream)
            else -> {
                val names = eligible.map { it.name as CharSequence }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(R.string.apc_pick_target)
                    .setItems(names) { _, i -> deliver(eligible[i], from, type, text, stream) }
                    .setOnCancelListener { finish() }
                    .show()
            }
        }
    }

    private fun deliver(app: MiniApp, from: String, type: String, text: String?, stream: Uri?) {
        Thread {
            val id = Apc.inboxAdd(applicationContext, app.code, from, type, text, stream)
            runOnUiThread {
                if (id == null) {
                    Toast.makeText(this, R.string.apc_rejected, Toast.LENGTH_LONG).show()
                } else {
                    TechLog.write("APC: kiriman $type dari $from diterima aplikasi mini ${app.code}")
                    Toast.makeText(this, getString(R.string.apc_sent, app.name), Toast.LENGTH_SHORT).show()
                    if (!MiniApps.launch(this, app)) Toast.makeText(this, R.string.mini_too_many, Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }.start()
    }
}
