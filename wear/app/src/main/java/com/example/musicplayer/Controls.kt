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
    private val playIcon = c.getDrawable(R.drawable.ic_play)!!.mutate().apply { setTint(Ui.ACCENT) }
    private val pauseIcon = c.getDrawable(R.drawable.ic_pause)!!.mutate().apply { setTint(Ui.ACCENT) }
    private val d = c.resources.displayMetrics.density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Ui.LIGHT
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF16357F.toInt() // blauer Rahmen
    }
    private val rect = RectF()

    private val longPress = Runnable {
        scrubbing = true
        scrubMoved = false
        scrubFrac = progress
        parent?.requestDisallowInterceptTouchEvent(true) // ab jetzt gehört der Finger dem Ring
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
        track.strokeWidth = stroke
        cv.drawOval(rect, track)
        arc.strokeWidth = stroke
        if (frac > 0f) cv.drawArc(rect, -90f, 360f * frac, false, arc)
        val inner = r - 7 * d - 4 * d
        cv.drawCircle(cx, cy, inner, fill)
        val icon = if (playing) pauseIcon else playIcon
        val s = (inner * 0.95f).toInt()
        icon.setBounds((cx - s / 2f).toInt(), (cy - s / 2f).toInt(), (cx + s / 2f).toInt(), (cy + s / 2f).toInt())
        icon.draw(cv)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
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

/** Lautstärke-Balken am rechten Rand (Bogen), blendet sich nach kurzer Zeit aus. */
class VolumeArc(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 6 * d
        color = 0x40FFFFFF
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 6 * d
        color = Ui.LIGHT
    }
    private val rect = RectF()
    private var frac = 0f
    private val hide = Runnable { animate().alpha(0f).setDuration(300).start() }

    init {
        alpha = 0f
    }

    fun show(f: Float) {
        frac = f.coerceIn(0f, 1f)
        invalidate()
        animate().cancel()
        alpha = 1f
        removeCallbacks(hide)
        postDelayed(hide, 1500)
    }

    override fun onDraw(cv: Canvas) {
        val inset = 6 * d
        rect.set(inset, inset, width - inset, height - inset)
        // Bogen rechts: von unten (+40°) nach oben (-40°), 0° = 3 Uhr
        cv.drawArc(rect, 40f, -80f, false, track)
        if (frac > 0f) cv.drawArc(rect, 40f, -80f * frac, false, fill)
    }
}

/** Erkennt Wischen hoch/runter über dem ganzen Player (Knöpfe bekommen dann „Abbrechen“). */
class SwipeFrame(c: Context) : FrameLayout(c) {
    var onSwipeUp: (() -> Unit)? = null
    var onSwipeDown: (() -> Unit)? = null
    var onSwipeRight: (() -> Unit)? = null
    private var x0 = 0f
    private var y0 = 0f
    private var fired = false
    private val dist = 40 * c.resources.displayMetrics.density

    private fun check(ev: MotionEvent): Boolean {
        val dx = ev.x - x0
        val dy = ev.y - y0
        if (fired) return false
        val r = onSwipeRight
        if (r != null && dx > dist && dx > kotlin.math.abs(dy) * 1.5f) {
            fired = true
            r()
            return true
        }
        if (kotlin.math.abs(dy) < dist || kotlin.math.abs(dy) < kotlin.math.abs(dx) * 1.5f) return false
        val cb = if (dy < 0) onSwipeUp else onSwipeDown
        if (cb == null) return false
        fired = true
        cb()
        return true
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = ev.x; y0 = ev.y; fired = false }
            MotionEvent.ACTION_MOVE -> return check(ev)
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = ev.x; y0 = ev.y; fired = false }
            MotionEvent.ACTION_MOVE -> check(ev)
        }
        return true
    }
}

/**
 * Gemeinsame Player-Oberfläche (Fernbedienung + Offline). Kompakt fürs runde Display.
 * Krone = Lautstärke (Balken am Rand), Ring um Play = Fortschritt/Spulen,
 * Vor/Zurück halten = ein Stück springen, Wischen hoch/runter = andere Bildschirme.
 */
class Controls(
    private val a: Activity,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    private val onSkip: (Long) -> Unit,   // relativ in ms
    private val onSeek: (Long) -> Unit,   // absolut in ms
    private val onVolume: (Int) -> Unit,  // +1 / -1
    onSwipeUp: (() -> Unit)? = null,
    onSwipeDown: (() -> Unit)? = null,
) {
    private var skipMs = 10_000L
    private var crownStep = 30
    private var volBar = true

    private val h = Handler(Looper.getMainLooper())
    private val cover = ImageView(a).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        alpha = 0.3f
    }
    val title: TextView = Ui.text(a, "", 13f, bold = true)
    val artist: TextView = Ui.text(a, "", 11f, Ui.GREY)
    private val status: TextView = Ui.text(a, "", 11f, Ui.LIGHT).apply { visibility = View.GONE }
    private val ring = PlayRing(a)
    private val volume = VolumeArc(a)
    private var dur = 0L
    private var baseStatus = ""
    private var flashUntil = 0L
    private val unflash = Runnable { showStatus(baseStatus) }

    /** Reihe für kleine Symbole (Zufall, Schleife …). */
    val extras: LinearLayout = Ui.row(a)

    private var rotAcc = 0f

    val root: View = SwipeFrame(a).apply {
        this.onSwipeUp = onSwipeUp
        this.onSwipeDown = onSwipeDown
        this.onSwipeRight = {
            a.finish()
            @Suppress("DEPRECATION") a.overridePendingTransition(R.anim.stay, R.anim.slide_out_right)
        }
        setBackgroundColor(Ui.BG)
        addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val col = Ui.row(a, horizontal = false).apply {
            setPadding(0, Ui.dp(a, 22), 0, Ui.dp(a, 6))
            val textLp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(Ui.dp(a, 40), 0, Ui.dp(a, 40), 0)
            } }
            addView(this@Controls.title, textLp())
            addView(this@Controls.artist, textLp())
            addView(status, textLp())
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(a, 4), Ui.dp(a, 2), Ui.dp(a, 4), 0)
                addView(Ui.holdIcon(a, R.drawable.ic_prev, 52, onPrev) { skip(-skipMs) })
                addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
                addView(ring, LinearLayout.LayoutParams(Ui.dp(a, 112), Ui.dp(a, 112)))
                addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
                addView(Ui.holdIcon(a, R.drawable.ic_next, 52, onNext) { skip(skipMs) })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(extras)
        }
        addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(volume, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Krone = Lautstärke
        isFocusable = true
        isFocusableInTouchMode = true
        setOnGenericMotionListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                val f = ViewConfiguration.get(v.context).scaledVerticalScrollFactor
                rotAcc += -ev.getAxisValue(MotionEvent.AXIS_SCROLL) * f
                val step = Ui.dp(a, crownStep).toFloat()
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
                showStatus(baseStatus)
            }
        }
    }

    /** Einstellungen übernehmen + Krone wieder auf Lautstärke (bei jedem Zurückkommen). */
    fun focus() {
        skipMs = Prefs.skipSec(a) * 1000L
        crownStep = Prefs.crownStep(a)
        volBar = Prefs.volBar(a)
        cover.visibility = if (Prefs.coverBg(a)) View.VISIBLE else View.GONE
        if (Prefs.keepOn(a)) a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else a.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root.requestFocus()
    }

    private fun skip(d: Long) {
        onSkip(d)
        flash(if (d > 0) "+${d / 1000} s" else "−${-d / 1000} s")
    }

    /** Lautstärke-Balken am Rand zeigen (0..1). */
    fun showVolume(f: Float) {
        if (volBar) volume.show(f) else flash("🔊  ${(f * 100).toInt()} %")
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

    private fun showStatus(s: String) {
        status.text = s
        status.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE
    }

    fun setStatus(s: String) {
        baseStatus = s
        if (SystemClock.elapsedRealtime() >= flashUntil && !ring.scrubbing) showStatus(s)
    }

    /** Kurz einen Hinweis zeigen (Spulen). */
    fun flash(s: String, ms: Long = 1500) {
        flashUntil = SystemClock.elapsedRealtime() + ms
        showStatus(s)
        h.removeCallbacks(unflash)
        h.postDelayed(unflash, ms)
    }

    /** Kleines Symbol unter den Knöpfen. */
    fun addExtra(res: Int, onClick: () -> Unit): ImageButton =
        Ui.smallIcon(a, res, 32) { onClick() }.also { extras.addView(it) }

    fun setExtra(b: ImageButton, res: Int, active: Boolean) {
        b.setImageResource(res)
        b.setColorFilter(if (active) Ui.LIGHT else Color.WHITE)
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
