package com.example.wecker

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class EditActivity : AppCompatActivity() {

    private lateinit var s: Screen
    private lateinit var a: Alarm
    private var isNew = false
    private lateinit var nameLayout: TextInputLayout
    private lateinit var nameEdit: TextInputEditText
    private var preview: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Prefs(this)
        val id = intent.getIntExtra("id", -1)
        val found = p.alarms().firstOrNull { it.id == id }
        isNew = found == null
        a = found ?: Alarm(id = p.newId())

        s = Screen(this, if (isNew) "Neuer Wecker" else "Wecker bearbeiten", back = true)
        s.actions.addView(button("Speichern", Kind.TEXT) { save() })

        nameLayout = TextInputLayout(this)
        nameLayout.hint = "Name"
        nameLayout.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        val r = dpf(14)
        nameLayout.setBoxCornerRadii(r, r, r, r)
        nameLayout.boxStrokeColor = C.ACCENT
        nameEdit = TextInputEditText(nameLayout.context)
        nameEdit.setText(a.label)
        nameEdit.setSingleLine()
        nameEdit.setTextColor(C.TEXT)
        nameLayout.addView(nameEdit)

        render()
    }

    private fun render() {
        val c = s.content
        c.removeAllViews()

        // Zeitraum
        val tc = Card(this)
        tc.body.addView(txt("Zeitraum", 13f, C.MUTED, F.medium))
        val tiles = hbox()
        tiles.addView(timeTile("VON", a.start, "") {
            pickTime("Erster Wecker", a.start) { a.start = it }
        }, lp(0, WRAP, 1f))
        tiles.addView(space(10, 1))
        tiles.addView(timeTile("BIS", a.end, if (a.end < a.start) "+1 Tag" else "") {
            pickTime("Letzter Wecker", a.end) { a.end = it }
        }, lp(0, WRAP, 1f))
        tc.body.put(tiles, 10)
        tc.body.put(sliderRow("Abstand", 1f, 60f, 1f, a.interval.toFloat(), { "alle $it Min" }) {
            a.interval = it
            updatePreview()
        }, 12)
        val pv = txt("", 13f, C.MUTED)
        preview = pv
        tc.body.put(pv, 2)
        updatePreview()
        c.put(tc, 8)

        // Tage
        val dc = Card(this)
        dc.body.addView(txt("Wiederholen", 13f, C.MUTED, F.medium))
        val row = hbox()
        for (i in 0..6) {
            val on = (a.days and (1 shl i)) != 0
            val t = txt(Fmt.dayNames[i], 14f, if (on) Color.BLACK else C.TEXT, if (on) F.bold else F.regular)
            t.gravity = Gravity.CENTER
            t.background = pill(if (on) C.ACCENT else C.SURFACE2)
            t.setOnClickListener {
                a.days = a.days xor (1 shl i)
                render()
            }
            val l = LinearLayout.LayoutParams(0, dp(42), 1f)
            l.setMargins(dp(2), 0, dp(2), 0)
            row.addView(t, l)
        }
        dc.body.put(row, 12)
        val presets = hbox()
        fun preset(name: String, mask: Int) {
            val b = button(name, if (a.days == mask) Kind.TONAL else Kind.SURFACE) {
                a.days = mask
                render()
            }
            b.minHeight = dp(40)
            b.textSize = 13f
            presets.addView(b, lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        preset("Mo–Fr", 31)
        preset("Täglich", 127)
        preset("Wochenende", 96)
        dc.body.put(presets, 10)
        c.put(dc, 10)

        // Wach-Check
        val wc = Card(this)
        wc.body.addView(switchRow(
            "Wach-Check",
            "Nur Vibration, kein Ton – mit einem Tipp bestätigen. Verpasst? Dann klingelt er laut.",
            a.check
        ) {
            a.check = it
            s.content.post { render() }
        })
        if (a.check) {
            wc.body.put(sliderRow("Laut nach", 1f, 10f, 1f, a.checkMin.toFloat(), { "$it Min" }) {
                a.checkMin = it
            }, 4)
        }
        c.put(wc, 10)

        // Name
        val nc = Card(this)
        (nameLayout.parent as? ViewGroup)?.removeView(nameLayout)
        nc.body.addView(nameLayout, lp())
        c.put(nc, 10)

        // Pause
        val pc = Card(this)
        val head = hbox()
        head.addView(icon(R.drawable.ic_pause, if (a.pausedUntil > System.currentTimeMillis()) C.ACCENT else C.MUTED, 22))
        val col = vbox()
        col.setPadding(dp(12), 0, 0, 0)
        if (a.pausedUntil > System.currentTimeMillis()) {
            col.addView(txt("Pausiert", 16f, C.ACCENT, F.bold))
            col.addView(txt("Klingelt automatisch wieder ab ${Fmt.date(a.pausedUntil)}", 14f, C.TEXT))
            head.addView(col, lp(0, WRAP, 1f))
            pc.body.addView(head)
            pc.body.put(button("Pause beenden", Kind.SURFACE) {
                a.pausedUntil = 0
                render()
            }, 12)
        } else {
            col.addView(txt("Pause", 16f, C.TEXT, F.medium))
            col.addView(txt("Für Urlaub oder freie Tage. Danach geht der Wecker von selbst wieder an.", 13f, C.MUTED))
            head.addView(col, lp(0, WRAP, 1f))
            pc.body.addView(head)
            pc.body.put(button("Pausieren bis …", Kind.TONAL, R.drawable.ic_pause) { pickPause() }, 12)
        }
        c.put(pc, 10)

        c.put(button("Speichern", Kind.PRIMARY) { save() }, 20)
        if (!isNew) {
            c.put(button("Wecker löschen", Kind.DANGER, R.drawable.ic_delete) {
                confirm("Löschen?", "Diesen Wecker wirklich löschen?", "Löschen") {
                    Prefs(this).delete(a.id)
                    Scheduler.reschedule(this)
                    finish()
                }
            }, 10)
        }
    }

    private fun updatePreview() {
        val times = Scheduler.times(a.copy(days = 127), LocalDate.now())
        val more = if (times.size > 10) " …" else ""
        preview?.text = "Klingelt ${times.size}×:  " + times.take(10).joinToString(" · ") { Fmt.time(it) } + more
    }

    private fun timeTile(cap: String, min: Int, extra: String, onClick: () -> Unit): Card {
        val card = Card(this, C.SURFACE2, 14)
        card.onTap(onClick)
        card.body.addView(txt(cap, 11f, C.MUTED, F.medium).apply { letterSpacing = 0.12f })
        val row = hbox()
        row.addView(txt(Fmt.hm(min), 36f, C.TEXT, F.light).apply { includeFontPadding = false })
        if (extra.isNotEmpty()) row.addView(txt("  $extra", 12f, C.ACCENT, F.medium))
        card.body.addView(row)
        return card
    }

    private fun pickTime(title: String, cur: Int, set: (Int) -> Unit) {
        val tp = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(cur / 60)
            .setMinute(cur % 60)
            .setTitleText(title)
            .build()
        tp.addOnPositiveButtonClickListener {
            set(tp.hour * 60 + tp.minute)
            render()
        }
        tp.show(supportFragmentManager, "time")
    }

    private fun pickPause() {
        val tomorrow = LocalDate.now().plusDays(1)
        val utc = tomorrow.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val constraints = CalendarConstraints.Builder()
            .setValidator(DateValidatorPointForward.from(utc))
            .build()
        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText("Wieder klingeln ab")
            .setSelection(utc)
            .setCalendarConstraints(constraints)
            .build()
        picker.addOnPositiveButtonClickListener { sel ->
            val d = Instant.ofEpochMilli(sel).atZone(ZoneOffset.UTC).toLocalDate()
            a.pausedUntil = Fmt.startOfDay(d)
            render()
        }
        picker.show(supportFragmentManager, "pause")
    }

    private fun save() {
        if (a.days == 0) {
            toast("Bitte mindestens einen Tag auswählen")
            return
        }
        a.label = nameEdit.text?.toString()?.trim().orEmpty().ifBlank { "Wecker" }
        val p = Prefs(this)
        p.upsert(a)
        Scheduler.reschedule(this)
        val t = Scheduler.next(a, System.currentTimeMillis(), p.skipUntil)
        toast(if (t == null) "Gespeichert" else "Nächstes Klingeln: " + Fmt.moment(t) + " (" + Fmt.until(t) + ")")
        finish()
    }
}
