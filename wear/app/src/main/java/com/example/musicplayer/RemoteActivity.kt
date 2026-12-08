package com.example.musicplayer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton

/** Fernbedienung für die Handy-App. Spricht direkt mit der App, nicht über die System-Mediensteuerung. */
class RemoteActivity : Activity() {
    private lateinit var c: Controls
    private lateinit var repeatBtn: ImageButton
    private val h = Handler(Looper.getMainLooper())
    private var openedAt = 0L
    private var localPlaying: Boolean? = null // sofortige Anzeige nach Tippen
    private var localPlayingAt = 0L
    private var localRepeat: String? = null
    private var localRepeatAt = 0L
    private var seekTarget = -1L // sofortige Anzeige nach Spulen
    private var seekAt = 0L
    private var shownVolAt = 0L

    private val listener: () -> Unit = { render() }

    private val ticker = object : Runnable {
        override fun run() {
            renderProgress()
            renderStatus()
            h.postDelayed(this, 1000)
        }
    }

    private val hello = object : Runnable {
        override fun run() {
            // Abo erneuern: Handy schickt den Stand nur, solange die Uhr zuschaut
            Phone.cmd(this@RemoteActivity, "hello")
            h.postDelayed(this, 60_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        c = Controls(
            this,
            onPrev = { Phone.cmd(this, "prev") },
            onToggle = {
                val now = !(currentPlaying())
                localPlaying = now
                localPlayingAt = SystemClock.elapsedRealtime()
                c.setPlaying(now)
                Phone.cmd(this, "toggle")
            },
            onNext = { Phone.cmd(this, "next") },
            onSkip = { d ->
                val dur = Remote.state?.optLong("dur") ?: 0
                var t = currentPos() + d
                if (t < 0) t = 0
                if (dur > 0 && t > dur - 1000) t = dur - 1000
                setSeek(t)
                Phone.cmd(this, "skip:$d")
            },
            onSeek = { ms ->
                setSeek(ms)
                Phone.cmd(this, "seek:$ms")
            },
            onVolume = { dir -> Phone.cmd(this, if (dir > 0) "vol+" else "vol-") },
            onSwipeUp = {
                startActivity(Intent(this, QueueActivity::class.java))
                @Suppress("DEPRECATION") overridePendingTransition(R.anim.slide_in_bottom, R.anim.slide_out_top)
            },
            onSwipeDown = {
                startActivity(Intent(this, RemotePlaylistActivity::class.java))
                @Suppress("DEPRECATION") overridePendingTransition(R.anim.slide_in_top, R.anim.slide_out_bottom)
            },
        )
        repeatBtn = c.addExtra(R.drawable.ic_repeat) {
            val next = when (currentRepeat()) { "off" -> "all"; "all" -> "one"; else -> "off" }
            localRepeat = next
            localRepeatAt = SystemClock.elapsedRealtime()
            renderRepeat()
            c.flash(when (next) { "all" -> "Schleife: Playlist"; "one" -> "Schleife: Song"; else -> "Schleife aus" })
            Phone.cmd(this, "repeat")
        }
        Ui.setContent(this, c.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render()
    }

    override fun onResume() {
        super.onResume()
        openedAt = SystemClock.elapsedRealtime()
        shownVolAt = Remote.volAt
        repeatBtn.visibility = if (Prefs.showRepeat(this)) View.VISIBLE else View.GONE
        Remote.listen(listener)
        h.post(hello)
        h.post(ticker)
        c.focus()
        render()
    }

    override fun onPause() {
        super.onPause()
        Remote.unlisten(listener)
        h.removeCallbacks(hello)
        h.removeCallbacks(ticker)
        Phone.cmd(this, "bye")
    }

    private fun setSeek(ms: Long) {
        seekTarget = ms
        seekAt = SystemClock.elapsedRealtime()
        c.setProgress(ms, Remote.state?.optLong("dur") ?: 0)
    }

    private fun currentPos(): Long =
        if (seekTarget >= 0 && Remote.stateAt < seekAt && SystemClock.elapsedRealtime() - seekAt < 3000) seekTarget
        else Remote.positionMs()

    private fun currentPlaying(): Boolean {
        val lp = localPlaying
        if (lp != null && SystemClock.elapsedRealtime() - localPlayingAt < 2500 &&
            Remote.stateAt < localPlayingAt) return lp
        return Remote.state?.optBoolean("playing") ?: false
    }

    private fun currentRepeat(): String {
        val lr = localRepeat
        if (lr != null && SystemClock.elapsedRealtime() - localRepeatAt < 2500 && Remote.stateAt < localRepeatAt) return lr
        return Remote.state?.optString("repeat", "off") ?: "off"
    }

    private fun renderRepeat() {
        val r = currentRepeat()
        c.setExtra(repeatBtn, if (r == "one") R.drawable.ic_repeat_one else R.drawable.ic_repeat, r != "off")
    }

    private fun render() {
        val s = Remote.state
        if (s == null) {
            c.title.text = "Verbinde mit Handy…"
            c.artist.text = ""
        } else {
            c.title.text = s.optString("title").ifEmpty { "Nichts ausgewählt" }
            c.artist.text = s.optString("artist")
        }
        c.setPlaying(currentPlaying())
        renderRepeat()
        c.setCover(Remote.cover)
        // Lautstärke vom Handy anzeigen
        if (Remote.volAt > shownVolAt) {
            shownVolAt = Remote.volAt
            val parts = Remote.vol?.split("/")
            val cur = parts?.getOrNull(0)?.toIntOrNull()
            val max = parts?.getOrNull(1)?.toIntOrNull()
            if (cur != null && max != null && max > 0) c.showVolume(cur.toFloat() / max)
        }
        renderProgress()
        renderStatus()
    }

    private fun renderProgress() {
        val s = Remote.state ?: return c.setProgress(0, 0)
        c.setProgress(currentPos(), s.optLong("dur"))
        if (localPlaying != null && Remote.stateAt >= localPlayingAt) localPlaying = null
        c.setPlaying(currentPlaying())
    }

    private fun renderStatus() {
        val waited = SystemClock.elapsedRealtime() - openedAt
        c.setStatus(
            when {
                Remote.state == null && waited > 4000 -> "Keine Antwort – ist die App am Handy offen?"
                Remote.state != null && Remote.stateAt < openedAt && waited > 4000 -> "Alter Stand – Handy-App offen?"
                else -> ""
            },
        )
    }
}
