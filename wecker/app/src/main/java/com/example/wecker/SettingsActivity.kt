package com.example.wecker

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.UUID

class SettingsActivity : Activity() {

    companion object {
        const val REQ_WAKE = 1
        const val REQ_DOOR = 2
        const val REQ_TONE = 3
    }

    private lateinit var root: LinearLayout
    private val p by lazy { Prefs(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "QR-Codes & Einstellungen"
        root = page()
        render()
    }

    private fun render() {
        root.removeAllViews()
        codeSection(
            "Wecker-Code", "Wecker-Code",
            "Häng ihn weit weg vom Bett auf (z. B. im Bad oder in der Küche). " +
                "Jedes Klingeln geht nur aus, wenn du diesen Code scannst.",
            p.wakeCode, REQ_WAKE, false
        )
        codeSection(
            "Haustür-Code (optional)", "Haustür-Code",
            "Häng ihn an die Haustür. Scannen = für den Rest des Tages keine Wecker mehr. " +
                "Am nächsten Tag klingelt alles wieder normal.",
            p.doorCode, REQ_DOOR, true
        )

        root.add(label("Klingeln", 20f, true), 28)
        root.add(btn("Zeit zum Scannen nach Knopfdruck:  ${p.scanSec} s") {
            pickValue("Zeit zum Scannen", (1..30).map { it * 10 }, p.scanSec, { "$it s" }) {
                p.scanSec = it
                render()
            }
        })
        root.add(label("In dieser Zeit ist der Wecker still. Danach klingelt er sofort wieder voll laut.", 13f, color = GRAY), 0)
        val ramp = if (p.rampSec == 0) "sofort laut" else "${p.rampSec} s"
        root.add(btn("Lauter werden über:  $ramp") {
            pickValue("Langsam lauter werden über", (0..30).map { it * 10 }, p.rampSec,
                { if (it == 0) "sofort laut" else "$it s" }) {
                p.rampSec = it
                render()
            }
        })
        root.add(check("Maximale Lautstärke erzwingen", p.maxVolume) { p.maxVolume = it })
        root.add(check("Vibration", p.vibrate) { p.vibrate = it })
        root.add(btn("Klingelton:  ${ringtoneName()}") { pickTone() })
    }

    private fun codeSection(title: String, imgName: String, info: String, code: String?, req: Int, optional: Boolean) {
        root.add(label(title, 20f, true), 20)
        root.add(label(info, 14f, color = GRAY), 0)
        if (code == null) {
            root.add(label("Noch nicht eingerichtet", 15f, color = if (optional) GRAY else RED))
        } else {
            val img = ImageView(this)
            img.setImageBitmap(Qr.bitmap(code, 600))
            img.adjustViewBounds = true
            val lp = LinearLayout.LayoutParams(dp(200), dp(200))
            lp.topMargin = dp(8)
            root.addView(img, lp)
            root.add(btn("Als Bild speichern & drucken/teilen") { Qr.saveAndShare(this, code, imgName) })
        }
        root.add(btn("Neuen Code erzeugen") {
            val make = { setCode(req, "WECKER-" + UUID.randomUUID().toString().substring(0, 13).uppercase()) }
            if (code != null) confirm("Neuen Code erzeugen?\n\nDer alte Code funktioniert dann nicht mehr.") { make() }
            else make()
        })
        root.add(btn("Vorhandenen Code anlernen (QR oder Strichcode)") {
            startActivityForResult(Intent(this, ScanActivity::class.java).putExtra("title", "$imgName anlernen"), req)
        })
        if (optional && code != null) {
            root.add(btn("Entfernen") {
                confirm("Haustür-Code entfernen?") {
                    p.doorCode = null
                    render()
                }
            })
        }
    }

    private fun setCode(req: Int, value: String) {
        if (req == REQ_WAKE) {
            if (value == p.doorCode) {
                toast("Das ist schon der Haustür-Code – bitte einen anderen nehmen.")
                return
            }
            p.wakeCode = value
            toast("Wecker-Code gespeichert")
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
        if (r == null) "Standard-Wecker"
        else RingtoneManager.getRingtone(this, Uri.parse(r))?.getTitle(this) ?: "Eigener Ton"
    } catch (e: Exception) {
        "Standard-Wecker"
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
            startActivityForResult(i, REQ_TONE)
        } catch (e: Exception) {
            toast("Keine Klingelton-Auswahl verfügbar")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_WAKE, REQ_DOOR -> {
                val c = data.getStringExtra("code") ?: return
                setCode(requestCode, c)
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
