package com.example.wecker

import android.Manifest
import android.app.Activity
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.ResultPoint
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView

object Qr {
    fun bitmap(text: String, size: Int): Bitmap {
        val hints = HashMap<EncodeHintType, Any>()
        hints[EncodeHintType.MARGIN] = 1
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val w = m.width
        val hgt = m.height
        val px = IntArray(w * hgt)
        for (y in 0 until hgt) {
            for (x in 0 until w) {
                px[y * w + x] = if (m.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(px, w, hgt, Bitmap.Config.ARGB_8888)
    }

    /** Speichert den Code als druckfertiges Bild in der Galerie und öffnet "Teilen". */
    fun saveAndShare(a: Activity, code: String, name: String) {
        try {
            val out = Bitmap.createBitmap(1240, 1500, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            cv.drawColor(Color.WHITE)
            cv.drawBitmap(bitmap(code, 1000), 120f, 100f, null)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 80f
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
            cv.drawText(name, 620f, 1260f, paint)
            paint.textSize = 40f
            paint.isFakeBoldText = false
            cv.drawText("Wecker-App", 620f, 1360f, paint)

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Wecker")
            }
            val uri = a.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                a.toast("Speichern fehlgeschlagen")
                return
            }
            a.contentResolver.openOutputStream(uri)?.use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            a.toast("Gespeichert unter Bilder/Wecker")
            val share = Intent(Intent.ACTION_SEND)
                .setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(share, "Drucken / Teilen"))
        } catch (e: Exception) {
            a.toast("Fehler: ${e.message}")
        }
    }
}

/** Scannt einen beliebigen QR- oder Strichcode und gibt den Text zurück ("code"). */
class ScanActivity : AppCompatActivity() {
    private var view: DecoratedBarcodeView? = null
    private var done = false
    private var torchOn = false
    private var torchBtn: com.google.android.material.button.MaterialButton? = null
    private lateinit var frame: FrameLayout

    private val cb = object : BarcodeCallback {
        override fun barcodeResult(result: BarcodeResult) {
            val t = result.text ?: return
            if (done) return
            done = true
            try {
                view?.setTorchOff()
            } catch (e: Exception) {
            }
            setResult(RESULT_OK, Intent().putExtra("code", t))
            finish()
        }

        override fun possibleResultPoints(resultPoints: MutableList<ResultPoint>) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = Screen(this, intent.getStringExtra("title") ?: "Code scannen", back = true)
        val prefs = Prefs(this)
        torchOn = prefs.torch
        val tb = torchButton {
            torchOn = !torchOn
            prefs.torch = torchOn
            torchBtn?.styleTorch(torchOn)
            try {
                if (torchOn) view?.setTorchOn() else view?.setTorchOff()
            } catch (e: Exception) {
            }
        }
        tb.styleTorch(torchOn)
        torchBtn = tb
        s.actions.addView(tb)
        s.content.addView(txt("Halte den Code in den Rahmen.", 15f, C.MUTED))
        val card = MaterialCardView(this)
        card.radius = dpf(28)
        card.cardElevation = 0f
        card.strokeWidth = dp(2)
        card.strokeColor = C.ACCENT
        card.setCardBackgroundColor(Color.BLACK)
        frame = FrameLayout(this)
        card.addView(frame, FrameLayout.LayoutParams(MATCH, MATCH))
        s.content.put(card, 16, MATCH, dp(440))
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) setup()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    private fun setup() {
        val v = DecoratedBarcodeView(this)
        v.setStatusText("")
        v.decodeContinuous(cb)
        frame.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        view = v
        v.resume()
        if (torchOn) frame.postDelayed({ try { view?.setTorchOn() } catch (e: Exception) {} }, 700)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) setup()
        else {
            toast("Ohne Kamera kann nicht gescannt werden")
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        val v = view ?: return
        v.resume()
        if (torchOn) frame.postDelayed({ try { view?.setTorchOn() } catch (e: Exception) {} }, 700)
    }

    override fun onPause() {
        super.onPause()
        try {
            view?.setTorchOff()
        } catch (e: Exception) {
        }
        view?.pause()
    }
}
