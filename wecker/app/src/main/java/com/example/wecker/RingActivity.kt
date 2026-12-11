package com.example.wecker

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import java.time.LocalTime
import java.util.Locale

class RingActivity : AppCompatActivity() {

    companion object {
        /** Ist der Wecker-Bildschirm gerade sichtbar? */
        @Volatile var visible = false
    }

    private enum class Mode { NONE, RING, CHECK, LATE }

    private val h = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs(this) }

    private lateinit var root: FrameLayout
    private lateinit var bgNormal: Drawable
    private lateinit var bgLate: Drawable

    // normales Klingeln
    private lateinit var normalView: LinearLayout
    private lateinit var clock: TextView
    private lateinit var ringBox: FrameLayout
    private lateinit var scanBox: LinearLayout
    private lateinit var countdown: TextView
    private lateinit var progress: CircularProgressIndicator
    private lateinit var halo: View
    private lateinit var circle: LinearLayout
    private lateinit var normalCam: Cam

    // Wach-Check
    private lateinit var checkView: LinearLayout
    private lateinit var checkClock: TextView
    private lateinit var checkLeft: TextView
    private lateinit var checkProgress: LinearProgressIndicator

    // zu spät
    private lateinit var lateView: FrameLayout
    private lateinit var lateTitle: TextView
    private lateinit var lateClock: TextView
    private lateinit var wordView: TextView
    private lateinit var wordInput: TextInputEditText
    private lateinit var lateCamCard: MaterialCardView
    private lateinit var lateQrBtn: MaterialButton
    private lateinit var lateCam: Cam
    private lateinit var lateTorchBtn: MaterialButton
    private var lateScanOpen = false

    private var mode = Mode.NONE
    private var torchOn = false
    private val torchButtons = ArrayList<MaterialButton>()
    private var handled = false
    private var lastWrong = 0L
    private var built = false
    private var pulse: ValueAnimator? = null
    private var breathe: ValueAnimator? = null
    private var shake: ObjectAnimator? = null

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

    /** Kamera-Vorschau in einem Rahmen. */
    private inner class Cam(val frame: FrameLayout) {
        var view: DecoratedBarcodeView? = null
        var running = false

        fun start() {
            var v = view
            if (v == null) {
                v = DecoratedBarcodeView(this@RingActivity)
                v.setStatusText("")
                v.decodeContinuous(callback)
                frame.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
                view = v
            }
            if (!running) {
                v.resume()
                running = true
                if (torchOn) {
                    // Kamera braucht kurz zum Öffnen
                    h.postDelayed({ if (running && torchOn) view?.setTorchOn() }, 700)
                    h.postDelayed({ if (running && torchOn) view?.setTorchOn() }, 1600)
                }
            }
        }

        fun torch(on: Boolean) {
            if (!running) return
            try {
                if (on) view?.setTorchOn() else view?.setTorchOff()
            } catch (e: Exception) {
            }
        }

        fun stop() {
            if (running) {
                torch(false)
                view?.pause()
                running = false
            }
        }
    }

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
        torchOn = prefs.torch
        build()
    }

    // ------------------------------------------------------------------ Aufbau

    private fun build() {
        root = FrameLayout(this)
        bgNormal = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF3A1A00.toInt(), 0xFF120800.toInt(), Color.BLACK)
        )
        bgLate = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF7A0000.toInt(), 0xFF2A0000.toInt(), Color.BLACK)
        )
        root.background = bgNormal
        buildNormal()
        buildCheck()
        buildLate()
        setContentView(root)
        built = true
    }

    private fun buildNormal() {
        val col = vbox()
        normalView = col
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(24), dp(56), dp(24), dp(20))

        clock = txt("", 96f, Color.WHITE, F.light)
        clock.gravity = Gravity.CENTER
        clock.includeFontPadding = false
        col.put(clock, 0, WRAP)
        col.put(txt(Fmt.longDate(), 18f, 0xCCFFFFFF.toInt(), F.regular), 4, WRAP)
        val lbl = txt(RingService.label, 16f, C.ACCENT, F.medium)
        lbl.background = pill(0x33FF8A00)
        lbl.setPadding(dp(14), dp(6), dp(14), dp(6))
        col.put(lbl, 16, WRAP)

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
        head.addView(newTorchButton())
        scanBox.put(head, 28)
        val camCard = camCard()
        normalCam = Cam(camCard.getChildAt(0) as FrameLayout)
        scanBox.put(camCard, 20, MATCH, 0, 1f)
        col.put(scanBox, 0, MATCH, 0, 1f)

        val emergency = button("Notaus", Kind.TEXT) { emergency(0) }
        emergency.setTextColor(0x88FFFFFF.toInt())
        col.put(emergency, 12, WRAP)

        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun buildCheck() {
        val col = vbox()
        checkView = col
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(24), dp(64), dp(24), dp(32))
        col.visibility = View.GONE

        val tag = txt("WACH-CHECK", 13f, C.ACCENT, F.medium)
        tag.letterSpacing = 0.16f
        tag.background = pill(0x33FF8A00)
        tag.setPadding(dp(14), dp(6), dp(14), dp(6))
        col.put(tag, 0, WRAP)
        checkClock = txt("", 88f, Color.WHITE, F.light)
        checkClock.includeFontPadding = false
        col.put(checkClock, 16, WRAP)
        col.put(txt("Bist du wach?", 32f, Color.WHITE, F.bold), 24, WRAP)
        col.put(txt("Kurz bestätigen – sonst klingelt es gleich laut.", 16f, 0xAAFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
        }, 8, WRAP)

        col.addView(View(this), lp(MATCH, 0, 1f))

        val awake = button("Ich bin wach", Kind.PRIMARY) { RingService.send(this, RingService.DONE) }
        awake.textSize = 26f
        awake.typeface = F.bold
        awake.cornerRadius = dp(32)
        col.put(awake, 0, MATCH, dp(110))

        checkLeft = txt("", 15f, C.ACCENT, F.medium)
        col.put(checkLeft, 24, WRAP)
        checkProgress = LinearProgressIndicator(this)
        checkProgress.max = 1000
        checkProgress.setIndicatorColor(C.ACCENT)
        checkProgress.trackColor = 0x33FFFFFF
        checkProgress.trackThickness = dp(6)
        checkProgress.trackCornerRadius = dp(3)
        col.put(checkProgress, 10, MATCH)

        root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun buildLate() {
        lateView = FrameLayout(this)
        lateView.visibility = View.GONE

        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        val col = vbox()
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(22), dp(56), dp(22), dp(32))

        lateClock = txt("", 20f, 0xCCFFFFFF.toInt(), F.medium)
        col.put(lateClock, 0, WRAP)
        lateTitle = txt("DU BIST ZU\nFUCKING SPÄT!!!", 44f, Color.WHITE, F.bold)
        lateTitle.gravity = Gravity.CENTER
        lateTitle.setLineSpacing(0f, 0.95f)
        lateTitle.setShadowLayer(dpf(12), 0f, 0f, 0xFFFF2020.toInt())
        col.put(lateTitle, 12, WRAP)
        col.put(txt("Raus aus dem Bett! Sofort!!!", 18f, 0xFFFFB0B0.toInt(), F.medium), 10, WRAP)

        val card = Card(this, 0xCC1B0B0B.toInt(), 18)
        card.body.addView(txt("Tipp dieses Wort ab, dann ist Ruhe:", 14f, 0xCCFFFFFF.toInt()))
        wordView = txt("", 38f, C.ACCENT, F.bold)
        wordView.letterSpacing = 0.06f
        wordView.gravity = Gravity.CENTER
        card.body.put(wordView, 8)

        val til = TextInputLayout(this)
        til.hint = "Hier abtippen"
        til.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        val r = dpf(14)
        til.setBoxCornerRadii(r, r, r, r)
        til.boxStrokeColor = C.ACCENT
        wordInput = TextInputEditText(til.context)
        wordInput.setSingleLine()
        wordInput.textSize = 22f
        wordInput.setTextColor(Color.WHITE)
        wordInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        wordInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = checkWord(s?.toString() ?: "")
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        til.addView(wordInput)
        card.body.put(til, 12)
        card.body.put(txt("Groß-/Kleinschreibung egal.", 12f, 0x99FFFFFF.toInt()), 6)
        col.put(card, 28)

        lateQrBtn = button("Oder mit QR-Code ausschalten", Kind.SURFACE, R.drawable.ic_qr) {
            lateScanOpen = !lateScanOpen
            render()
        }
        if (prefs.wakeCode == null && prefs.doorCode == null) lateQrBtn.visibility = View.GONE
        val qrRow = hbox()
        qrRow.addView(lateQrBtn, lp(0, WRAP, 1f))
        lateTorchBtn = newTorchButton()
        lateTorchBtn.visibility = View.GONE
        qrRow.addView(space(8, 1))
        qrRow.addView(lateTorchBtn)
        col.put(qrRow, 14)

        lateCamCard = camCard()
        lateCamCard.visibility = View.GONE
        lateCam = Cam(lateCamCard.getChildAt(0) as FrameLayout)
        col.put(lateCamCard, 12, MATCH, dp(300))

        scroll.addView(col)
        lateView.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))

        // Notaus klein oben rechts
        val stop = txt("Notaus", 13f, 0xAAFFFFFF.toInt(), F.medium)
        stop.background = pill(0x33000000)
        stop.setPadding(dp(14), dp(8), dp(14), dp(8))
        stop.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Sicher?")
                .setMessage("Wecker wirklich ausschalten?")
                .setPositiveButton("Ja, aus") { _, _ -> RingService.send(this, RingService.DONE) }
                .setNegativeButton("Abbrechen", null)
                .show()
        }
        val slp = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END)
        slp.setMargins(0, dp(14), dp(14), 0)
        lateView.addView(stop, slp)

        root.addView(lateView, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun newTorchButton(): MaterialButton {
        val b = torchButton { toggleTorch() }
        b.styleTorch(torchOn)
        torchButtons.add(b)
        return b
    }

    private fun toggleTorch() {
        torchOn = !torchOn
        prefs.torch = torchOn
        for (b in torchButtons) b.styleTorch(torchOn)
        normalCam.torch(torchOn)
        lateCam.torch(torchOn)
    }

    private fun camCard(): MaterialCardView {
        val card = MaterialCardView(this)
        card.radius = dpf(28)
        card.cardElevation = 0f
        card.strokeWidth = dp(2)
        card.strokeColor = C.ACCENT
        card.setCardBackgroundColor(Color.BLACK)
        card.addView(FrameLayout(this), FrameLayout.LayoutParams(MATCH, MATCH))
        return card
    }

    // ------------------------------------------------------------------ Ablauf

    override fun onResume() {
        super.onResume()
        visible = true
        if (!built) return
        RingService.listen(listener)
        h.removeCallbacks(tick)
        h.post(tick)
    }

    override fun onPause() {
        super.onPause()
        visible = false
        if (!built) return
        RingService.unlisten(listener)
        h.removeCallbacks(tick)
        normalCam.stop()
        lateCam.stop()
        stopAnims()
        mode = Mode.NONE
    }

    override fun onDestroy() {
        stopAnims()
        super.onDestroy()
    }

    private fun render() {
        if (!built) return
        if (!RingService.active) {
            normalCam.stop()
            lateCam.stop()
            stopAnims()
            finish()
            return
        }
        val now = LocalTime.now()
        val time = Fmt.hm(now.hour * 60 + now.minute)
        val m = when {
            RingService.escalated -> Mode.LATE
            RingService.check -> Mode.CHECK
            else -> Mode.RING
        }
        if (m != mode) {
            mode = m
            normalView.visibility = if (m == Mode.RING) View.VISIBLE else View.GONE
            checkView.visibility = if (m == Mode.CHECK) View.VISIBLE else View.GONE
            lateView.visibility = if (m == Mode.LATE) View.VISIBLE else View.GONE
            root.background = if (m == Mode.LATE) bgLate else bgNormal
            stopAnims()
            if (m != Mode.RING) normalCam.stop()
            if (m == Mode.LATE) startShake() else lateCam.stop()
        }
        when (m) {
            Mode.CHECK -> {
                checkClock.text = time
                val left = (RingService.escalateAt - System.currentTimeMillis()).coerceAtLeast(0)
                val sec = (left + 999) / 1000
                checkLeft.text = String.format(Locale.GERMAN, "Laut in %d:%02d", sec / 60, sec % 60)
                val total = RingService.checkTotal
                checkProgress.progress = if (total > 0) ((left * 1000) / total).toInt() else 0
            }
            Mode.LATE -> {
                lateClock.text = "Es ist $time"
                if (wordView.text.toString() != RingService.word) wordView.text = RingService.word
                lateCamCard.visibility = if (lateScanOpen) View.VISIBLE else View.GONE
                lateTorchBtn.visibility = if (lateScanOpen) View.VISIBLE else View.GONE
                lateQrBtn.text = if (lateScanOpen) "QR-Code schließen" else "Oder mit QR-Code ausschalten"
                if (lateScanOpen) lateCam.start() else lateCam.stop()
            }
            else -> renderRing(time)
        }
    }

    private fun renderRing(time: String) {
        clock.text = time
        if (RingService.scanning) {
            stopAnims()
            ringBox.visibility = View.GONE
            scanBox.visibility = View.VISIBLE
            val total = prefs.scanSec * 1000L
            val leftMs = (RingService.deadline - System.currentTimeMillis()).coerceAtLeast(0)
            countdown.text = ((leftMs + 999) / 1000).toString()
            progress.progress = if (total > 0) ((leftMs * 1000) / total).toInt() else 0
            normalCam.start()
        } else {
            normalCam.stop()
            scanBox.visibility = View.GONE
            ringBox.visibility = View.VISIBLE
            startPulse()
        }
    }

    private fun checkWord(s: String) {
        if (handled || RingService.word.isEmpty()) return
        val a = s.trim().lowercase(Locale.GERMAN)
        val b = RingService.word.trim().lowercase(Locale.GERMAN)
        if (a == b) {
            handled = true
            try {
                getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(wordInput.windowToken, 0)
            } catch (e: Exception) {
            }
            toast("Na endlich. Jetzt aber schnell! 🏃")
            RingService.send(this, RingService.DONE)
        }
    }

    // ------------------------------------------------------------------ Animationen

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

    private fun startShake() {
        if (shake != null) return
        val d = dpf(8)
        shake = ObjectAnimator.ofFloat(lateTitle, "translationX", 0f, -d, d, -d, d, -d / 2, d / 2, 0f, 0f, 0f).apply {
            duration = 1100
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopAnims() {
        pulse?.cancel()
        pulse = null
        breathe?.cancel()
        breathe = null
        shake?.cancel()
        shake = null
    }

    // ------------------------------------------------------------------ Scannen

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
                    lightsOut()
                    toast(if (RingService.escalated) "Na endlich. Jetzt aber schnell! 🏃" else "Guten Morgen! ☀️")
                    RingService.send(this@RingActivity, RingService.DONE)
                }
                prefs.doorCode -> {
                    handled = true
                    lightsOut()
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

    /** Nach erfolgreichem Scan: Taschenlampe sofort aus. */
    private fun lightsOut() {
        normalCam.torch(false)
        lateCam.torch(false)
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
