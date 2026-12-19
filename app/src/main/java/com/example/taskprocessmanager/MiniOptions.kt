package com.example.taskprocessmanager

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

private fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** Tombol ⚙️ di kiri bawah: bersembunyi ke tepi kiri, keluar saat disentuh, membuka menu Opsi saat ditekan lagi. */
class GearButton(ctx: Context, private val onOpen: () -> Unit) : FrameLayout(ctx) {
    private val size = ctx.dp(52)
    private val peek = ctx.dp(18)
    private var expanded = false
    private val handler = Handler(Looper.getMainLooper())
    private val collapse = Runnable { setExpanded(false) }

    init {
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(150, 0, 0, 0))
        }
        background = circle
        val iv = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_opt_gear)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            setPadding(ctx.dp(12), ctx.dp(12), ctx.dp(12), ctx.dp(12))
        }
        addView(iv, LayoutParams(size, size))
        contentDescription = ctx.getString(R.string.opt_title)
        translationX = -(size - peek).toFloat()
        alpha = 0.3f
        setOnClickListener {
            if (!expanded) {
                setExpanded(true)
                handler.removeCallbacks(collapse)
                handler.postDelayed(collapse, 3000)
            } else {
                handler.removeCallbacks(collapse)
                setExpanded(false)
                onOpen()
            }
        }
    }

    fun layoutParamsForRoot(): LayoutParams =
        LayoutParams(size, size, Gravity.BOTTOM or Gravity.START).apply { bottomMargin = context.dp(24) }

    private fun setExpanded(on: Boolean) {
        expanded = on
        animate().translationX(if (on) 0f else -(size - peek).toFloat()).alpha(if (on) 1f else 0.3f).setDuration(180).start()
    }
}

/** Menu Opsi (Gambar Dalam Gambar, Muat Ulang, Kelola Aplikasi, Kelola Pengaturan) untuk jendela Mini Aplikasi. */
class MiniOptions(private val act: Activity, private val code: String, private val actions: Actions) {
    interface Actions {
        fun pip()
        fun reload()
        fun clearWebCache()
        fun openTpm()
        fun bgChanged(on: Boolean)
        fun keepOnChanged()
        fun orientChanged()
        fun pipPrefChanged()
        fun renamed()
        fun gameBlocked()
        fun uiState(): Int
        fun toggleUi()
        fun netActive(): Boolean
        fun stopNet()
    }

    private var current: AlertDialog? = null

    fun dismiss() {
        current?.dismiss()
        current = null
    }

    private fun show(b: AlertDialog.Builder) {
        dismiss()
        current = b.create().also { it.show() }
    }

    private fun toast(res: Int) = Toast.makeText(act, res, Toast.LENGTH_LONG).show()

    fun showMenu() {
        class Item(val icon: Int, val label: Int, val action: () -> Unit)
        val items = mutableListOf(
            Item(R.drawable.ic_opt_pip, R.string.opt_pip) { actions.pip() },
            Item(R.drawable.ic_opt_refresh, R.string.opt_refresh) { actions.reload() },
            Item(R.drawable.ic_opt_manage, R.string.opt_manage_app) { showManageApp() },
            Item(R.drawable.ic_opt_sliders, R.string.opt_manage_settings) { showSettings() },
            Item(R.drawable.ic_opt_tpm, R.string.opt_open_tpm) { actions.openTpm() },
        )
        // UI buatan halaman: selalu ada cara menyembunyikannya (pemulihan jika menghalangi layar)
        val us = actions.uiState()
        if (us >= 0) items.add(0, Item(R.drawable.ic_opt_sliders, if (us == 1) R.string.opt_hide_ui else R.string.opt_show_ui) { actions.toggleUi() })
        // Mabar offline: selalu ada cara memutus dari menu
        if (actions.netActive()) items.add(0, Item(R.drawable.ic_opt_sliders, R.string.opt_net_stop) { actions.stopNet() })
        val list = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(8), act.dp(4), act.dp(8), act.dp(4))
        }
        for (item in items) {
            val row = TextView(act).apply {
                text = act.getString(item.label)
                textSize = 16f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(act.dp(16), act.dp(14), act.dp(16), act.dp(14))
                compoundDrawablePadding = act.dp(16)
                setCompoundDrawablesRelativeWithIntrinsicBounds(act.getDrawable(item.icon), null, null, null)
                setOnClickListener {
                    dismiss()
                    item.action()
                }
            }
            list.addView(row)
        }
        show(AlertDialog.Builder(act).setTitle(R.string.opt_title).setView(list))
    }

    // ---- Kelola Aplikasi: Atur Cache, Izin, Tambah Pintasan ----

    private fun showManageApp() {
        val labels = arrayOf<CharSequence>(
            act.getString(R.string.opt_cache),
            act.getString(R.string.opt_perm),
            act.getString(R.string.apc_title),
            act.getString(R.string.opt_restore) + ": " + onOff(MiniSession.enabled(code)),
            act.getString(R.string.opt_add_shortcut),
        )
        show(
            AlertDialog.Builder(act).setTitle(R.string.opt_manage_app).setItems(labels) { _, which ->
                when (which) {
                    0 -> showCache()
                    1 -> showPerms()
                    2 -> showApc()
                    3 -> {
                        val on = !MiniSession.enabled(code)
                        MiniSession.setEnabled(code, on)
                        Toast.makeText(act, act.getString(R.string.opt_restore) + ": " + onOff(on), Toast.LENGTH_SHORT).show()
                    }
                    else -> {
                        val app = MiniApps.get(code)
                        if (app == null || !MiniApps.pinShortcut(act, app)) toast(R.string.mini_pin_unsupported)
                    }
                }
            },
        )
    }

    // ---- Kebijakan Koneksi Aplikasi (APC) ----

    private fun dirLabel(d: String) = act.getString(
        when (d) { Apc.IN -> R.string.apc_dir_in; Apc.OUT -> R.string.apc_dir_out; else -> R.string.apc_dir_both },
    )

    private fun typeLabel(t: String) = act.getString(
        when (t) { Apc.TEXT -> R.string.apc_type_text; Apc.LINK -> R.string.apc_type_link; else -> R.string.apc_type_file },
    )

    private fun showApc() {
        val conns = Apc.conns(code)
        val labels = ArrayList<CharSequence>()
        labels.add(act.getString(R.string.apc_enter_code))
        for (c in conns) {
            val t = c.label.ifEmpty { c.pkg } + " – " + dirLabel(c.dir) + " – " + c.types.joinToString(", ") { typeLabel(it) }
            labels.add(act.getString(R.string.opt_perm_item, t))
        }
        show(
            AlertDialog.Builder(act).setTitle(R.string.apc_title).setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    showEnterCode()
                } else {
                    Apc.removeConn(code, conns[which - 1].pkg)
                    Thread { MiniApps.syncShortcuts(act.applicationContext) }.start()
                    showApc()
                }
            }.setNegativeButton(R.string.close, null),
        )
    }

    private fun showEnterCode() {
        val et = EditText(act).apply {
            setSingleLine()
            hint = "TC-000-000"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val box = FrameLayout(act).apply {
            setPadding(act.dp(20), act.dp(8), act.dp(20), 0)
            addView(et)
        }
        show(
            AlertDialog.Builder(act).setTitle(R.string.apc_enter_code).setMessage(R.string.apc_enter_msg).setView(box)
                .setPositiveButton(R.string.apc_send_code) { _, _ ->
                    val r = Apc.redeem(act.applicationContext, et.text.toString(), code)
                    toast(
                        when (r) {
                            Apc.Redeem.OK -> R.string.apc_code_ok
                            Apc.Redeem.WRONG -> R.string.apc_code_wrong
                            Apc.Redeem.EXPIRED -> R.string.apc_code_expired
                            Apc.Redeem.LOCKED -> R.string.apc_code_locked
                            Apc.Redeem.NONE -> R.string.apc_code_none
                        },
                    )
                }
                .setNegativeButton(R.string.close, null),
        )
    }

    private fun showCache() {
        val size = Formatter.formatShortFileSize(act, MiniApps.cacheSize(code))
        show(
            AlertDialog.Builder(act).setTitle(R.string.opt_cache)
                .setMessage(act.getString(R.string.mini_cache, size))
                .setPositiveButton(R.string.mini_cache_clear) { _, _ ->
                    MiniApps.clearCache(code)
                    actions.clearWebCache()
                }
                .setNegativeButton(R.string.close, null),
        )
    }

    private fun showPerms() {
        val granted = PermStore.granted(code)
        if (granted.isEmpty()) {
            show(
                AlertDialog.Builder(act).setTitle(R.string.opt_perm)
                    .setMessage(R.string.mini_perm_none)
                    .setNegativeButton(R.string.close, null),
            )
            return
        }
        val types = granted.keys.toList()
        val labels = types.map { t ->
            val name = when (t) {
                PermStore.INTERNET -> act.getString(R.string.mini_perm_internet, granted.getValue(t))
                PermStore.STORAGE -> act.getString(R.string.mini_perm_storage)
                PermStore.DOWNLOAD -> act.getString(R.string.mini_perm_download)
                PermStore.NOTIFY -> act.getString(R.string.mini_perm_notify)
                PermStore.NOTIFY_STICKY -> act.getString(R.string.mini_perm_notify_sticky)
                PermStore.SYSINFO -> act.getString(R.string.mini_perm_sysinfo)
                PermStore.MABAR -> act.getString(R.string.mini_perm_mabar)
                PermStore.LOCATION -> act.getString(R.string.mini_perm_location)
                PermStore.CAMERA -> act.getString(R.string.mini_perm_camera)
                PermStore.VIBRATE -> act.getString(R.string.mini_perm_vibrate)
                else -> act.getString(R.string.mini_perm_media)
            }
            act.getString(R.string.opt_perm_item, name) as CharSequence
        }.toTypedArray()
        show(
            AlertDialog.Builder(act).setTitle(R.string.opt_perm).setItems(labels) { _, which ->
                PermStore.revoke(code, types[which])
                MiniNotify.onRevoked(act, code, types[which])
                showPerms()
            },
        )
    }

    // ---- Kelola Pengaturan ----

    private fun onOff(v: Boolean) = act.getString(if (v) R.string.opt_on else R.string.opt_off)

    private fun orientLabel(o: String) = act.getString(
        when (o) {
            "portrait" -> R.string.opt_orient_portrait
            "landscape" -> R.string.opt_orient_landscape
            else -> R.string.opt_orient_auto
        },
    )

    private fun showSettings() {
        val bg = MiniApps.isBackground(code)
        val pip = MiniApps.prefBool(code, "pip", true)
        val keep = MiniApps.prefBool(code, "keepOn", false)
        val orient = MiniApps.prefStr(code, "orient", "auto")
        val aw = MiniApps.prefStr(code, "audioweb", "normal")
        val gm = MiniApps.prefStr(code, "gamemode", "allow")
        val labels = arrayOf<CharSequence>(
            act.getString(R.string.opt_set_bg, onOff(bg)),
            act.getString(R.string.opt_set_pip, onOff(pip)),
            act.getString(R.string.opt_set_keepon, onOff(keep)),
            act.getString(R.string.opt_set_orient, orientLabel(orient)),
            act.getString(R.string.opt_set_audioweb, act.getString(if (aw == "normal") R.string.opt_audioweb_normal else R.string.opt_audioweb_low)),
            act.getString(R.string.opt_set_gamemode, act.getString(if (gm == "allow") R.string.opt_gamemode_allow else R.string.opt_gamemode_block)),
            act.getString(R.string.opt_rename),
        )
        show(
            AlertDialog.Builder(act).setTitle(R.string.opt_manage_settings).setItems(labels) { _, which ->
                when (which) {
                    0 -> {
                        MiniApps.setBackground(code, !bg)
                        actions.bgChanged(!bg)
                        showSettings()
                    }
                    1 -> {
                        MiniApps.setPrefBool(code, "pip", !pip)
                        actions.pipPrefChanged()
                        showSettings()
                    }
                    2 -> {
                        MiniApps.setPrefBool(code, "keepOn", !keep)
                        actions.keepOnChanged()
                        showSettings()
                    }
                    3 -> {
                        val next = when (orient) {
                            "auto" -> "portrait"
                            "portrait" -> "landscape"
                            else -> "auto"
                        }
                        MiniApps.setPrefStr(code, "orient", next)
                        actions.orientChanged()
                        showSettings()
                    }
                    4 -> {
                        MiniApps.setPrefStr(code, "audioweb", if (aw == "normal") "low" else "normal")
                        toast(R.string.opt_reload_needed)
                        showSettings()
                    }
                    5 -> {
                        MiniApps.setPrefStr(code, "gamemode", if (gm == "allow") "block" else "allow")
                        if (gm == "allow") actions.gameBlocked()
                        showSettings()
                    }
                    else -> showRename()
                }
            },
        )
    }

    private fun showRename() {
        val et = EditText(act).apply {
            setSingleLine()
            setText(MiniApps.get(code)?.name.orEmpty())
            setSelection(text.length)
        }
        val box = FrameLayout(act).apply {
            setPadding(act.dp(20), act.dp(8), act.dp(20), 0)
            addView(et)
        }
        show(
            AlertDialog.Builder(act).setTitle(R.string.opt_rename).setView(box)
                .setPositiveButton(R.string.save) { _, _ ->
                    if (MiniApps.rename(code, et.text.toString())) actions.renamed()
                }
                .setNegativeButton(R.string.close, null),
        )
    }
}
