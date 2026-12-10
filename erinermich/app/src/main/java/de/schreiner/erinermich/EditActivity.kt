package de.schreiner.erinermich

import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/** Neue Erinnerung oder vorhandene ändern: Text, Wann, Wiederholen. */
class EditActivity : AppCompatActivity() {

    private var old: Reminder? = null
    private lateinit var input: EditText
    private lateinit var form: LinearLayout
    private lateinit var saveBtn: MaterialButton

    private var rel = 10          // "in X Minuten", 0 = feste Zeit
    private var at = 0L
    private var rep = Rep.NONE
    private var days = 0
    private var timeTouched = false
    private var dateTouched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val o = Store(this).get(intent.getIntExtra("id", -1))
        old = o
        if (o != null) {
            rep = o.rep
            days = o.days
            val t = if (o.rep != Rep.NONE) o.due else o.next()
            if (t > 0) {
                rel = 0
                at = t
            } else {
                timeTouched = true // kein Termin mehr: neuer wird gesetzt
            }
        }

        val root = vbox()
        root.setBackgroundColor(C.INK)
        val head = hbox()
        head.setPadding(dp(4), dp(8), dp(8), dp(4))
        head.addView(iconButton(R.drawable.ic_back, "Zurück") { finish() })
        head.put(txt(if (o == null) "Neue Erinnerung" else "Ändern", 22f, C.TEXT, F.bold), left = 4, w = 0, weight = 1f)
        if (o != null) head.addView(iconButton(R.drawable.ic_delete, "Löschen") {
            sheet("Erinnerung löschen?", listOf(
                "Ja, löschen" to {
                    Engine.delete(this, o.id)
                    finish()
                },
                "Nein, behalten" to { }
            ))
        })
        root.addView(head)

        val page = vbox()
        page.setPadding(dp(16), dp(8), dp(16), dp(24))
        input = EditText(this)
        input.hint = "Woran soll ich dich erinnern?"
        input.setHintTextColor(C.MUTED)
        input.setTextColor(C.TEXT)
        input.textSize = 22f
        input.typeface = F.medium
        input.background = shape(C.BOARD, 10)
        input.setPadding(dp(16), dp(16), dp(16), dp(16))
        input.minHeight = dp(96)
        input.gravity = Gravity.TOP
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        input.setText(o?.text ?: "")
        page.put(input)
        form = vbox()
        page.put(form)
        val scroll = ScrollView(this)
        scroll.addView(page)
        root.put(scroll, h = 0, weight = 1f)

        val bar = vbox()
        bar.setPadding(dp(16), dp(8), dp(16), dp(16))
        saveBtn = button("", C.NOTE, C.INK, R.drawable.ic_bell) { save() }
        saveBtn.textSize = 18f
        saveBtn.minHeight = dp(60)
        bar.put(saveBtn)
        root.addView(bar)
        setContentView(root)

        if (o == null) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
            input.requestFocus()
        } else {
            page.isFocusableInTouchMode = true
            page.requestFocus()
        }
        render()
    }

    private fun target(): Long = if (rel > 0) System.currentTimeMillis() + rel * 60_000L else at

    private fun render() {
        form.removeAllViews()
        val now = System.currentTimeMillis()

        form.put(head("Wann?"), top = 24)
        val chips = ArrayList<View>()
        for (m in listOf(10, 30, 60, 180)) {
            chips.add(chip("In ${Fmt.span(m)}", rel == m) { set(m, 0) })
        }
        for (t in listOf(Times.nextHour(18, now), Times.nextHour(8, now)).sorted()) {
            chips.add(chip(Fmt.moment(t), rel == 0 && at == t) { set(0, t) })
        }
        grid(chips)

        val cur = Times.local(target())
        val own = hbox()
        own.put(tile(if (rep == Rep.NONE) "Tag" else "Ab", Fmt.day(target())) {
            pickDate(cur.toLocalDate()) { d ->
                set(0, Times.ms(d.atTime(cur.hour, cur.minute)))
            }
        }, w = 0, weight = 1f)
        own.put(tile("Uhrzeit", Fmt.time(target())) {
            pickTime(cur.hour, cur.minute) { h, m ->
                var d = cur.toLocalDate().atTime(h, m)
                // Uhrzeit heute schon vorbei: dann ist morgen gemeint
                if (Times.ms(d) <= System.currentTimeMillis()) {
                    d = Times.local(System.currentTimeMillis()).toLocalDate().atTime(h, m)
                    if (Times.ms(d) <= System.currentTimeMillis()) d = d.plusDays(1)
                }
                set(0, Times.ms(d))
            }
        }, left = 8, w = 0, weight = 1f)
        form.put(own, top = 8)

        form.put(head("Wie oft?"), top = 24)
        grid(listOf(repChip(Rep.NONE), repChip(Rep.DAILY)))
        grid(listOf(repChip(Rep.DAYS)))
        if (rep == Rep.DAYS) form.put(dayRow(), top = 8)
        grid(listOf(repChip(Rep.MONTHLY), repChip(Rep.YEARLY)))
        if (rep != Rep.NONE) {
            val s = if (rep == Rep.DAYS && days == 0) "Wähle mindestens einen Tag"
            else "Nächstes Mal: ${Fmt.moment(Times.after(minute(target()), rep, now, days))}"
            form.put(txt(s, 16f, C.MUTED).apply { setPadding(dp(4), 0, 0, 0) }, top = 14)
        }

        saveBtn.text = when {
            rep != Rep.NONE -> "Speichern"
            rel > 0 -> "In ${Fmt.span(rel)} erinnern"
            else -> "${Fmt.moment(at)} erinnern"
        }
    }

    private fun minute(ms: Long) = ms / 60_000L * 60_000L

    private fun repChip(r: Rep) = chip(r.label, rep == r) {
        hideKeys()
        rep = r
        if (r == Rep.DAYS && days == 0) days = Days.of(target())
        timeTouched = true
        render()
    }

    /**
     * Tage einer laufenden Serie geändert: ab heute rechnen, nicht erst ab dem nächsten alten Termin.
     * Sonst würde ein neu dazugewählter Tag diese Woche übersprungen.
     */
    private fun fromToday() {
        val o = old ?: return
        if (dateTouched || o.rep == Rep.NONE || o.due == 0L || o.start > System.currentTimeMillis()) return
        at = Times.ms(Times.local(System.currentTimeMillis()).toLocalDate().atTime(Times.local(at).toLocalTime()))
    }

    /** Mo bis So zum An- und Ausschalten. */
    private fun dayRow(): View {
        val row = hbox()
        for (i in 0..6) {
            val on = Days.has(days, i)
            val c = chip(Days.names[i], on) {
                hideKeys()
                days = days xor (1 shl i)
                fromToday()
                timeTouched = true
                render()
            }
            c.contentDescription = Days.full[i] + if (on) ", an" else ", aus"
            row.put(c, left = if (i == 0) 0 else 6, w = 0, h = dp(52), weight = 1f)
        }
        return row
    }

    private fun set(relMin: Int, time: Long) {
        hideKeys()
        rel = relMin
        at = time
        dateTouched = true
        timeTouched = true
        render()
    }

    private fun head(s: String) = txt(s, 18f, C.MUTED, F.bold).apply { setPadding(dp(4), 0, 0, 0) }

    private fun grid(items: List<View>) {
        for (pair in items.chunked(2)) {
            val r = hbox()
            for ((i, v) in pair.withIndex()) r.put(v, left = if (i == 0) 0 else 8, w = 0, h = dp(52), weight = 1f)
            form.put(r, top = 8)
        }
    }

    private fun chip(s: String, on: Boolean, f: () -> Unit): View {
        val t = txt(s, 17f, if (on) C.INK else C.TEXT, if (on) F.bold else F.medium)
        t.gravity = Gravity.CENTER
        t.isSelected = on
        t.tap(if (on) C.NOTE else C.BOARD, 10, f)
        return t
    }

    private fun tile(name: String, value: String, f: () -> Unit): View {
        val b = vbox()
        b.setPadding(dp(16), dp(10), dp(16), dp(12))
        b.addView(txt(name, 14f, C.MUTED))
        b.addView(txt(value, 21f, C.TEXT, F.bold).apply { maxLines = 1 })
        b.tap(Color.TRANSPARENT, 10) {
            hideKeys()
            f()
        }
        b.foreground = shape(Color.TRANSPARENT, 10).apply { setStroke(dp(2), C.BOARD2) }
        return b
    }

    private fun hideKeys() {
        input.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun save() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) {
            toast("Schreib erst rein, woran ich dich erinnern soll")
            input.requestFocus()
            return
        }
        val now = System.currentTimeMillis()
        val o = old
        // Nur der Text geändert: Termin nicht anfassen
        if (o != null && !timeTouched) {
            val fresh = Store(this).get(o.id) ?: o
            fresh.text = text
            Engine.put(this, fresh)
            finish()
            return
        }
        if (rep == Rep.DAYS && days == 0) {
            toast("Wähle mindestens einen Wochentag")
            return
        }
        // Feste Zeiten und Wiederholungen auf die volle Minute
        val t = if (rel > 0 && rep == Rep.NONE) now + rel * 60_000L else minute(target())
        if (rep == Rep.NONE && t <= now) {
            toast("Diese Zeit ist schon vorbei")
            return
        }
        val r = Reminder(id = o?.id ?: Store(this).newId(), text = text, start = t)
        r.plan(t, rep, now, days)
        Engine.put(this, r)
        toast("Ich erinnere dich: ${Fmt.moment(r.next())}")
        finish()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
