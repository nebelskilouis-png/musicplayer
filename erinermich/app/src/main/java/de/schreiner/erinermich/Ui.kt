package de.schreiner.erinermich

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

object C {
    val INK = 0xFF12263F.toInt()
    val BOARD = 0xFF1B3555.toInt()
    val BOARD2 = 0xFF2C4A6E.toInt()
    val TEXT = 0xFFF1F6FB.toInt()
    val MUTED = 0xFFA9BED4.toInt()
    val NOTE = 0xFFFFD34D.toInt()
    val FOLD = 0xFFE0A800.toInt()
    val RED = 0xFFFF9A8A.toInt()
}

object F {
    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val bold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun csl(c: Int): ColorStateList = ColorStateList.valueOf(c)
fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Int): Float = v * resources.displayMetrics.density

fun Context.txt(s: CharSequence, size: Float, color: Int = C.TEXT, face: Typeface = F.regular): TextView {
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

fun <T : View> LinearLayout.put(
    v: T, top: Int = 0, left: Int = 0, w: Int = MATCH, h: Int = WRAP, weight: Float = 0f
): T {
    val p = LinearLayout.LayoutParams(w, h, weight)
    p.topMargin = context.dp(top)
    p.leftMargin = context.dp(left)
    addView(v, p)
    return v
}

fun Context.icon(res: Int, tint: Int, sizeDp: Int = 24): ImageView {
    val i = ImageView(this)
    i.setImageResource(res)
    i.imageTintList = csl(tint)
    i.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    return i
}

fun Context.shape(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dpf(radiusDp)
}

/** Fläche, die beim Antippen reagiert. */
fun View.tap(color: Int, radiusDp: Int, f: () -> Unit) {
    val mask = context.shape(Color.WHITE, radiusDp)
    val content = if (color == Color.TRANSPARENT) null else context.shape(color, radiusDp)
    background = RippleDrawable(csl(0x33FFFFFF), content, mask)
    isFocusable = true
    setOnClickListener { f() }
}

fun Context.button(text: String, bg: Int, fg: Int, iconRes: Int = 0, onClick: () -> Unit): MaterialButton {
    val b = MaterialButton(this)
    b.text = text
    b.isAllCaps = false
    b.letterSpacing = 0f
    b.textSize = 16f
    b.typeface = F.bold
    b.cornerRadius = dp(10)
    b.minHeight = dp(52)
    b.insetTop = 0
    b.insetBottom = 0
    b.stateListAnimator = null
    b.elevation = 0f
    b.backgroundTintList = csl(bg)
    b.setTextColor(fg)
    b.rippleColor = csl(if (bg == C.NOTE) 0x33000000 else 0x33FFFFFF)
    b.setPadding(dp(12), 0, dp(12), 0)
    if (iconRes != 0) {
        b.setIconResource(iconRes)
        b.iconTint = csl(fg)
        b.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        b.iconPadding = dp(8)
        b.iconSize = dp(22)
    }
    b.setOnClickListener { onClick() }
    return b
}

fun Context.iconButton(res: Int, label: String, onClick: () -> Unit): ImageButton {
    val b = ImageButton(this)
    b.setImageResource(res)
    b.imageTintList = csl(C.TEXT)
    b.contentDescription = label
    val tv = TypedValue()
    theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
    b.setBackgroundResource(tv.resourceId)
    b.setPadding(dp(12), dp(12), dp(12), dp(12))
    b.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    b.setOnClickListener { onClick() }
    return b
}

/** Gelber Zettel mit umgeknickter Ecke: steht nur für Erinnerungen, die auf eine Antwort warten. */
class Note(c: Context) : LinearLayout(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paper = Path()
    private val corner = Path()
    private val fold = c.dpf(26)

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        setPadding(c.dp(18), c.dp(14), c.dp(18), c.dp(30))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val r = context.dpf(4)
        val x = w.toFloat()
        val y = h.toFloat()
        paper.reset()
        paper.moveTo(r, 0f)
        paper.lineTo(x - r, 0f)
        paper.quadTo(x, 0f, x, r)
        paper.lineTo(x, y - fold)
        paper.lineTo(x - fold, y)
        paper.lineTo(r, y)
        paper.quadTo(0f, y, 0f, y - r)
        paper.lineTo(0f, r)
        paper.quadTo(0f, 0f, r, 0f)
        paper.close()
        corner.reset()
        corner.moveTo(x, y - fold)
        corner.lineTo(x - fold, y)
        corner.lineTo(x - fold, y - fold + r)
        corner.quadTo(x - fold, y - fold, x - fold + r, y - fold)
        corner.close()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = C.NOTE
        canvas.drawPath(paper, paint)
        paint.color = C.FOLD
        canvas.drawPath(corner, paint)
        super.onDraw(canvas)
    }
}

/** Auswahl von unten: Titel + große Zeilen. */
fun AppCompatActivity.sheet(title: String, rows: List<Pair<String, () -> Unit>>) {
    val d = BottomSheetDialog(this)
    val box = vbox()
    box.setPadding(dp(12), dp(22), dp(12), dp(24))
    box.addView(txt(title, 21f, C.TEXT, F.bold).apply { setPadding(dp(12), 0, dp(12), dp(10)) })
    for ((name, f) in rows) {
        val t = txt(name, 18f)
        t.gravity = Gravity.CENTER_VERTICAL
        t.minHeight = dp(54)
        t.setPadding(dp(12), 0, dp(12), 0)
        t.tap(Color.TRANSPARENT, 10) {
            d.dismiss()
            f()
        }
        box.put(t)
    }
    val scroll = androidx.core.widget.NestedScrollView(this)
    scroll.addView(box)
    d.setContentView(scroll)
    d.behavior.skipCollapsed = true
    d.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
    d.show()
}

fun FragmentActivity.pickDate(cur: LocalDate, set: (LocalDate) -> Unit) {
    fun utc(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val today = LocalDate.now()
    val p = MaterialDatePicker.Builder.datePicker()
        .setTitleText("Tag wählen")
        .setSelection(utc(if (cur.isBefore(today)) today else cur))
        .setCalendarConstraints(
            CalendarConstraints.Builder().setValidator(DateValidatorPointForward.from(utc(today))).build()
        )
        .build()
    p.addOnPositiveButtonClickListener { set(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
    p.show(supportFragmentManager, "date")
}

fun FragmentActivity.pickTime(h: Int, m: Int, set: (Int, Int) -> Unit) {
    val p = MaterialTimePicker.Builder()
        .setTimeFormat(TimeFormat.CLOCK_24H)
        .setHour(h).setMinute(m)
        .setTitleText("Uhrzeit wählen")
        .build()
    p.addOnPositiveButtonClickListener { set(p.hour, p.minute) }
    p.show(supportFragmentManager, "time")
}
