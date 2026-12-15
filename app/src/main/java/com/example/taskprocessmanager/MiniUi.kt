package com.example.taskprocessmanager

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * UI asli di atas halaman HTML (TPM.CreateUI). Hanya di dalam jendela Mini Aplikasi itu. Komponen kecil dan terbatas
 * (tombol, teks, bar, joystick), tidak bisa menutupi layar penuh, dan tombol gear TPM selalu berada di atasnya.
 */
class MiniUi(
    private val act: Activity,
    root: FrameLayout,
    anchor: View?,
    private val emit: (JSONObject) -> Unit,
) {
    companion object {
        const val MAX = 12
        private val ID_OK = Regex("[A-Za-z0-9_-]{1,24}")
    }

    private class Pos(val x: Float, val y: Float)

    private class Layer(ctx: Context) : FrameLayout(ctx) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) continue
                val p = c.tag as? Pos ?: continue
                val cw = c.measuredWidth
                val ch = c.measuredHeight
                val left = (p.x * w - cw / 2f).toInt().coerceIn(0, maxOf(0, w - cw))
                val top = (p.y * h - ch / 2f).toInt().coerceIn(0, maxOf(0, h - ch))
                c.layout(left, top, left + cw, top + ch)
            }
        }
    }

    private val layer = Layer(act)
    private val comps = LinkedHashMap<String, View>()
    private val kinds = HashMap<String, String>()
    var userHidden = false
        private set
    private var inPip = false
    private var lastMove = 0L

    init {
        layer.isClickable = false
        layer.isFocusable = false
        val i = if (anchor != null) root.indexOfChild(anchor) else -1
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (i >= 0) root.addView(layer, i, lp) else root.addView(layer, lp)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), act.resources.displayMetrics).toInt()

    fun hasAny() = comps.isNotEmpty()

    private fun refreshVisibility() {
        layer.visibility = if (userHidden || inPip) View.GONE else View.VISIBLE
    }

    fun setUserHidden(h: Boolean) { userHidden = h; refreshVisibility() }
    fun setPip(p: Boolean) { inPip = p; refreshVisibility() }

    private fun frac(v: Any?, def: Float): Float = when (v) {
        is String -> if (v.endsWith("%")) (v.dropLast(1).trim().toFloatOrNull() ?: (def * 100f)) / 100f else def
        is Number -> v.toFloat()
        else -> def
    }.coerceIn(0f, 1f)

    fun create(arr: JSONArray): JSONObject {
        if (arr.length() > MAX) return JSONObject().put("ditolak", "terlalu banyak")
        val built = ArrayList<Triple<String, String, View>>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return JSONObject().put("ditolak", "galat")
            val id = o.optString("id", "")
            if (!ID_OK.matches(id) || !seen.add(id)) return JSONObject().put("ditolak", "id")
            val kind = o.optString("jenis", "").lowercase()
            val v = build(id, kind, o) ?: return JSONObject().put("ditolak", "jenis")
            built.add(Triple(id, kind, v))
        }
        clear()
        val ids = JSONArray()
        for ((id, kind, v) in built) {
            layer.addView(v)
            comps[id] = v
            kinds[id] = kind
            ids.put(id)
        }
        refreshVisibility()
        return JSONObject().put("ok", true).put("dibuat", ids)
    }

    fun update(id: String, o: JSONObject): JSONObject {
        val v = comps[id] ?: return JSONObject().put("ditolak", "tidak ada")
        if (o.has("tampil")) v.visibility = if (o.optBoolean("tampil", true)) View.VISIBLE else View.GONE
        when (kinds[id]) {
            "tombol", "teks" -> {
                val t = v as TextView
                if (o.has("teks")) t.text = o.optString("teks").take(if (kinds[id] == "tombol") 12 else 60)
                if (o.has("ikon") && kinds[id] == "tombol") setIcon(t, o.optInt("ikon", 0))
            }
            "bar" -> if (o.has("nilai")) (v as ProgressBar).progress = (o.optDouble("nilai", 0.0).coerceIn(0.0, 1.0) * 100).toInt()
        }
        if (o.has("x") || o.has("y")) {
            val p = v.tag as Pos
            v.tag = Pos(if (o.has("x")) frac(o.opt("x"), p.x) else p.x, if (o.has("y")) frac(o.opt("y"), p.y) else p.y)
            layer.requestLayout()
        }
        return JSONObject().put("ok", true)
    }

    fun remove(id: String): Boolean {
        val v = comps.remove(id) ?: return false
        kinds.remove(id)
        layer.removeView(v)
        return true
    }

    fun clear() {
        layer.removeAllViews()
        comps.clear()
        kinds.clear()
    }

    private fun setIcon(t: TextView, id: Int) {
        val res = MiniDialog.builtinRes(id)
        if (res == 0) { t.setCompoundDrawablesRelative(null, null, null, null); return }
        val d = act.getDrawable(res) ?: return
        val s = dp(24)
        d.setBounds(0, 0, s, s)
        t.setCompoundDrawablesRelative(d, null, null, null)
        t.compoundDrawablePadding = if (t.text.isNullOrEmpty()) 0 else dp(6)
    }

    private fun build(id: String, kind: String, o: JSONObject): View? {
        val pos = Pos(frac(o.opt("x"), 0.5f), frac(o.opt("y"), 0.5f))
        val v: View = when (kind) {
            "tombol" -> TextView(act).apply {
                text = o.optString("teks", "").take(12)
                textSize = 15f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(120)
                minWidth = dp(56)
                minHeight = dp(56)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(Color.argb(175, 30, 30, 42)); setStroke(dp(1), Color.argb(90, 255, 255, 255)) }
                setIcon(this, o.optInt("ikon", 0))
                setOnTouchListener { view, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { view.alpha = 0.6f; emit(JSONObject().put("id", id).put("aksi", "tekan")) }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { view.alpha = 1f; emit(JSONObject().put("id", id).put("aksi", "lepas")) }
                    }
                    true
                }
            }
            "teks" -> TextView(act).apply {
                text = o.optString("teks", "").take(60)
                textSize = 13f
                setTextColor(Color.WHITE)
                maxLines = 2
                maxWidth = dp(200)
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.argb(130, 0, 0, 0)) }
                isClickable = false
            }
            "bar" -> ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = (o.optDouble("nilai", 0.0).coerceIn(0.0, 1.0) * 100).toInt()
                layoutParams = FrameLayout.LayoutParams(dp(150), dp(10))
                isClickable = false
            }
            "joystick" -> {
                val size = when (o.optString("ukuran", "sedang")) { "kecil" -> 110; "besar" -> 180; else -> 150 }
                JoyView(act) { x, y, up ->
                    val now = android.os.SystemClock.uptimeMillis()
                    if (up || now - lastMove >= 16) {
                        lastMove = now
                        emit(JSONObject().put("id", id).put("aksi", if (up) "lepas" else "gerak").put("x", Math.round(x * 100) / 100.0).put("y", Math.round(y * 100) / 100.0))
                    }
                }.apply { layoutParams = FrameLayout.LayoutParams(dp(size), dp(size)) }
            }
            else -> return null
        }
        v.tag = pos
        if (v.layoutParams == null) v.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return v
    }

    private class JoyView(ctx: Context, private val cb: (Float, Float, Boolean) -> Unit) : View(ctx) {
        private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 20, 20, 30); style = Paint.Style.FILL }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(120, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 3f }
        private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 235, 235, 245); style = Paint.Style.FILL }
        private var kx = 0f
        private var ky = 0f

        override fun onDraw(c: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - 3f
            c.drawCircle(cx, cy, r, base)
            c.drawCircle(cx, cy, r, ring)
            c.drawCircle(cx + kx * r * 0.6f, cy + ky * r * 0.6f, r * 0.35f, knob)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val r = minOf(width, height) / 2f
                    var dx = (e.x - width / 2f) / (r * 0.6f)
                    var dy = (e.y - height / 2f) / (r * 0.6f)
                    val len = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
                    if (len > 1f) { dx /= len; dy /= len }
                    kx = dx; ky = dy
                    invalidate()
                    cb(dx, dy, false)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    kx = 0f; ky = 0f
                    invalidate()
                    cb(0f, 0f, true)
                }
            }
            return true
        }
    }
}
