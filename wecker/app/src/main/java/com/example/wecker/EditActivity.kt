package com.example.wecker

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate

class EditActivity : Activity() {

    private lateinit var a: Alarm
    private var isNew = false
    private lateinit var root: LinearLayout
    private lateinit var name: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Prefs(this)
        val id = intent.getIntExtra("id", -1)
        val found = p.alarms().firstOrNull { it.id == id }
        isNew = found == null
        a = found ?: Alarm(id = p.newId())
        title = if (isNew) "Neuer Wecker" else "Wecker bearbeiten"
        root = page()
        name = EditText(this)
        name.setText(a.label)
        name.setTextColor(Color.WHITE)
        name.hint = "Name"
        name.setSingleLine()
        name.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                a.label = s?.toString() ?: ""
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        render()
    }

    private fun render() {
        root.removeAllViews()
        root.add(label("Name", 14f, color = GRAY), 0)
        root.add(name, 0)

        root.add(label("Zeitraum", 14f, color = GRAY), 20)
        root.add(btn("Erster Wecker:  " + Fmt.hm(a.start)) {
            pickTime(a.start) { a.start = it }
        })
        val nextDay = if (a.end < a.start) "  (nächster Tag)" else ""
        root.add(btn("Letzter Wecker:  " + Fmt.hm(a.end) + nextDay) {
            pickTime(a.end) { a.end = it }
        })
        root.add(btn("Abstand:  alle ${a.interval} Min") {
            pickValue("Abstand", (1..60).toList(), a.interval, { "$it Min" }) {
                a.interval = it
                render()
            }
        })
        val times = Scheduler.times(a.copy(days = 127), LocalDate.now())
        val more = if (times.size > 12) " …" else ""
        root.add(label("Klingelt ${times.size}×: " + times.take(12).joinToString(", ") { Fmt.time(it) } + more,
            14f, color = GRAY))

        root.add(label("Tage", 14f, color = GRAY), 20)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0..6) {
            val on = (a.days and (1 shl i)) != 0
            val t = TextView(this)
            t.text = Fmt.dayNames[i]
            t.gravity = Gravity.CENTER
            t.textSize = 15f
            t.setTextColor(if (on) Color.BLACK else Color.WHITE)
            val bg = GradientDrawable()
            bg.cornerRadius = dp(22).toFloat()
            bg.setColor(if (on) ACCENT else 0xFF333333.toInt())
            t.background = bg
            t.setOnClickListener {
                a.days = a.days xor (1 shl i)
                render()
            }
            val lp = LinearLayout.LayoutParams(0, dp(44), 1f)
            lp.setMargins(dp(2), 0, dp(2), 0)
            row.addView(t, lp)
        }
        root.add(row, 4)

        root.add(label("Pause", 14f, color = GRAY), 20)
        if (a.pausedUntil > System.currentTimeMillis()) {
            root.add(label("Pausiert – klingelt wieder ab ${Fmt.date(a.pausedUntil)}", 16f, color = ACCENT), 0)
            root.add(btn("Pause beenden") {
                a.pausedUntil = 0
                render()
            })
        } else {
            root.add(btn("Pausieren bis …") { pickPause() }, 0)
            root.add(label("Danach klingelt der Wecker automatisch wieder.", 13f, color = GRAY), 0)
        }

        root.add(btn("Speichern") { save() }, 28)
        if (!isNew) {
            root.add(btn("Löschen") {
                confirm("Wecker löschen?") {
                    Prefs(this).delete(a.id)
                    Scheduler.reschedule(this)
                    finish()
                }
            })
        }
    }

    private fun pickTime(cur: Int, set: (Int) -> Unit) {
        TimePickerDialog(this, { _, hh, mm ->
            set(hh * 60 + mm)
            render()
        }, cur / 60, cur % 60, true).show()
    }

    private fun pickPause() {
        val t = LocalDate.now().plusDays(1)
        val dlg = DatePickerDialog(this, { _, y, m, d ->
            a.pausedUntil = Fmt.startOfDay(LocalDate.of(y, m + 1, d))
            render()
        }, t.year, t.monthValue - 1, t.dayOfMonth)
        dlg.setTitle("Wieder klingeln ab:")
        dlg.datePicker.minDate = Fmt.startOfDay(t)
        dlg.show()
    }

    private fun save() {
        if (a.days == 0) {
            toast("Bitte mindestens einen Tag auswählen")
            return
        }
        if (a.label.isBlank()) a.label = "Wecker"
        val p = Prefs(this)
        p.upsert(a)
        Scheduler.reschedule(this)
        val t = Scheduler.next(a, System.currentTimeMillis(), p.skipUntil)
        toast(if (t == null) "Gespeichert" else "Nächstes Klingeln: " + Fmt.moment(t))
        finish()
    }
}
