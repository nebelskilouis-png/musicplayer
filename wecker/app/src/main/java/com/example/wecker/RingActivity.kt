package com.example.wecker

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import java.time.LocalTime

class RingActivity : Activity() {

    private val h = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs(this) }

    private lateinit var clock: TextView
    private lateinit var scanBtn: Button
    private lateinit var scanBox: LinearLayout
    private lateinit var scanFrame: FrameLayout
    private lateinit var countdown: TextView
    private lateinit var spacer: View

    private var scanner: DecoratedBarcodeView? = null
    private var scannerRunning = false
    private var handled = false
    private var lastWrong = 0L
    private var built = false

    private val listener: () -> Unit = { runOnUiThread { render() } }

    private val tick = object : Runnable {
        override fun run() {
            render()
            h.postDelayed(this, 500)
        }
    }

    private val warnings = listOf(
        "Notaus? Der Wecker soll dich aus dem Bett holen.",
        "Bist du wirklich wach? Steh lieber auf und scann den Code.",
        "Wenn du jetzt ausschaltest, verschläfst du vielleicht.",
        "Nur für echte Notfälle – z. B. wenn der Code weg ist.",
        "Letzte Warnung: Wecker jetzt wirklich ausschalten?"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!RingService.active) {
            finish()
            return
        }
        build()
    }

    private fun build() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }
        clock = label("", 76f, true).apply { gravity = Gravity.CENTER }
        root.add(clock, 0)
        root.add(label(RingService.label, 22f, color = ACCENT).apply { gravity = Gravity.CENTER }, 0)

        scanBtn = Button(this).apply {
            text = if (prefs.wakeCode == null) "Ausschalten\n(kein QR-Code eingerichtet)" else "QR-Code scannen"
            textSize = 26f
            isAllCaps = false
            setTextColor(Color.BLACK)
            background = rounded(ACCENT, 24)
            setOnClickListener { onScan() }
        }
        root.addView(scanBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)).apply {
            topMargin = dp(48)
        })

        scanBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        countdown = label("", 24f, true, ACCENT).apply { gravity = Gravity.CENTER }
        scanBox.add(countdown, 16)
        scanFrame = FrameLayout(this)
        scanBox.addView(scanFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(12)
        })
        root.addView(scanBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        spacer = View(this)
        root.addView(spacer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val emergency = label("Notaus", 15f, color = 0xFF666666.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(8))
            setOnClickListener { emergency(0) }
        }
        root.addView(emergency, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        setContentView(root)
        built = true
    }

    override fun onResume() {
        super.onResume()
        if (!built) return
        RingService.listen(listener)
        h.post(tick)
    }

    override fun onPause() {
        super.onPause()
        RingService.unlisten(listener)
        h.removeCallbacks(tick)
        stopScanner()
    }

    private fun render() {
        if (!built) return
        if (!RingService.active) {
            stopScanner()
            finish()
            return
        }
        val now = LocalTime.now()
        clock.text = Fmt.hm(now.hour * 60 + now.minute)
        if (RingService.scanning) {
            scanBtn.visibility = View.GONE
            spacer.visibility = View.GONE
            scanBox.visibility = View.VISIBLE
            val left = ((RingService.deadline - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            countdown.text = "Code scannen – noch $left s"
            startScanner()
        } else {
            stopScanner()
            scanBox.visibility = View.GONE
            scanBtn.visibility = View.VISIBLE
            spacer.visibility = View.VISIBLE
        }
    }

    private fun onScan() {
        if (prefs.wakeCode == null) {
            RingService.send(this, RingService.DONE)
            return
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 5)
            return
        }
        RingService.send(this, RingService.SCAN)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 5 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            RingService.send(this, RingService.SCAN)
        }
    }

    private val callback = object : BarcodeCallback {
        override fun barcodeResult(result: BarcodeResult) {
            val t = result.text ?: return
            if (handled) return
            when (t) {
                prefs.wakeCode -> {
                    handled = true
                    toast("Guten Morgen! ☀️")
                    RingService.send(this@RingActivity, RingService.DONE)
                }
                prefs.doorCode -> {
                    handled = true
                    toast("Haustür-Code: heute keine Wecker mehr.")
                    RingService.send(this@RingActivity, RingService.DONE, door = true)
                }
                else -> {
                    val now = System.currentTimeMillis()
                    if (now - lastWrong > 2500) {
                        lastWrong = now
                        toast("Falscher Code")
                    }
                }
            }
        }

        override fun possibleResultPoints(resultPoints: MutableList<ResultPoint>) {}
    }

    private fun startScanner() {
        var s = scanner
        if (s == null) {
            s = DecoratedBarcodeView(this)
            s.setStatusText("")
            s.decodeContinuous(callback)
            scanFrame.addView(s, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            scanner = s
        }
        if (!scannerRunning) {
            s.resume()
            scannerRunning = true
        }
    }

    private fun stopScanner() {
        if (scannerRunning) {
            scanner?.pause()
            scannerRunning = false
        }
    }

    private fun emergency(step: Int) {
        if (!RingService.active) return
        if (step >= warnings.size) {
            RingService.send(this, RingService.DONE)
            return
        }
        val go = DialogInterface.OnClickListener { _, _ -> emergency(step + 1) }
        val b = AlertDialog.Builder(this)
            .setTitle("Notaus ${step + 1}/${warnings.size}")
            .setMessage(warnings[step])
            .setCancelable(false)
        // Knöpfe wechseln die Seite, damit man nicht im Halbschlaf durchtippt
        if (step % 2 == 0) {
            b.setPositiveButton("Weiter", go).setNegativeButton("Abbrechen", null)
        } else {
            b.setPositiveButton("Abbrechen", null).setNegativeButton("Weiter", go)
        }
        b.show()
    }

    @Deprecated("Zurück ist beim Klingeln gesperrt")
    override fun onBackPressed() {
        // absichtlich nichts – Zurück schaltet den Wecker nicht aus
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) return true
        return super.onKeyDown(keyCode, event)
    }
}
