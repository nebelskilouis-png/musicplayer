package com.example.wecker

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

val ACCENT: Int = 0xFFFF8A00.toInt()
val GRAY: Int = 0xFFAAAAAA.toInt()
val RED: Int = 0xFFFF5252.toInt()

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun Context.label(text: String, size: Float = 16f, bold: Boolean = false, color: Int = Color.WHITE): TextView =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(0, dp(2), 0, dp(2))
    }

fun Context.btn(text: String, onClick: () -> Unit): Button =
    Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        setOnClickListener { onClick() }
    }

fun Context.check(text: String, on: Boolean, set: (Boolean) -> Unit): CheckBox =
    CheckBox(this).apply {
        this.text = text
        isChecked = on
        textSize = 16f
        setTextColor(Color.WHITE)
        setOnCheckedChangeListener { _, v -> set(v) }
    }

fun Context.rounded(color: Int, radiusDp: Int = 14): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

fun Context.card(): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(0xFF242424.toInt())
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

fun <T : View> LinearLayout.add(v: T, topDp: Int = 8): T {
    val lp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
    lp.topMargin = context.dp(topDp)
    addView(v, lp)
    return v
}

fun Activity.page(): LinearLayout {
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(40))
    }
    val sv = ScrollView(this).apply {
        setBackgroundColor(0xFF121212.toInt())
        addView(root)
    }
    setContentView(sv)
    return root
}

fun Context.toast(s: String) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}

fun Activity.confirm(msg: String, yes: String = "Ja", action: () -> Unit) {
    AlertDialog.Builder(this)
        .setMessage(msg)
        .setPositiveButton(yes) { _, _ -> action() }
        .setNegativeButton("Abbrechen", null)
        .show()
}

fun Activity.pickValue(title: String, values: List<Int>, cur: Int, show: (Int) -> String, set: (Int) -> Unit) {
    val np = NumberPicker(this)
    np.minValue = 0
    np.maxValue = values.size - 1
    np.displayedValues = values.map(show).toTypedArray()
    np.value = values.indexOf(cur).coerceAtLeast(0)
    np.wrapSelectorWheel = false
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(np)
        .setPositiveButton("OK") { _, _ -> set(values[np.value]) }
        .setNegativeButton("Abbrechen", null)
        .show()
}
