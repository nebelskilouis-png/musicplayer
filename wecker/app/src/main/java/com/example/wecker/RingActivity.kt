package com.example.wecker

import android.Manifest
import android.animation.ValueAnimator
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import java.time.LocalTime

class RingActivity : AppCompatActivity() {

    private val h = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs(this) }

    private lateinit var clock: TextView
    private lateinit var dateView: TextView
    private lateinit var ringBox: FrameLayout
    private lateinit var scanBox: LinearLayout
    private lateinit var scanFrame: FrameLayout
    private lateinit var countdown: TextView
    private lateinit var progress: CircularProgressIndicator
    private lateinit var halo: View
    private lateinit var circle: LinearLayout

    private var scanner: DecoratedBarcodeView? = null
    private var scannerRunning = false
    private var handled = false
    private var lastWrong = 0L
    private var built = false
    private var pulse: ValueAnimator? = null
    private var breathe: ValueAnimator? = null

    private val listener: () -> Unit = { runOnUiThread { render() } }

    private val tick = object : Runnable {
        override fun run() {
            render()
            h.postDelayed(this, 250)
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
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Zurück schaltet den Wecker nicht aus
            }
        })
        if (!RingService.active) {
            finish()
            return
        }
        build()
    }

    private fun build() {
        val root = FrameLayout(this)
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF3A1A00.toInt(), 0xFF120800.toInt(), Color.BLACK)
        )

        val col = vbox()
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(24), dp(56), dp(24), dp(20))

        clock = txt("", 96f, Color.WHITE, F.light)
        clock.gravity = Gravity.CENTER
        clock.includeFontPadding = false
        col.put(clock, 0, WRAP)
        dateView = txt(Fmt.longDate(), 18f, 0xCCFFFFFF.toInt(), F.regular)
        col.put(dateView, 4, WRAP)
        val lbl = txt(RingService.label, 16f, C.ACCENT, F.medium)
        lbl.background = pill(0x33FF8A00)
        lbl.setPadding(dp(14), dp(6), dp(14), dp(6))
        col.put(lbl, 16, WRAP)

        // --- Klingel-Ansicht: pulsierender Knopf ---
        ringBox = FrameLayout(this)
        halo = View(this)
        halo.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(C.ACCENT)
        }
        ringBox.addView(halo, FrameLayout.LayoutParams(dp(220), dp(220), Gravity.CENTER))
        circle = vbox()
        circle.gravity = Gravity.CENTER
        circle.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(C.ACCENT, C.ACCENT2)).apply {
            shape = GradientDrawable.OVAL
        }
        circle.elevation = dpf(12)
        val noCode = prefs.wakeCode == null
        circle.addView(icon(if (noCode) R.drawable.ic_alarm else R.drawable.ic_qr, Color.BLACK, 64))
        circle.put(txt(if (noCode) "Ausschalten" else "Scannen", 22f, Color.BLACK, F.bold), 8, WRAP)
        circle.isClickable = true
        circle.setOnClickListener { onScan() }
        ringBox.addView(circle, FrameLayout.LayoutParams(dp(210), dp(210), Gravity.CENTER))
        col.put(ringBox, 0, MATCH, 0, 1f)

        // --- Scan-Ansicht ---
        scanBox = vbox()
        scanBox.visibility = View.GONE
        val head = hbox()
        val progBox = FrameLayout(this)
        progress = CircularProgressIndicator(this)
        progress.isIndeterminate = false
        progress.max = 1000
        progress.indicatorSize = dp(60)
        progress.trackThickness = dp(5)
        progress.setIndicatorColor(C.ACCENT)
        progress.trackColor = 0x33FFFFFF
        progBox.addView(progress, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        countdown = txt("", 18f, Color.WHITE, F.bold)
        countdown.gravity = Gravity.CENTER
        progBox.addView(countdown, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        head.addView(progBox, lp(dp(60), dp(60)))
        val htxt = vbox()
        htxt.setPadding(dp(16), 0, 0, 0)
        htxt.addView(txt("Code scannen", 20f, Color.WHITE, F.bold))
        htxt.addView(txt("Danach klingelt es sofort wieder.", 14f, 0xAAFFFFFF.toInt()))
        head.addView(htxt, lp(0, WRAP, 1f))
        scanBox.put(head, 28)
        val camCard = MaterialCardView(this)
        camCard.radius = dpf(28)
        camCard.cardElevation = 0f
        camCard.strokeWidth = dp(2)
        camCard.strokeColor = C.ACCENT
        camCard.setCardBackgroundColor(Color.BLACK)
        scanFrame = FrameLayout(this)
        camCard.addView(scanFrame, FrameLayout.LayoutParams(MATCH, MATCH))
        scanBox.put(camCard, 20, MATCH, 0, 1f)
        col.put(scanBox, 0, MATCH, 0, 1f)

        // --- Notaus ---
        val emergency = button("Notaus", Kind.TEXT) { emergency(0) }
        emergency.setTextColor(0x88FFFFFF.toInt())
        col.put(emergency, 12, WRAP)

        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(root)
        built = true
    }

    override fun onResume() {
        super.onResume()
        if (!built) return
        RingService.listen(listener)
        h.removeCallbacks(tick)
        h.post(tick)
    }

    override fun onPause() {
        super.onPause()
        RingService.unlisten(listener)
        h.removeCallbacks(tick)
        stopScanner()
        stopPulse()
    }

    override fun onDestroy() {
        stopPulse()
        super.onDestroy()
    }

    private fun startPulse() {
        if (pulse != null) return
        pulse = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                halo.scaleX = 1f + 0.45f * f
                halo.scaleY = 1f + 0.45f * f
                halo.alpha = 0.55f * (1f - f)
            }
            start()
        }
        breathe = ValueAnimator.ofFloat(0.96f, 1.04f).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                circle.scaleX = f
                circle.scaleY = f
            }
            start()
        }
    }

    private fun stopPulse() {
        pulse?.cancel()
        pulse = null
        breathe?.cancel()
        breathe = null
    }

    private fun render() {
        if (!built) return
        if (!RingService.active) {
            stopScanner()
            stopPulse()
            finish()
            return
        }
        val now = LocalTime.now()
        clock.text = Fmt.hm(now.hour * 60 + now.minute)
        if (RingService.scanning) {
            stopPulse()
            ringBox.visibility = View.GONE
            scanBox.visibility = View.VISIBLE
            val total = prefs.scanSec * 1000L
            val leftMs = (RingService.deadline - System.currentTimeMillis()).coerceAtLeast(0)
            countdown.text = ((leftMs + 999) / 1000).toString()
            progress.progress = if (total > 0) ((leftMs * 1000) / total).toInt() else 0
            startScanner()
        } else {
            stopScanner()
            scanBox.visibility = View.GONE
            ringBox.visibility = View.VISIBLE
            startPulse()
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
        var sc = scanner
        if (sc == null) {
            sc = DecoratedBarcodeView(this)
            sc.setStatusText("")
            sc.decodeContinuous(callback)
            scanFrame.addView(sc, FrameLayout.LayoutParams(MATCH, MATCH))
            scanner = sc
        }
        if (!scannerRunning) {
            sc.resume()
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
        val b = MaterialAlertDialogBuilder(this)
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) return true
        return super.onKeyDown(keyCode, event)
    }
}
