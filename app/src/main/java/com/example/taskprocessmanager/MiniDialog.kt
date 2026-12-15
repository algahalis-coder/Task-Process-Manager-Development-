package com.example.taskprocessmanager

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dialog asli (native) untuk Mini Aplikasi. Dirakit lewat TPM.DialogContent / TPM.DialogIcons, ditampilkan lewat TPM.RunDialogs.
 * Selalu memuat label "Dari: <nama aplikasi>" yang tidak bisa diubah halaman. Aturan ikon:
 * 0 = tanpa ikon, 1..25 = bawaan TPM, 26..35 = gambar tambahan dari aplikasi (dalam bingkai putus-putus).
 */
object MiniDialog {
    const val BUILTIN_MAX = 25
    const val CUSTOM_MIN = 26
    const val CUSTOM_MAX = 35
    const val MAX_TITLE = 40
    const val MAX_MSG = 600
    const val MAX_BTN = 3
    const val MAX_BTN_LABEL = 20
    const val MAX_ITEMS = 12
    const val MAX_ITEM_LABEL = 60
    const val MAX_INPUT = 200
    private const val MAX_IMG_BYTES = 200_000

    private val builtin = intArrayOf(
        0, R.drawable.dlg_ic_1, R.drawable.dlg_ic_2, R.drawable.dlg_ic_3, R.drawable.dlg_ic_4, R.drawable.dlg_ic_5,
        R.drawable.dlg_ic_6, R.drawable.dlg_ic_7, R.drawable.dlg_ic_8, R.drawable.dlg_ic_9, R.drawable.dlg_ic_10,
        R.drawable.dlg_ic_11, R.drawable.dlg_ic_12, R.drawable.dlg_ic_13, R.drawable.dlg_ic_14, R.drawable.dlg_ic_15,
        R.drawable.dlg_ic_16, R.drawable.dlg_ic_17, R.drawable.dlg_ic_18, R.drawable.dlg_ic_19, R.drawable.dlg_ic_20,
        R.drawable.dlg_ic_21, R.drawable.dlg_ic_22, R.drawable.dlg_ic_23, R.drawable.dlg_ic_24, R.drawable.dlg_ic_25,
    )

    fun builtinRes(id: Int): Int = if (id in 1..BUILTIN_MAX) builtin[id] else 0

    /** Muat gambar ikon tambahan: berkas lokal paket aplikasi atau data:image kecil. Selain itu ditolak. */
    fun loadCustom(code: String, ref: String): Bitmap? {
        return try {
            val bytes: ByteArray = when {
                ref.startsWith("data:image/") -> {
                    val comma = ref.indexOf(',')
                    val head = ref.substring(0, comma.coerceAtLeast(0)).lowercase()
                    if (comma < 0 || ref.length > 280_000 || !head.contains(";base64") ||
                        !(head.startsWith("data:image/png") || head.startsWith("data:image/jpeg") || head.startsWith("data:image/webp"))
                    ) return null
                    android.util.Base64.decode(ref.substring(comma + 1), android.util.Base64.DEFAULT)
                }
                ref.isBlank() || ref.contains("://") || ref.contains("..") -> return null
                else -> MiniApps.packEntry(code, ref.trimStart('/'))?.first ?: return null
            }
            if (bytes.size > MAX_IMG_BYTES) return null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var s = 1
            while (o.outWidth / s > 192 || o.outHeight / s > 192) s *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
        } catch (e: Throwable) {
            null
        }
    }

    /** Rapikan dan batasi isi dari halaman. */
    fun sanitize(raw: JSONObject): JSONObject {
        val o = JSONObject()
        // " - " dipakai TPM sebagai pemisah ke nama aplikasi; di judul dari halaman diganti agar nama palsu tidak bisa disusun
        o.put("judul", raw.optString("judul", "").replace(Regex("\\s*[\\r\\n]+\\s*"), " ").replace(Regex("\\s[-\u2010-\u2015\\u2212]\\s"), " \u2013 ").trim().take(MAX_TITLE))
        o.put("isi", raw.optString("isi", "").take(MAX_MSG))
        val btn = JSONArray()
        val src = raw.optJSONArray("tombol")
        if (src != null) for (i in 0 until minOf(src.length(), MAX_BTN)) btn.put(src.optString(i, "").take(MAX_BTN_LABEL).ifBlank { "OK" })
        if (btn.length() == 0) btn.put("OK")
        o.put("tombol", btn)
        raw.optJSONObject("isian")?.let {
            o.put("isian", JSONObject().put("petunjuk", it.optString("petunjuk", "").take(MAX_ITEM_LABEL)).put("nilai", it.optString("nilai", "").take(MAX_INPUT)))
        }
        raw.optJSONObject("pilihan")?.let {
            val l = JSONArray()
            val s = it.optJSONArray("daftar")
            if (s != null) for (i in 0 until minOf(s.length(), MAX_ITEMS)) l.put(s.optString(i, "").take(MAX_ITEM_LABEL))
            if (l.length() > 0) o.put("pilihan", JSONObject().put("daftar", l).put("banyak", it.optBoolean("banyak", false)))
        }
        o.put("ikon", raw.optJSONObject("ikon") ?: JSONObject())
        return o
    }

    private fun dp(a: Activity, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), a.resources.displayMetrics).toInt()

    fun show(
        act: Activity, appName: String, appIcon: Bitmap?, spec: JSONObject, iconId: Int, custom: Bitmap?,
        onDone: (JSONObject) -> Unit,
    ) {
        val root = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(act, 24), dp(act, 18), dp(act, 24), dp(act, 4)) }
        val sc = act.resources.configuration.fontScale

        // Judul: "<Judul> - <Nama Mini Aplikasi>". Nama aplikasi diisi TPM, selalu di ujung dan tidak pernah terpotong oleh judul.
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (appIcon != null) head.addView(ImageView(act).apply { setImageBitmap(appIcon) }, LinearLayout.LayoutParams(dp(act, 22), dp(act, 22)).apply { rightMargin = dp(act, 8) })
        val judul = spec.optString("judul")
        if (judul.isNotBlank()) {
            head.addView(TextView(act).apply {
                text = "$judul -"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(act, 5) })
        }
        head.addView(TextView(act).apply {
            text = appName.take(30); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, if (judul.isBlank()) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-2, -2))
        root.addView(head)

        // Ikon
        val iconView = ImageView(act)
        var hasIcon = false
        if (iconId in 1..BUILTIN_MAX) {
            iconView.setImageResource(builtin[iconId]); hasIcon = true
        } else if (iconId in CUSTOM_MIN..CUSTOM_MAX && custom != null) {
            iconView.setImageBitmap(custom); iconView.scaleType = ImageView.ScaleType.CENTER_CROP
            iconView.background = GradientDrawable().apply {
                cornerRadius = dp(act, 10).toFloat()
                setStroke(dp(act, 2), Color.GRAY, dp(act, 4).toFloat(), dp(act, 3).toFloat())
            }
            iconView.setPadding(dp(act, 3), dp(act, 3), dp(act, 3), dp(act, 3)); hasIcon = true
        }
        if (hasIcon) root.addView(iconView, LinearLayout.LayoutParams(dp(act, 48), dp(act, 48)).apply { topMargin = dp(act, 12) })

        val msg = spec.optString("isi")
        if (msg.isNotBlank()) root.addView(TextView(act).apply { text = msg; textSize = 14f },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(act, 6) })

        var input: EditText? = null
        spec.optJSONObject("isian")?.let { i ->
            input = EditText(act).apply {
                hint = i.optString("petunjuk"); setText(i.optString("nilai")); setSingleLine(true)
                filters = arrayOf(InputFilter.LengthFilter(MAX_INPUT))
            }
            root.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(act, 10) })
        }

        val checks = ArrayList<CheckBox>()
        var radios: RadioGroup? = null
        spec.optJSONObject("pilihan")?.let { p ->
            val list = p.optJSONArray("daftar")!!
            val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            if (p.optBoolean("banyak")) {
                for (i in 0 until list.length()) box.addView(CheckBox(act).apply { text = list.optString(i); id = View.generateViewId() }.also { checks.add(it) })
            } else {
                radios = RadioGroup(act)
                for (i in 0 until list.length()) radios!!.addView(RadioButton(act).apply { text = list.optString(i); id = 1000 + i })
                box.addView(radios)
            }
            root.addView(ScrollView(act).apply { addView(box) }, LinearLayout.LayoutParams(-1, dp(act, (minOf(list.length(), 5) * 44 + 8))).apply { topMargin = dp(act, 8) })
        }

        val btns = spec.optJSONArray("tombol") ?: JSONArray().put("OK")
        var finished = false
        lateinit var dlg: AlertDialog
        fun finish(idx: Int) {
            if (finished) return
            finished = true
            val r = JSONObject().put("tombol", idx)
            if (idx >= 0) {
                input?.let { r.put("teks", it.text.toString()) }
                if (checks.isNotEmpty()) {
                    val a = JSONArray(); checks.forEachIndexed { i, c -> if (c.isChecked) a.put(i) }; r.put("pilihan", a)
                }
                radios?.let { g -> val c = g.checkedRadioButtonId; r.put("pilihan", JSONArray().apply { if (c >= 1000) put(c - 1000) }) }
            }
            onDone(r)
        }
        val b = AlertDialog.Builder(act).setView(root)
        b.setPositiveButton(btns.optString(0, "OK")) { _, _ -> finish(0) }
        if (btns.length() > 1) b.setNegativeButton(btns.optString(1)) { _, _ -> finish(1) }
        if (btns.length() > 2) b.setNeutralButton(btns.optString(2)) { _, _ -> finish(2) }
        b.setOnCancelListener { finish(-1) }
        b.setOnDismissListener { finish(-1) }
        dlg = b.create()
        dlg.show()
    }
}
