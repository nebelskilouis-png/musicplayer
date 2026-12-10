package com.example.wecker

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

object C {
    val BG = 0xFF0E0E10.toInt()
    val SURFACE = 0xFF1B1B1F.toInt()
    val SURFACE2 = 0xFF2A2A30.toInt()
    val TEXT = 0xFFF2F2F4.toInt()
    val MUTED = 0xFF9B9BA4.toInt()
    val FAINT = 0xFF55555C.toInt()
    val ACCENT = 0xFFFF8A00.toInt()
    val ACCENT2 = 0xFFFF5E3A.toInt()
    val ACCENT_DIM = 0xFF3A2812.toInt()
    val RED = 0xFFFF6B6B.toInt()
    val RED_DIM = 0xFF3A1D1F.toInt()
}

object F {
    val light: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val bold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
}

enum class Kind { PRIMARY, TONAL, SURFACE, DANGER, TEXT }

val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun csl(c: Int): ColorStateList = ColorStateList.valueOf(c)

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Int): Float = v * resources.displayMetrics.density

fun lp(w: Int = MATCH, h: Int = WRAP, weight: Float = 0f): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(w, h, weight)

fun Context.txt(s: CharSequence, size: Float = 16f, color: Int = C.TEXT, face: Typeface = F.regular): TextView {
    val t = TextView(this)
    t.text = s
    t.textSize = size
    t.setTextColor(color)
    t.typeface = face
    return t
}

fun Context.vbox(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

fun Context.hbox(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun <T : View> LinearLayout.put(v: T, top: Int = 0, w: Int = MATCH, h: Int = WRAP, weight: Float = 0f): T {
    val p = LinearLayout.LayoutParams(w, h, weight)
    p.topMargin = context.dp(top)
    addView(v, p)
    return v
}

fun Context.space(w: Int, h: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(w), dp(h)) }

fun Context.icon(res: Int, tint: Int, sizeDp: Int = 24): ImageView {
    val i = ImageView(this)
    i.setImageResource(res)
    i.imageTintList = csl(tint)
    i.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    return i
}

fun Context.pill(color: Int, radiusDp: Int = 100): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dpf(radiusDp)
}

fun View.ripple(borderless: Boolean = false) {
    val tv = TypedValue()
    val attr = if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
    context.theme.resolveAttribute(attr, tv, true)
    setBackgroundResource(tv.resourceId)
}

fun Context.button(text: String, kind: Kind = Kind.PRIMARY, iconRes: Int = 0, onClick: () -> Unit): MaterialButton {
    val b = MaterialButton(this)
    b.text = text
    b.isAllCaps = false
    b.textSize = 15f
    b.typeface = F.medium
    b.cornerRadius = dp(16)
    b.minHeight = dp(52)
    b.insetTop = 0
    b.insetBottom = 0
    b.elevation = 0f
    b.stateListAnimator = null
    val bg: Int
    val fg: Int
    when (kind) {
        Kind.PRIMARY -> { bg = C.ACCENT; fg = Color.BLACK }
        Kind.TONAL -> { bg = C.ACCENT_DIM; fg = C.ACCENT }
        Kind.SURFACE -> { bg = C.SURFACE2; fg = C.TEXT }
        Kind.DANGER -> { bg = C.RED_DIM; fg = C.RED }
        Kind.TEXT -> { bg = Color.TRANSPARENT; fg = C.ACCENT }
    }
    b.backgroundTintList = csl(bg)
    b.setTextColor(fg)
    b.rippleColor = csl(0x33FFFFFF)
    if (iconRes != 0) {
        b.setIconResource(iconRes)
        b.iconTint = csl(fg)
        b.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        b.iconPadding = dp(8)
        b.iconSize = dp(20)
    }
    b.setOnClickListener { onClick() }
    return b
}

fun Context.iconButton(res: Int, tint: Int = C.TEXT, onClick: () -> Unit): ImageButton {
    val b = ImageButton(this)
    b.setImageResource(res)
    b.imageTintList = csl(tint)
    b.ripple(borderless = true)
    b.setPadding(dp(12), dp(12), dp(12), dp(12))
    b.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    b.setOnClickListener { onClick() }
    return b
}

fun Context.section(s: String): TextView = txt(s.uppercase(), 12f, C.MUTED, F.medium).apply {
    letterSpacing = 0.12f
    setPadding(dp(6), dp(24), 0, dp(8))
}

fun Context.divider(): View = View(this).apply {
    setBackgroundColor(C.SURFACE2)
    layoutParams = LinearLayout.LayoutParams(MATCH, dp(1))
}

/** Abgerundete Karte mit innerem LinearLayout [body]. */
class Card(c: Context, color: Int = C.SURFACE, padDp: Int = 18) : MaterialCardView(c) {
    val body: LinearLayout = LinearLayout(c)

    init {
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(c.dp(padDp), c.dp(padDp - 2), c.dp(padDp), c.dp(padDp - 2))
        radius = c.dpf(22)
        cardElevation = 0f
        strokeWidth = 0
        setCardBackgroundColor(color)
        addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    fun onTap(f: () -> Unit) {
        isClickable = true
        isFocusable = true
        setOnClickListener { f() }
    }
}

/** Grundgerüst einer Seite: Kopfzeile + scrollbarer Inhalt. */
class Screen(a: AppCompatActivity, title: String, back: Boolean, big: Boolean = false) {
    val root = FrameLayout(a)
    val actions = a.hbox()
    val content = a.vbox()
    val titleView: TextView

    init {
        root.setBackgroundColor(C.BG)
        val col = a.vbox()
        val header = a.hbox()
        header.setPadding(a.dp(if (back) 4 else 20), a.dp(if (big) 20 else 8), a.dp(8), a.dp(8))
        if (back) header.addView(a.iconButton(R.drawable.ic_back) { a.finish() })
        titleView = a.txt(title, if (big) 32f else 22f, C.TEXT, F.bold)
        titleView.setPadding(a.dp(if (back) 4 else 0), 0, 0, 0)
        header.addView(titleView, lp(0, WRAP, 1f))
        header.addView(actions)
        col.addView(header, lp())
        val scroll = ScrollView(a)
        scroll.isVerticalScrollBarEnabled = false
        scroll.isFillViewport = true
        content.setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(40))
        scroll.addView(content)
        col.addView(scroll, lp(MATCH, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        a.setContentView(root)
    }
}

fun Context.switchRow(title: String, sub: String?, on: Boolean, set: (Boolean) -> Unit): LinearLayout {
    val row = hbox()
    row.setPadding(0, dp(10), 0, dp(10))
    val t = vbox()
    t.addView(txt(title, 16f))
    if (sub != null) t.addView(txt(sub, 13f, C.MUTED))
    row.addView(t, lp(0, WRAP, 1f))
    val sw = MaterialSwitch(this)
    sw.isChecked = on
    sw.setOnCheckedChangeListener { _, v -> set(v) }
    row.addView(sw)
    row.setOnClickListener { sw.toggle() }
    return row
}

fun Context.sliderRow(
    title: String, from: Float, to: Float, step: Float, value: Float,
    show: (Int) -> String, set: (Int) -> Unit
): LinearLayout {
    val box = vbox()
    box.setPadding(0, dp(8), 0, 0)
    val head = hbox()
    val vt = txt(show(value.toInt()), 15f, C.ACCENT, F.medium)
    head.addView(txt(title, 16f), lp(0, WRAP, 1f))
    head.addView(vt)
    box.addView(head)
    val s = Slider(this)
    s.valueFrom = from
    s.valueTo = to
    s.stepSize = step
    val clamped = value.coerceIn(from, to)
    s.value = from + Math.round((clamped - from) / step) * step
    s.setLabelFormatter { v -> show(v.toInt()) }
    s.addOnChangeListener { _, v, _ ->
        vt.text = show(v.toInt())
        set(v.toInt())
    }
    box.addView(s, lp())
    return box
}

fun Context.navRow(title: String, value: String, onClick: () -> Unit): LinearLayout {
    val row = hbox()
    row.setPadding(0, dp(14), 0, dp(14))
    row.addView(txt(title, 16f), lp(0, WRAP, 1f))
    row.addView(txt(value, 15f, C.MUTED))
    row.addView(icon(R.drawable.ic_chevron, C.MUTED, 20))
    row.ripple()
    row.setOnClickListener { onClick() }
    return row
}

/** Knopf für die Taschenlampe; [style] färbt ihn je nach Zustand. */
fun Context.torchButton(onClick: () -> Unit): MaterialButton {
    val b = button("Licht", Kind.SURFACE, R.drawable.ic_flashlight, onClick)
    b.minHeight = dp(48)
    return b
}

fun MaterialButton.styleTorch(on: Boolean) {
    val bg = if (on) C.ACCENT else C.SURFACE2
    val fg = if (on) android.graphics.Color.BLACK else C.TEXT
    backgroundTintList = csl(bg)
    setTextColor(fg)
    iconTint = csl(fg)
    text = if (on) "Licht an" else "Licht"
}

fun Context.toast(s: String) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}

fun Context.confirm(title: String?, msg: String, yes: String = "Ja", action: () -> Unit) {
    val b = MaterialAlertDialogBuilder(this)
    if (title != null) b.setTitle(title)
    b.setMessage(msg)
        .setPositiveButton(yes) { _, _ -> action() }
        .setNegativeButton("Abbrechen", null)
        .show()
}
