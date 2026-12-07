package com.example.musicplayer

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Play/Pause-Knopf mit Fortschrittsring (wie Spotify auf der Uhr).
 * Tippen = Play/Pause. Gedrückt halten, dann Finger im Kreis bewegen = spulen, Loslassen = springen.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PlayRing(c: Context) : View(c) {
    var playing = false
        set(v) { field = v; invalidate() }
    var progress = 0f
        set(v) { if (!scrubbing) { field = v.coerceIn(0f, 1f); invalidate() } }

    var onToggle: () -> Unit = {}
    var onScrub: (Float) -> Unit = {}       // Vorschau während des Spulens
    var onScrubEnd: (Float?) -> Unit = {}   // null = nicht bewegt -> nichts tun

    var scrubbing = false
        private set
    private var scrubFrac = 0f
    private var scrubMoved = false
    private val h = Handler(Looper.getMainLooper())
    private val playIcon = c.getDrawable(R.drawable.ic_play)!!.mutate()
    private val pauseIcon = c.getDrawable(R.drawable.ic_pause)!!.mutate()
    private val d = c.resources.displayMetrics.density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Ui.LIGHT
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x33FFFFFF
    }
    private val rect = RectF()

    private val longPress = Runnable {
        scrubbing = true
        scrubMoved = false
        scrubFrac = progress
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onScrub(scrubFrac)
        invalidate()
    }

    override fun canScrollHorizontally(direction: Int) = true // kein Wischen-zum-Schließen auf dem Knopf

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f
        val stroke = (if (scrubbing) 7 else 4) * d
        rect.set(cx - r + stroke / 2 + d, cy - r + stroke / 2 + d, cx + r - stroke / 2 - d, cy + r - stroke / 2 - d)
        val frac = if (scrubbing) scrubFrac else progress
        if (scrubbing) {
            track.strokeWidth = stroke
            cv.drawOval(rect, track)
        }
        arc.strokeWidth = stroke
        if (frac > 0f) cv.drawArc(rect, -90f, 360f * frac, false, arc)
        val inner = r - 7 * d - 5 * d
        cv.drawCircle(cx, cy, inner, fill)
        val icon = if (playing) pauseIcon else playIcon
        val s = (inner * 0.95f).toInt()
        icon.setBounds((cx - s / 2f).toInt(), (cy - s / 2f).toInt(), (cx + s / 2f).toInt(), (cy + s / 2f).toInt())
        icon.draw(cv)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                alpha = 0.85f
                h.postDelayed(longPress, 450)
            }
            MotionEvent.ACTION_MOVE -> if (scrubbing) {
                val dx = ev.x - width / 2f
                val dy = ev.y - height / 2f
                // erst ab etwas Abstand zur Mitte, sonst springt der Winkel
                if (hypot(dx, dy) > min(width, height) * 0.25f) {
                    var deg = Math.toDegrees(atan2(dx.toDouble(), (-dy).toDouble())).toFloat()
                    if (deg < 0) deg += 360f
                    scrubFrac = (deg / 360f).coerceIn(0f, 0.999f)
                    scrubMoved = true
                    onScrub(scrubFrac)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                h.removeCallbacks(longPress)
                alpha = 1f
                if (scrubbing) {
                    scrubbing = false
                    val f = if (scrubMoved) scrubFrac else null
                    if (f != null) progress = f
                    onScrubEnd(f)
                    invalidate()
                } else if (ev.x >= 0 && ev.y >= 0 && ev.x <= width && ev.y <= height) {
                    Ui.haptic(this)
                    onToggle()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                h.removeCallbacks(longPress)
                alpha = 1f
                if (scrubbing) {
                    scrubbing = false
                    onScrubEnd(null)
                    invalidate()
                }
            }
        }
        return true
    }
}

/**
 * Gemeinsame Player-Oberfläche (Fernbedienung + Offline).
 * Krone = Lautstärke, Ring um Play = Fortschritt/Spulen, Vor/Zurück halten = ein Stück springen.
 */
class Controls(
    private val a: Activity,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    private val onSkip: (Long) -> Unit,   // relativ in ms
    private val onSeek: (Long) -> Unit,   // absolut in ms
    private val onVolume: (Int) -> Unit,  // +1 / -1
    bottomLabel: String,
    onBottom: () -> Unit,
) {
    companion object {
        const val SKIP_MS = 10_000L
    }

    private val h = Handler(Looper.getMainLooper())
    private val cover = ImageView(a).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        alpha = 0.3f
    }
    val title: TextView = Ui.text(a, "", 15f, bold = true)
    val artist: TextView = Ui.text(a, "", 12f, Ui.GREY)
    private val status: TextView = Ui.text(a, "", 12f, Ui.LIGHT, lines = 2)
    private val ring = PlayRing(a)
    private var dur = 0L
    private var baseStatus = ""
    private var flashUntil = 0L
    private val unflash = Runnable { status.text = baseStatus }

    /** Reihe für kleine Symbole (Zufall, Schleife, Warteschlange …). */
    val extras: LinearLayout = Ui.row(a).apply { setPadding(0, Ui.dp(a, 2), 0, Ui.dp(a, 2)) }

    val bottom: TextView = Ui.text(a, bottomLabel, 13f, Color.WHITE, bold = true).apply {
        background = Ui.rounded(a, Ui.ROW, 16)
        setPadding(Ui.dp(a, 14), Ui.dp(a, 6), Ui.dp(a, 14), Ui.dp(a, 6))
        setOnClickListener { Ui.haptic(it); onBottom() }
    }

    private var rotAcc = 0f

    val root: View = FrameLayout(a).apply {
        setBackgroundColor(Ui.BG)
        addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val col = Ui.row(a, horizontal = false).apply {
            val side = Ui.dp(a, 30)
            setPadding(side, Ui.dp(a, 18), side, Ui.dp(a, 12))
            addView(this@Controls.title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(this@Controls.artist, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(Ui.row(a).apply {
                setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 2))
                addView(Ui.holdIcon(a, R.drawable.ic_prev, 46, onPrev) { skip(-SKIP_MS) })
                addView(ring, LinearLayout.LayoutParams(Ui.dp(a, 82), Ui.dp(a, 82)).apply {
                    setMargins(Ui.dp(a, 8), 0, Ui.dp(a, 8), 0)
                })
                addView(Ui.holdIcon(a, R.drawable.ic_next, 46, onNext) { skip(SKIP_MS) })
            })
            addView(extras)
            addView(this@Controls.bottom)
        }
        addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Krone = Lautstärke
        isFocusable = true
        isFocusableInTouchMode = true
        setOnGenericMotionListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                val f = ViewConfiguration.get(v.context).scaledVerticalScrollFactor
                rotAcc += -ev.getAxisValue(MotionEvent.AXIS_SCROLL) * f
                val step = Ui.dp(a, 30).toFloat()
                while (rotAcc >= step) { rotAcc -= step; v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onVolume(1) }
                while (rotAcc <= -step) { rotAcc += step; v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onVolume(-1) }
                true
            } else {
                false
            }
        }
    }

    init {
        ring.onToggle = onToggle
        ring.onScrub = { f -> flash("${fmt((f * dur).toLong())} / ${fmt(dur)}", 3000) }
        ring.onScrubEnd = { f ->
            if (f != null && dur > 0) {
                onSeek((f * dur).toLong())
                flash(fmt((f * dur).toLong()))
            } else {
                h.removeCallbacks(unflash)
                status.text = baseStatus
            }
        }
    }

    /** Krone soll wieder die Lautstärke bekommen (z. B. nach Rückkehr). */
    fun focus() {
        root.requestFocus()
    }

    private fun skip(d: Long) {
        onSkip(d)
        flash(if (d > 0) "+${d / 1000} s" else "−${-d / 1000} s")
    }

    fun setPlaying(p: Boolean) {
        ring.playing = p
    }

    fun setProgress(pos: Long, duration: Long) {
        dur = duration
        ring.progress = if (duration > 0) pos.toFloat() / duration else 0f
    }

    fun setCover(b: Bitmap?) {
        cover.setImageBitmap(b)
    }

    fun setStatus(s: String) {
        baseStatus = s
        if (SystemClock.elapsedRealtime() >= flashUntil && !ring.scrubbing) status.text = s
    }

    /** Kurz einen Hinweis zeigen (Lautstärke, Spulen). */
    fun flash(s: String, ms: Long = 1500) {
        flashUntil = SystemClock.elapsedRealtime() + ms
        status.text = s
        h.removeCallbacks(unflash)
        h.postDelayed(unflash, ms)
    }

    /** Kleines Symbol in der Extra-Reihe. */
    fun addExtra(res: Int, onClick: () -> Unit): ImageButton =
        Ui.smallIcon(a, res) { onClick() }.also { extras.addView(it) }

    fun setExtra(b: ImageButton, res: Int, active: Boolean) {
        b.setImageResource(res)
        b.setColorFilter(if (active) Ui.LIGHT else Color.WHITE)
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
