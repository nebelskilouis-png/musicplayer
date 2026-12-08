package com.example.musicplayer

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.os.Handler
import android.os.Looper

/** Einstellungen der Uhr-App. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("kobalt_wear", Context.MODE_PRIVATE)
    fun bool(c: Context, k: String, def: Boolean) = sp(c).getBoolean(k, def)
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
    fun int(c: Context, k: String, def: Int) = sp(c).getInt(k, def)
    fun setInt(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun str(c: Context, k: String, def: String) = sp(c).getString(k, def) ?: def
    fun setStr(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()

    fun showRepeat(c: Context) = bool(c, "show_repeat", true)
    fun skipSec(c: Context) = int(c, "skip_sec", 10)
    fun crownStep(c: Context) = int(c, "crown_step", 30)      // dp pro Lautstärke-Stufe
    fun volBar(c: Context) = bool(c, "vol_bar", true)
    fun coverBg(c: Context) = bool(c, "cover_bg", true)
    fun keepOn(c: Context) = bool(c, "keep_on", false)       // aus = Handgelenk-Sperre geht
    fun startMode(c: Context) = str(c, "start_mode", "choose") // choose / remote / local
    fun showClock(c: Context) = bool(c, "show_clock", true)
    fun swipeBack(c: Context) = bool(c, "swipe_back", true)  // Listen: zurückscrollen schließt
}

/** Kleine Helfer für die Uhr-Oberfläche (ohne XML-Layouts). */
object Ui {
    const val BG = 0xFF000000.toInt()
    const val ACCENT = 0xFF1E50E0.toInt()
    const val LIGHT = 0xFF5B8CFF.toInt()
    const val GREY = 0xFFB3B3B3.toInt()
    const val ROW = 0xFF1C2B4F.toInt()
    const val ELEVATED = 0xFF282828.toInt()

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun text(
        c: Context,
        s: String,
        sp: Float,
        color: Int = Color.WHITE,
        bold: Boolean = false,
        lines: Int = 1,
    ) = TextView(c).apply {
        text = s
        textSize = sp
        setTextColor(color)
        gravity = Gravity.CENTER
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    fun rounded(c: Context, color: Int, radiusDp: Int = 24) = GradientDrawable().apply {
        cornerRadius = dp(c, radiusDp).toFloat()
        setColor(color)
    }

    fun haptic(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** Runder Knopf mit System-Symbol. */
    fun iconButton(c: Context, res: Int, sizeDp: Int, filled: Boolean, onClick: (View) -> Unit) =
        ImageButton(c).apply {
            setImageResource(res)
            setColorFilter(Color.WHITE)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            val pad = dp(c, sizeDp / 5)
            setPadding(pad, pad, pad, pad)
            background = oval(if (filled) ACCENT else 0x33FFFFFF)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)).apply {
                setMargins(dp(c, 4), 0, dp(c, 4), 0)
            }
            setOnClickListener { haptic(it); onClick(it) }
        }

    /** Runder Knopf mit Text/Zeichen. */
    fun textButton(c: Context, label: String, sizeDp: Int, sp: Float, onClick: (View) -> Unit) =
        text(c, label, sp, bold = true).apply {
            background = oval(0x33FFFFFF)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)).apply {
                setMargins(dp(c, 6), 0, dp(c, 6), 0)
            }
            setOnClickListener { haptic(it); onClick(it) }
        }

    /** Breiter Knopf mit Text. */
    fun pill(c: Context, label: String, color: Int = ROW, onClick: (View) -> Unit) =
        text(c, label, 15f, bold = true).apply {
            background = rounded(c, color)
            setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(c, 18), dp(c, 5), dp(c, 18), dp(c, 5)) }
            setOnClickListener { haptic(it); onClick(it) }
        }

    /** Kleines Symbol ohne Hintergrund. */
    fun smallIcon(c: Context, res: Int, sizeDp: Int = 36, onClick: (View) -> Unit) =
        ImageButton(c).apply {
            setImageResource(res)
            setColorFilter(Color.WHITE)
            background = null
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            val pad = dp(c, sizeDp / 6)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)).apply {
                setMargins(dp(c, 8), 0, dp(c, 8), 0)
            }
            setOnClickListener { haptic(it); onClick(it) }
        }

    /** Symbol ohne Hintergrund: Tippen = onClick, Gedrückthalten = onHold wiederholt (z. B. Spulen). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun holdIcon(c: Context, res: Int, sizeDp: Int, onClick: () -> Unit, onHold: () -> Unit) =
        ImageButton(c).apply {
            setImageResource(res)
            setColorFilter(Color.WHITE)
            background = null
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            val pad = dp(c, sizeDp / 6)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
            val h = Handler(Looper.getMainLooper())
            var held = false
            val repeat = object : Runnable {
                override fun run() {
                    held = true
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    onHold()
                    h.postDelayed(this, 600)
                }
            }
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        held = false
                        v.alpha = 0.5f
                        h.postDelayed(repeat, 450)
                    }
                    MotionEvent.ACTION_UP -> {
                        h.removeCallbacks(repeat)
                        v.alpha = 1f
                        val inside = ev.x >= 0 && ev.y >= 0 && ev.x <= v.width && ev.y <= v.height
                        if (!held && inside) { haptic(v); onClick() }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        h.removeCallbacks(repeat)
                        v.alpha = 1f
                    }
                }
                true
            }
        }

    /** Inhalt setzen – mit Uhrzeit ganz oben am Rand (ist ja eine Uhr). */
    fun setContent(a: Activity, v: View) {
        val f = android.widget.FrameLayout(a).apply { setBackgroundColor(BG) }
        f.addView(v, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val clock = android.widget.TextClock(a).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(a, BG, 10)
            setPadding(dp(a, 8), dp(a, 3), dp(a, 8), dp(a, 1))
        }
        f.addView(clock, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ))
        if (!Prefs.showClock(a)) clock.visibility = View.GONE
        a.setContentView(f)
        v.requestFocus()
    }

    fun row(c: Context, horizontal: Boolean = true) = LinearLayout(c).apply {
        orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }

    /** Mit der Krone scrollen. */
    fun enableRotary(v: View, scroll: (Int) -> Unit) {
        v.isFocusable = true
        v.isFocusableInTouchMode = true
        v.setOnGenericMotionListener { view, ev ->
            if (ev.action == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                val f = ViewConfiguration.get(view.context).scaledVerticalScrollFactor
                scroll((-ev.getAxisValue(MotionEvent.AXIS_SCROLL) * f).toInt())
                true
            } else {
                false
            }
        }
        v.requestFocus()
    }
}

/** Eine Zeile in einer Liste. */
data class Row(
    val title: String,
    val sub: String? = null,
    val header: Boolean = false,
    val highlight: Boolean = false,
    val dim: Boolean = false,
)

/** Einfache, rund-taugliche Liste mit Kronen-Scrollen. */
class RowList(private val activity: Activity, title: String) {
    private var rows: List<Row> = emptyList()
    var onClick: (Int) -> Unit = {}
    var onLongClick: ((Int) -> Unit)? = null
    /** Oben weiter nach unten ziehen bzw. unten weiter nach oben ziehen = zurück. */
    var onPullDownAtTop: (() -> Unit)? = null
    var onPullUpAtBottom: (() -> Unit)? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val r = rows[position]
            val c = activity
            val box = (convertView as? LinearLayout) ?: LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                addView(Ui.text(c, "", 15f).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
                addView(Ui.text(c, "", 12f, Ui.GREY).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
            }
            val t = box.getChildAt(0) as TextView
            val s = box.getChildAt(1) as TextView
            t.text = r.title
            t.setTextColor(if (r.highlight || r.header) Ui.LIGHT else Color.WHITE)
            t.typeface = if (r.header) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            t.textSize = if (r.header) 14f else 15f
            s.text = r.sub ?: ""
            s.visibility = if (r.sub.isNullOrEmpty()) View.GONE else View.VISIBLE
            box.alpha = if (r.dim) 0.45f else 1f
            val p = Ui.dp(c, 10)
            box.setPadding(Ui.dp(c, 18), p, Ui.dp(c, 18), p)
            box.background = if (r.header) Ui.rounded(c, Ui.ELEVATED, 12) else null
            return box
        }
    }

    private val header = Ui.text(activity, title, 16f, Ui.LIGHT, bold = true).apply {
        setPadding(0, 0, 0, Ui.dp(activity, 8))
    }

    fun setTitle(t: String) {
        header.text = t
    }

    val view: ListView = ListView(activity).apply {
        setBackgroundColor(Ui.BG)
        divider = null
        dividerHeight = Ui.dp(activity, 2)
        val side = Ui.dp(activity, 12)
        val h = activity.resources.displayMetrics.heightPixels
        setPadding(side, h / 6, side, h / 4)
        clipToPadding = false
        isVerticalScrollBarEnabled = true
        addHeaderView(header, null, false)
        this.adapter = this@RowList.adapter
        setOnItemClickListener { _, v, pos, _ ->
            val i = pos - headerViewsCount
            if (i in rows.indices) {
                Ui.haptic(v)
                onClick(i)
            }
        }
        setOnItemLongClickListener { _, v, pos, _ ->
            val i = pos - headerViewsCount
            val l = onLongClick
            if (l != null && i in rows.indices) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                l(i)
                true
            } else {
                false
            }
        }
    }

    init {
        Ui.enableRotary(view) { view.scrollListBy(it) }
        var y0 = 0f
        var x0 = 0f
        var atTop = false
        var atBottom = false
        var fired = false
        val dist = Ui.dp(activity, 50)
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    y0 = ev.y; x0 = ev.x; fired = false
                    atTop = !view.canScrollVertically(-1)
                    atBottom = !view.canScrollVertically(1)
                }
                MotionEvent.ACTION_MOVE -> if (!fired && Prefs.swipeBack(activity)) {
                    val dy = ev.y - y0
                    val dx = ev.x - x0
                    if (kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.5f) {
                        val down = onPullDownAtTop
                        val up = onPullUpAtBottom
                        if (dy > dist && atTop && down != null) { fired = true; Ui.haptic(v); down() }
                        else if (dy < -dist && atBottom && up != null) { fired = true; Ui.haptic(v); up() }
                    }
                }
            }
            false
        }
    }

    fun set(list: List<Row>) {
        rows = list
        adapter.notifyDataSetChanged()
    }

    fun scrollTo(i: Int) {
        if (i in rows.indices) view.setSelectionFromTop(i + view.headerViewsCount, activity.resources.displayMetrics.heightPixels / 4)
    }
}
