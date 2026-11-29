package com.example.wecker

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch

class MainActivity : Activity() {

    companion object {
        const val REQ_DOOR = 10
    }

    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Wecker"
        root = page()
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
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private fun render() {
        root.removeAllViews()
        val p = Prefs(this)
        val now = System.currentTimeMillis()

        if (RingService.active) {
            root.add(btn("⏰ Wecker klingelt – öffnen") {
                startActivity(Intent(this, RingActivity::class.java))
            }, 0)
        }

        root.add(label("Nächster Wecker", 14f, color = GRAY), 8)
        val n = Scheduler.nextAny(this)
        root.add(label(if (n == null) "keiner" else Fmt.moment(n.second), 32f, true), 0)
        if (n != null) root.add(label(n.first.label, 15f, color = GRAY), 0)

        warnings(p)

        if (p.skipUntil > now) {
            root.add(label("Heute klingelt nichts mehr – ab morgen wieder ganz normal.", 16f, color = ACCENT), 16)
            root.add(btn("Heute doch wieder einschalten") {
                p.skipUntil = 0
                Scheduler.reschedule(this)
                render()
            })
        } else {
            root.add(btn("Restliche Wecker heute aus") {
                confirm("Alle restlichen Wecker für heute ausschalten?\n\nMorgen klingeln sie automatisch wieder.") {
                    p.skipUntil = Fmt.tomorrowStart()
                    Scheduler.reschedule(this)
                    render()
                }
            }, 16)
            if (p.doorCode != null) {
                root.add(btn("Haustür-Code scannen (Rest heute aus)") {
                    startActivityForResult(
                        Intent(this, ScanActivity::class.java).putExtra("title", "Haustür-Code scannen"),
                        REQ_DOOR
                    )
                })
            }
        }

        root.add(label("Meine Wecker", 20f, true), 24)
        val list = p.alarms()
        if (list.isEmpty()) root.add(label("Noch keine Wecker.", 15f, color = GRAY))
        for (a in list) root.add(alarmCard(a, p, now), 8)
        root.add(btn("+ Neuer Wecker") {
            startActivity(Intent(this, EditActivity::class.java))
        }, 12)

        root.add(btn("QR-Codes & Einstellungen") {
            startActivity(Intent(this, SettingsActivity::class.java))
        }, 24)
        root.add(btn("Test-Klingeln") {
            confirm("Test starten?\n\nDer Wecker klingelt echt und geht nur mit dem QR-Code (oder Notaus) aus.") {
                RingService.start(this, "Test")
            }
        })
    }

    private fun alarmCard(a: Alarm, p: Prefs, now: Long): View {
        val c = card()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(Fmt.range(a), 24f, true, if (a.enabled) android.graphics.Color.WHITE else GRAY))
        val every = if (a.start == a.end) "" else " · alle ${a.interval} Min"
        texts.addView(label("${a.label} · ${Fmt.days(a.days)}$every", 14f, color = GRAY))
        val status: String
        val color: Int
        if (!a.enabled) {
            status = "Aus"
            color = RED
        } else if (a.pausedUntil > now) {
            status = "Pausiert – klingelt wieder ab ${Fmt.date(a.pausedUntil)}"
            color = ACCENT
        } else {
            val t = Scheduler.next(a, now, p.skipUntil)
            status = if (t == null) "–" else "Nächstes Mal: ${Fmt.moment(t)}"
            color = GRAY
        }
        texts.addView(label(status, 14f, color = color))
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val sw = Switch(this)
        sw.isChecked = a.enabled
        sw.setOnCheckedChangeListener { _, on ->
            if (on) {
                a.enabled = true
                p.upsert(a)
                Scheduler.reschedule(this)
                root.post { render() }
            } else {
                android.app.AlertDialog.Builder(this)
                    .setMessage("Wecker ganz ausschalten?\n\nTipp: Mit „Pausieren“ (Wecker antippen) geht er nach der Pause von selbst wieder an.")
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
        row.addView(sw)
        c.addView(row)
        c.setOnClickListener {
            startActivity(Intent(this, EditActivity::class.java).putExtra("id", a.id))
        }
        return c
    }

    private fun warnings(p: Prefs) {
        fun warn(text: String, action: String, go: () -> Unit) {
            val c = card()
            c.addView(label(text, 15f, color = RED))
            c.addView(btn(action, go))
            root.add(c, 12)
        }
        if (p.wakeCode == null) {
            warn("Noch kein QR-Code eingerichtet – ohne Code geht der Wecker einfach per Knopf aus.", "QR-Code einrichten") {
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

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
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
