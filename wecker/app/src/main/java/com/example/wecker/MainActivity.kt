package com.example.wecker

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.time.LocalDate

class MainActivity : AppCompatActivity() {

    companion object {
        const val REQ_DOOR = 10
    }

    private lateinit var s: Screen
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            h.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = Screen(this, "Wecker", back = false, big = true)
        s.actions.addView(iconButton(R.drawable.ic_settings, C.TEXT) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })

        val fab = ExtendedFloatingActionButton(this)
        fab.text = "Neuer Wecker"
        fab.isAllCaps = false
        fab.setIconResource(R.drawable.ic_add)
        fab.backgroundTintList = csl(C.ACCENT)
        fab.setTextColor(Color.BLACK)
        fab.iconTint = csl(Color.BLACK)
        fab.typeface = F.medium
        fab.setOnClickListener { startActivity(Intent(this, EditActivity::class.java)) }
        val flp = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END)
        flp.setMargins(dp(16), dp(16), dp(20), dp(28))
        s.root.addView(fab, flp)

        Notif.ensureChannel(this)
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.CAMERA)
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        Scheduler.reschedule(this)
        h.removeCallbacks(tick)
        h.post(tick)
    }

    override fun onPause() {
        super.onPause()
        h.removeCallbacks(tick)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private fun render() {
        val c = s.content
        c.removeAllViews()
        val p = Prefs(this)
        val now = System.currentTimeMillis()

        if (RingService.active) {
            c.put(button("Wecker klingelt – öffnen", Kind.PRIMARY, R.drawable.ic_alarm) {
                startActivity(Intent(this, RingActivity::class.java))
            }, 4)
        }

        c.put(hero(now), 8)

        if (p.skipUntil > now) {
            val card = Card(this, C.ACCENT_DIM)
            val row = hbox()
            row.addView(icon(R.drawable.ic_moon, C.ACCENT, 28))
            val col = vbox()
            col.setPadding(dp(14), 0, 0, 0)
            col.addView(txt("Heute ist Ruhe", 17f, C.ACCENT, F.bold))
            col.addView(txt("Keine Wecker mehr bis Mitternacht. Morgen klingelt alles normal.", 14f, C.TEXT))
            row.addView(col, lp(0, WRAP, 1f))
            card.body.addView(row)
            card.body.put(button("Doch wieder einschalten", Kind.TEXT) {
                p.skipUntil = 0
                Scheduler.reschedule(this)
                render()
            }, 4, WRAP)
            c.put(card, 12)
        } else {
            val row = hbox()
            row.addView(button("Heute aus", Kind.TONAL, R.drawable.ic_moon) {
                confirm("Heute aus?", "Alle restlichen Wecker für heute ausschalten?\n\nMorgen klingeln sie automatisch wieder.", "Heute aus") {
                    p.skipUntil = Fmt.tomorrowStart()
                    Scheduler.reschedule(this)
                    render()
                }
            }, lp(0, WRAP, 1f))
            if (p.doorCode != null) {
                row.addView(space(10, 1))
                row.addView(button("Haustür", Kind.TONAL, R.drawable.ic_door) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        Intent(this, ScanActivity::class.java).putExtra("title", "Haustür-Code scannen"),
                        REQ_DOOR
                    )
                }, lp(0, WRAP, 1f))
            }
            c.put(row, 12)
        }

        warnings(p)

        c.addView(section("Meine Wecker"))
        val list = p.alarms().sortedBy { it.start }
        if (list.isEmpty()) {
            val card = Card(this)
            card.body.gravity = Gravity.CENTER_HORIZONTAL
            card.body.setPadding(dp(18), dp(28), dp(18), dp(28))
            card.body.addView(icon(R.drawable.ic_alarm, C.FAINT, 48))
            card.body.put(txt("Noch kein Wecker", 18f, C.TEXT, F.medium), 10, WRAP)
            card.body.put(txt("Tippe unten auf „Neuer Wecker“.", 14f, C.MUTED), 2, WRAP)
            c.put(card)
        }
        for ((i, a) in list.withIndex()) c.put(alarmCard(a, p, now), if (i == 0) 0 else 10)
        c.addView(View(this), lp(MATCH, dp(96)))
    }

    private fun hero(now: Long): View {
        val card = Card(this, Color.TRANSPARENT, 22)
        val bg = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(C.ACCENT, C.ACCENT2))
        bg.cornerRadius = dpf(22)
        card.body.background = bg
        card.body.setPadding(dp(22), dp(20), dp(22), dp(22))
        val b = card.body
        val dark = 0xB3000000.toInt()
        b.addView(txt("NÄCHSTER WECKER", 12f, dark, F.medium).apply { letterSpacing = 0.12f })
        val n = Scheduler.nextAny(this, now)
        if (n == null) {
            b.put(txt("Keiner geplant", 34f, Color.BLACK, F.bold), 6)
            b.addView(txt("Leg unten einen Wecker an.", 15f, dark))
        } else {
            b.addView(txt(Fmt.time(n.second), 72f, Color.BLACK, F.light).apply { includeFontPadding = false })
            b.addView(txt(Fmt.cap(Fmt.date(n.second)) + "  ·  " + Fmt.until(n.second, now), 16f, Color.BLACK, F.medium))
            b.put(txt(n.first.label, 14f, dark), 2)
        }
        return card
    }

    private fun alarmCard(a: Alarm, p: Prefs, now: Long): View {
        val card = Card(this)
        card.onTap { startActivity(Intent(this, EditActivity::class.java).putExtra("id", a.id)) }
        val b = card.body

        val top = hbox()
        val col = vbox()
        col.addView(txt(Fmt.range(a), 30f, if (a.enabled) C.TEXT else C.MUTED, F.light).apply { includeFontPadding = false })
        val count = Scheduler.times(a.copy(days = 127), LocalDate.now()).size
        val sub = (if (a.start == a.end) "einmal" else "alle ${a.interval} Min · $count×") +
            (if (a.check) "  ·  Wach-Check" else "") + "  ·  " + a.label
        col.put(txt(sub, 14f, C.MUTED), 4)
        top.addView(col, lp(0, WRAP, 1f))

        val sw = MaterialSwitch(this)
        sw.isChecked = a.enabled
        sw.setOnCheckedChangeListener { _, on ->
            if (on) {
                a.enabled = true
                p.upsert(a)
                Scheduler.reschedule(this)
                s.content.post { render() }
            } else {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Ganz ausschalten?")
                    .setMessage("Tipp: Mit „Pausieren“ geht der Wecker nach der Pause von selbst wieder an – so vergisst du ihn nicht.")
                    .setPositiveButton("Ausschalten") { _, _ ->
                        a.enabled = false
                        p.upsert(a)
                        Scheduler.reschedule(this)
                        render()
                    }
                    .setNegativeButton("Abbrechen") { _, _ -> render() }
                    .setOnCancelListener { render() }
                    .show()
            }
        }
        top.addView(sw)
        b.addView(top)

        val days = hbox()
        for (i in 0..6) {
            val on = (a.days and (1 shl i)) != 0
            val t = txt(Fmt.dayNames[i], 13f, if (on && a.enabled) C.ACCENT else C.FAINT, if (on) F.bold else F.regular)
            t.setPadding(0, 0, dp(12), 0)
            days.addView(t)
        }
        b.put(days, 12)

        val status = hbox()
        when {
            !a.enabled -> {
                status.addView(txt("Ausgeschaltet", 13f, C.RED, F.medium))
            }
            a.pausedUntil > now -> {
                status.addView(icon(R.drawable.ic_pause, C.ACCENT, 16))
                status.addView(txt("  Pausiert – wieder ab ${Fmt.date(a.pausedUntil)}", 13f, C.ACCENT, F.medium))
            }
            else -> {
                val t = Scheduler.next(a, now, p.skipUntil)
                status.addView(txt(if (t == null) "–" else "Nächstes Mal ${Fmt.moment(t)}", 13f, C.MUTED))
            }
        }
        b.put(status, 8)
        return card
    }

    private fun warnings(p: Prefs) {
        val c = s.content
        fun warn(text: String, action: String, go: () -> Unit) {
            val card = Card(this, C.RED_DIM, 14)
            val row = hbox()
            row.gravity = Gravity.TOP
            row.addView(icon(R.drawable.ic_warning, C.RED, 22))
            val col = vbox()
            col.setPadding(dp(12), 0, 0, 0)
            col.addView(txt(text, 14f, C.TEXT))
            val btn = button(action, Kind.TEXT) { go() }
            btn.setTextColor(C.RED)
            btn.minHeight = dp(40)
            btn.setPadding(0, 0, dp(8), 0)
            col.put(btn, 2, WRAP)
            row.addView(col, lp(0, WRAP, 1f))
            card.body.addView(row)
            c.put(card, 10)
        }
        if (!Settings.canDrawOverlays(this)) {
            warn("Wichtig: „Über anderen Apps anzeigen“ erlauben – sonst geht der Wecker-Bildschirm nicht von selbst auf.", "Erlauben") {
                openSetting(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            }
        }
        if (p.wakeCode == null) {
            warn("Noch kein QR-Code eingerichtet – der Wecker lässt sich so per Knopf ausschalten.", "QR-Code einrichten") {
                startActivity(Intent(this, SettingsActivity::class.java))
            }
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            warn("Kamera nicht erlaubt – ohne Kamera kein Scannen.", "Kamera erlauben") {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), 2)
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            warn("Benachrichtigungen nicht erlaubt – der Wecker kann sonst nicht richtig erscheinen.", "Erlauben") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            }
        }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 34 && nm != null && !nm.canUseFullScreenIntent()) {
            warn("Vollbild nicht erlaubt – der Wecker erscheint sonst nicht auf dem Sperrbildschirm.", "Erlauben") {
                openSetting(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
            }
        }
        val am = getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && am != null && !am.canScheduleExactAlarms()) {
            warn("Genaue Wecker nicht erlaubt.", "Erlauben") {
                openSetting(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            }
        }
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            warn("Akku-Optimierung ist an – manche Handys bremsen Wecker dann aus.", "Ausschalten (empfohlen)") {
                openSetting(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            }
        }
    }

    private fun openSetting(action: String) {
        try {
            startActivity(Intent(action, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (e2: Exception) {
            }
        }
    }

    @Deprecated("Activity-Ergebnis")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_DOOR && resultCode == RESULT_OK) {
            val p = Prefs(this)
            if (data?.getStringExtra("code") == p.doorCode) {
                p.skipUntil = Fmt.tomorrowStart()
                Scheduler.reschedule(this)
                toast("Haustür-Code erkannt: heute keine Wecker mehr. Morgen wieder normal.")
            } else {
                toast("Das ist nicht der Haustür-Code.")
            }
            render()
        }
    }
}
