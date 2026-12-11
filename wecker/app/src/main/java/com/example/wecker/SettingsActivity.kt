package com.example.wecker

import android.content.Intent
import android.graphics.Color
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import java.util.UUID

class SettingsActivity : AppCompatActivity() {

    companion object {
        const val REQ_WAKE = 1
        const val REQ_DOOR = 2
        const val REQ_TONE = 3
    }

    private lateinit var s: Screen
    private val p by lazy { Prefs(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = Screen(this, "Einstellungen", back = true)
        render()
    }

    private fun render() {
        val c = s.content
        c.removeAllViews()

        c.addView(section("QR-Codes"))
        c.put(codeCard(
            "Wecker-Code", R.drawable.ic_qr,
            "Häng ihn weit weg vom Bett auf – z. B. im Bad. Jedes Klingeln geht nur aus, wenn du diesen Code scannst.",
            p.wakeCode, REQ_WAKE, false
        ))
        c.put(codeCard(
            "Haustür-Code", R.drawable.ic_door,
            "Optional. Häng ihn an die Haustür. Scannen = Rest des Tages keine Wecker mehr, morgen wieder normal.",
            p.doorCode, REQ_DOOR, true
        ), 10)

        c.addView(section("Klingeln"))
        val rc = Card(this)
        rc.body.addView(sliderRow("Zeit zum Scannen", 10f, 300f, 10f, p.scanSec.toFloat(), { "$it s" }) {
            p.scanSec = it
        })
        rc.body.addView(txt("So lange ist es nach dem Knopfdruck still. Danach klingelt es sofort wieder voll.", 13f, C.MUTED))
        rc.body.put(divider(), 14)
        rc.body.put(sliderRow("Langsam lauter werden", 0f, 300f, 10f, p.rampSec.toFloat(),
            { if (it == 0) "sofort laut" else "$it s" }) {
            p.rampSec = it
        }, 6)
        rc.body.put(divider(), 8)
        rc.body.addView(switchRow("Maximale Lautstärke", "Ignoriert die Lautstärke-Einstellung des Handys", p.maxVolume) { p.maxVolume = it })
        rc.body.addView(divider())
        rc.body.addView(switchRow("Vibration", null, p.vibrate) { p.vibrate = it })
        rc.body.addView(divider())
        rc.body.addView(navRow("Klingelton", ringtoneName()) { pickTone() })
        c.put(rc)

        c.addView(section("Ausprobieren"))
        val tc = Card(this)
        tc.body.addView(txt("Klingelt echt – geht nur mit dem QR-Code oder Notaus wieder aus.", 14f, C.MUTED))
        tc.body.put(button("Test-Klingeln starten", Kind.TONAL, R.drawable.ic_alarm) {
            confirm("Test starten?", "Der Wecker klingelt jetzt echt.", "Starten") {
                RingService.start(this, "Test")
            }
        }, 12)
        tc.body.put(button("Wach-Check testen (laut nach 20 s)", Kind.SURFACE, R.drawable.ic_alarm) {
            confirm("Wach-Check testen?", "Erst Vibration. Wenn du nicht „Ich bin wach“ tippst, klingelt es nach 20 Sekunden laut.", "Starten") {
                RingService.start(this, "Test Wach-Check", check = true, checkSec = 20)
            }
        }, 8)
        c.put(tc)

        c.put(txt("Wecker 1.4", 12f, C.FAINT).apply { gravity = Gravity.CENTER }, 24)
    }

    private fun codeCard(title: String, iconRes: Int, info: String, code: String?, req: Int, optional: Boolean): Card {
        val card = Card(this)
        val b = card.body
        val head = hbox()
        head.addView(icon(iconRes, C.ACCENT, 26))
        head.addView(txt(title, 18f, C.TEXT, F.bold).apply { setPadding(dp(12), 0, 0, 0) }, lp(0, WRAP, 1f))
        val (chipText, chipFg, chipBg) = when {
            code != null -> Triple("Eingerichtet", C.ACCENT, C.ACCENT_DIM)
            optional -> Triple("Optional", C.MUTED, C.SURFACE2)
            else -> Triple("Fehlt", C.RED, C.RED_DIM)
        }
        val chip = txt(chipText, 12f, chipFg, F.medium)
        chip.background = pill(chipBg)
        chip.setPadding(dp(10), dp(4), dp(10), dp(4))
        head.addView(chip)
        b.addView(head)
        b.put(txt(info, 14f, C.MUTED), 8)

        if (code != null) {
            val frame = FrameLayout(this)
            frame.background = pill(Color.WHITE, 18)
            frame.setPadding(dp(12), dp(12), dp(12), dp(12))
            val img = ImageView(this)
            img.setImageBitmap(Qr.bitmap(code, 600))
            frame.addView(img, FrameLayout.LayoutParams(dp(170), dp(170)))
            val center = hbox()
            center.gravity = Gravity.CENTER
            center.addView(frame)
            b.put(center, 14)
            b.put(button("Drucken / Teilen", Kind.TONAL, R.drawable.ic_share) { Qr.saveAndShare(this, code, title) }, 14)
            val row = hbox()
            row.addView(button("Neu erzeugen", Kind.SURFACE) { newCode(req, true) }, lp(0, WRAP, 1f))
            row.addView(space(8, 1))
            row.addView(button("Anlernen", Kind.SURFACE) { learn(req, title) }, lp(0, WRAP, 1f))
            b.put(row, 8)
            if (optional) {
                b.put(button("Entfernen", Kind.TEXT) {
                    confirm(null, "Haustür-Code entfernen?", "Entfernen") {
                        p.doorCode = null
                        render()
                    }
                }.apply { setTextColor(C.RED) }, 4, WRAP)
            }
        } else {
            b.put(button("Code erzeugen", Kind.PRIMARY, R.drawable.ic_qr) { newCode(req, false) }, 14)
            b.put(button("Vorhandenen Code anlernen", Kind.SURFACE) { learn(req, title) }, 8)
            b.put(txt("Anlernen geht mit jedem QR- oder Strichcode, z. B. auf einer Shampooflasche.", 12f, C.FAINT), 6)
        }
        return card
    }

    private fun newCode(req: Int, replace: Boolean) {
        val make = { setCode(req, "WECKER-" + UUID.randomUUID().toString().substring(0, 13).uppercase()) }
        if (replace) confirm("Neuer Code?", "Der alte Code funktioniert dann nicht mehr.", "Erzeugen") { make() }
        else make()
    }

    private fun learn(req: Int, title: String) {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, ScanActivity::class.java).putExtra("title", "$title anlernen"), req)
    }

    private fun setCode(req: Int, value: String) {
        if (req == REQ_WAKE) {
            if (value == p.doorCode) {
                toast("Das ist schon der Haustür-Code – bitte einen anderen nehmen.")
                return
            }
            p.wakeCode = value
            toast("Wecker-Code gespeichert – jetzt ausdrucken und aufhängen.")
        } else {
            if (value == p.wakeCode) {
                toast("Das ist schon der Wecker-Code – bitte einen anderen nehmen.")
                return
            }
            p.doorCode = value
            toast("Haustür-Code gespeichert")
        }
        render()
    }

    private fun ringtoneName(): String = try {
        val r = p.ringtone
        if (r == null) "Standard"
        else RingtoneManager.getRingtone(this, Uri.parse(r))?.getTitle(this) ?: "Eigener Ton"
    } catch (e: Exception) {
        "Standard"
    }

    private fun pickTone() {
        val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Klingelton")
        val cur = p.ringtone
        if (cur != null) i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(cur))
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_TONE)
        } catch (e: Exception) {
            toast("Keine Klingelton-Auswahl verfügbar")
        }
    }

    @Deprecated("Activity-Ergebnis")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_WAKE, REQ_DOOR -> {
                val code = data.getStringExtra("code") ?: return
                setCode(requestCode, code)
            }
            REQ_TONE -> {
                @Suppress("DEPRECATION")
                val u: Uri? = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                p.ringtone = u?.toString()
                render()
            }
        }
    }
}
