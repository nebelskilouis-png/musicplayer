package de.schreiner.erinermich

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.snackbar.Snackbar

class MainActivity : AppCompatActivity() {

    private lateinit var store: Store
    private lateinit var content: LinearLayout
    private lateinit var bottom: View
    private var showDone = false

    // Nachricht beantwortet, während die App offen ist: Liste sofort auffrischen
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        content.post { render() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Notif.ensureChannel(this)

        val root = vbox()
        root.setBackgroundColor(C.INK)
        val head = hbox()
        head.setPadding(dp(20), dp(18), dp(8), dp(6))
        head.put(txt("ErinerMich", 28f, C.TEXT, F.bold), w = 0, weight = 1f)
        head.addView(iconButton(R.drawable.ic_settings, "Einstellungen") { settings() })
        root.addView(head)

        content = vbox()
        content.setPadding(dp(16), dp(6), dp(16), dp(24))
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.addView(content)
        root.put(scroll, h = 0, weight = 1f)

        val bar = vbox()
        bar.setPadding(dp(16), dp(8), dp(16), dp(16))
        val add = button("Neue Erinnerung", C.NOTE, C.INK, R.drawable.ic_add) {
            startActivity(Intent(this, EditActivity::class.java))
        }
        add.textSize = 18f
        add.minHeight = dp(60)
        bar.put(add)
        root.addView(bar)
        bottom = bar
        setContentView(root)

        if (needsNotifPermission()) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent) {
        val id = i.getIntExtra("choose", -1)
        if (id < 0) return
        i.removeExtra("choose")
        store.get(id)?.let { r -> if (r.open > 0) content.post { if (!isFinishing) choose(r) } }
    }

    override fun onResume() {
        super.onResume()
        store.sp.registerOnSharedPreferenceChangeListener(changed)
        Engine.tick(this)
        render()
    }

    override fun onPause() {
        super.onPause()
        store.sp.unregisterOnSharedPreferenceChangeListener(changed)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    // ---------------------------------------------------------------- Liste

    private fun render() {
        content.removeAllViews()
        warnings()
        val all = store.all()
        val open = all.filter { it.open > 0 }.sortedByDescending { it.open }
        val plan = all.filter { it.open == 0L && it.next() > 0 }.sortedBy { it.next() }
        val done = all.filter { it.done > 0 }.sortedByDescending { it.done }

        for (r in open) content.put(note(r), top = 10)

        if (open.isEmpty() && plan.isEmpty()) {
            val box = vbox()
            box.gravity = Gravity.CENTER
            box.addView(icon(R.drawable.ic_bell, C.BOARD2, 72))
            box.put(txt("Nichts offen", 22f, C.TEXT, F.bold), top = 14, w = WRAP)
            box.put(txt("Tippe unten auf „Neue Erinnerung“.", 16f, C.MUTED), top = 4, w = WRAP)
            content.put(box, top = 40, h = if (done.isEmpty()) 0 else WRAP, weight = if (done.isEmpty()) 1f else 0f)
        }

        var day = ""
        for (r in plan) {
            val d = Fmt.dayLong(r.next())
            if (d != day) {
                content.put(txt(d, 18f, C.MUTED, F.bold).apply { setPadding(dp(4), 0, 0, 0) }, top = 24)
                day = d
            }
            content.put(row(r, r.next()), top = 8)
        }

        if (done.isNotEmpty()) {
            val h = hbox()
            h.setPadding(dp(4), dp(10), dp(4), dp(10))
            h.put(txt("Erledigt (${done.size})", 16f, C.MUTED, F.medium), w = 0, weight = 1f)
            val arrow = icon(R.drawable.ic_chevron, C.MUTED, 22)
            arrow.rotation = if (showDone) 270f else 90f
            h.addView(arrow)
            h.tap(Color.TRANSPARENT, 10) {
                showDone = !showDone
                render()
            }
            content.put(h, top = 24)
            if (showDone) {
                for (r in done) content.put(row(r, r.done), top = 8)
                content.put(button("Erledigte löschen", Color.TRANSPARENT, C.RED, R.drawable.ic_delete) {
                    store.clearDone()
                    render()
                }, top = 8)
            }
        }
    }

    private fun note(r: Reminder): View {
        val n = Note(this)
        n.addView(txt(Fmt.moment(r.open), 15f, C.INK, F.medium))
        n.put(txt(r.text, 24f, C.INK, F.bold), top = 2)
        n.put(button("Erledigt", C.INK, C.TEXT, R.drawable.ic_check) { finish(r) }, top = 16)
        val again = hbox()
        val light = 0x1F12263F
        again.put(button("Nochmal in ${Fmt.span(store.snoozeMin)}", light, C.INK) {
            later(r, System.currentTimeMillis() + store.snoozeMin * 60_000L)
        }, w = 0, weight = 3f)
        again.put(button("Später …", light, C.INK) { choose(r) }, left = 8, w = 0, weight = 2f)
        n.put(again, top = 8)
        n.setOnClickListener { edit(r) }
        return n
    }

    private fun row(r: Reminder, at: Long): View {
        val isDone = r.done > 0
        val h = hbox()
        h.setPadding(dp(16), dp(14), dp(14), dp(14))
        val time = txt(if (isDone) "" else Fmt.time(at), 22f, C.NOTE, F.bold)
        if (isDone) h.addView(icon(R.drawable.ic_check, C.MUTED, 22))
        else h.put(time, w = WRAP)
        val col = vbox()
        val t = txt(r.text, 18f, if (isDone) C.MUTED else C.TEXT)
        if (isDone) t.paintFlags = t.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        col.addView(t)
        if (r.snooze > 0 && r.snooze == r.next()) {
            col.put(txt("Nochmal erinnern", 14f, C.MUTED), top = 2)
        } else if (r.rep != Rep.NONE) {
            val rr = hbox()
            rr.addView(icon(R.drawable.ic_repeat, C.MUTED, 16))
            rr.put(txt(if (r.rep == Rep.DAYS) Days.label(r.days) else r.rep.label, 14f, C.MUTED), left = 6, w = WRAP)
            col.put(rr, top = 2)
        }
        h.put(col, left = 16, w = 0, weight = 1f)
        h.tap(if (isDone) Color.TRANSPARENT else C.BOARD, 10) { edit(r) }
        return h
    }

    private fun edit(r: Reminder) =
        startActivity(Intent(this, EditActivity::class.java).putExtra("id", r.id))

    private fun finish(r: Reminder) {
        Engine.done(this, r.id)
        render()
        Snackbar.make(content, "Erledigt", Snackbar.LENGTH_LONG)
            .setAnchorView(bottom)
            .setAction("Rückgängig") {
                Engine.put(this, r)
                render()
            }
            .show()
    }

    private fun later(r: Reminder, at: Long) {
        Engine.later(this, r.id, at)
        render()
        Snackbar.make(content, "Ich erinnere dich: ${Fmt.moment(at)}", Snackbar.LENGTH_LONG)
            .setAnchorView(bottom)
            .show()
    }

    private fun choose(r: Reminder) {
        val now = System.currentTimeMillis()
        val rows = ArrayList<Pair<String, () -> Unit>>()
        for (m in listOf(5, 30, 60, 180)) {
            rows.add("In ${Fmt.span(m)}" to { later(r, System.currentTimeMillis() + m * 60_000L) })
        }
        for (t in listOf(Times.nextHour(18, now), Times.nextHour(8, now)).sorted()) {
            rows.add(Fmt.moment(t) to { later(r, t) })
        }
        rows.add("Andere Zeit" to {
            val soon = Times.local(System.currentTimeMillis()).plusHours(1)
            pickDate(soon.toLocalDate()) { d ->
                pickTime(soon.hour, soon.minute) { h, m ->
                    val t = Times.ms(d.atTime(h, m))
                    if (t > System.currentTimeMillis()) later(r, t)
                    else Snackbar.make(content, "Diese Zeit ist schon vorbei", Snackbar.LENGTH_LONG)
                        .setAnchorView(bottom).show()
                }
            }
        })
        sheet("Wann nochmal erinnern?", rows)
    }

    // ---------------------------------------------------------------- Einstellungen

    private fun settings() = sheet(
        "Einstellungen",
        listOf(
            "Nochmal erinnern: ${Fmt.span(store.snoozeMin)}" to { pickSnooze() },
            "Ton und Vibration" to {
                startActivity(
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, Notif.CH)
                )
            }
        )
    )

    private fun pickSnooze() = sheet(
        "Nochmal erinnern nach",
        listOf(5, 10, 15, 30, 60).map { m ->
            Fmt.span(m) to {
                store.snoozeMin = m
                Engine.restoreOpen(this)
                render()
            }
        }
    )

    // ---------------------------------------------------------------- Erlaubnisse

    private fun needsNotifPermission() = Build.VERSION.SDK_INT >= 33 &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    private fun warnings() {
        val nm = getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) {
            warn("Nachrichten sind aus. So kann ich dich nicht erinnern.", "Erlauben") {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }
        }
        val am = getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            warn("Genaue Zeiten sind nicht erlaubt.", "Erlauben") {
                openSetting(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            }
        }
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            warn("Der Akku-Sparmodus kann Erinnerungen verspäten.", "Ausnahme erlauben") {
                openSetting(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            }
        }
    }

    private fun warn(text: String, action: String, go: () -> Unit) {
        val h = hbox()
        h.setPadding(dp(16), dp(12), dp(16), dp(12))
        h.addView(icon(R.drawable.ic_warning, C.RED, 24))
        val col = vbox()
        col.addView(txt(text, 16f))
        col.put(txt(action, 16f, C.RED, F.bold), top = 4)
        h.put(col, left = 14, w = 0, weight = 1f)
        h.tap(C.BOARD, 10, go)
        content.put(h, top = 8)
    }

    private fun openSetting(action: String) {
        val uri = Uri.parse("package:$packageName")
        try {
            startActivity(Intent(action, uri))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
        }
    }
}
