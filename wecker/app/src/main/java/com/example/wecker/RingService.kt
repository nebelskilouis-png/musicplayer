package com.example.wecker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArraySet

object Notif {
    const val CH = "ring"
    const val ID = 7

    fun ensureChannel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH) != null) return
        val ch = NotificationChannel(CH, "Wecker", NotificationManager.IMPORTANCE_HIGH)
        ch.setSound(null, null)
        ch.enableVibration(false)
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        ch.setBypassDnd(true)
        nm.createNotificationChannel(ch)
    }

    fun ring(c: Context, label: String, scanning: Boolean): Notification {
        val pi = PendingIntent.getActivity(
            c, 3,
            Intent(c, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(c, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("⏰ $label")
            .setContentText(if (scanning) "Jetzt den QR-Code scannen!" else "Geht nur mit dem QR-Code aus")
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build()
    }
}

/**
 * Klingelt so lange, bis der richtige QR-Code gescannt wurde (oder Notaus).
 * SCAN: Ton aus für [Prefs.scanSec] Sekunden – danach sofort wieder voll laut.
 */
class RingService : Service() {

    companion object {
        const val START = "start"
        const val SCAN = "scan"
        const val DONE = "done"

        @Volatile var active = false
            private set
        @Volatile var scanning = false
            private set
        @Volatile var deadline = 0L
            private set
        @Volatile var label = "Wecker"
            private set

        private val listeners = CopyOnWriteArraySet<() -> Unit>()
        fun listen(l: () -> Unit) { listeners.add(l) }
        fun unlisten(l: () -> Unit) { listeners.remove(l) }
        private fun changed() { for (l in listeners) l() }

        fun start(c: Context, label: String) {
            c.startForegroundService(
                Intent(c, RingService::class.java).setAction(START).putExtra("label", label)
            )
        }

        fun send(c: Context, action: String, door: Boolean = false) {
            c.startService(
                Intent(c, RingService::class.java).setAction(action).putExtra("door", door)
            )
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var vol = 1f
    private var savedVolume = -1
    private var wake: PowerManager.WakeLock? = null
    private lateinit var prefs: Prefs

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Notif.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START, null -> {
                if (intent == null && !prefs.ringActive) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val first = !active
                if (first) {
                    label = intent?.getStringExtra("label") ?: prefs.ringLabel ?: "Wecker"
                    active = true
                    scanning = false
                }
                if (!foreground()) {
                    active = false
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (first) begin()
            }
            SCAN -> {
                if (active && !scanning) {
                    val ms = prefs.scanSec * 1000L
                    scanning = true
                    deadline = System.currentTimeMillis() + ms
                    silence()
                    h.postDelayed(timeout, ms)
                    update()
                } else if (!active) stopSelf()
            }
            DONE -> {
                if (active) {
                    if (intent?.getBooleanExtra("door", false) == true) {
                        prefs.skipUntil = Fmt.tomorrowStart()
                        Scheduler.reschedule(this)
                    }
                    finishRing()
                } else stopSelf()
            }
        }
        return START_STICKY
    }

    private fun foreground(): Boolean = try {
        val n = Notif.ring(this, label, scanning)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notif.ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(Notif.ID, n)
        }
        true
    } catch (e: Exception) {
        false
    }

    private fun begin() {
        prefs.ringActive = true
        prefs.ringLabel = label
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wecker:ring").apply {
            setReferenceCounted(false)
            acquire()
        }
        if (prefs.maxVolume) {
            try {
                val am = getSystemService(AUDIO_SERVICE) as AudioManager
                savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            } catch (e: Exception) {
                savedVolume = -1
            }
        }
        ring(ramp = true)
        try {
            startActivity(Intent(this, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
        }
        changed()
    }

    private val timeout = Runnable {
        if (active && scanning) {
            scanning = false
            ring(ramp = false) // Zeit verpasst -> sofort wieder voll laut
            update()
        }
    }

    private val rampStep = object : Runnable {
        override fun run() {
            if (!active || scanning) return
            val sec = maxOf(1, prefs.rampSec)
            vol = minOf(1f, vol + 0.95f / (sec * 2f))
            player?.setVolume(vol, vol)
            if (vol < 1f) h.postDelayed(this, 500)
        }
    }

    private val toneLoop = object : Runnable {
        override fun run() {
            if (!active || scanning) return
            try {
                tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1000)
            } catch (e: Exception) {
            }
            h.postDelayed(this, 1500)
        }
    }

    private fun ring(ramp: Boolean) {
        silence()
        vol = if (ramp && prefs.rampSec > 0) 0.05f else 1f
        val p = makePlayer()
        player = p
        if (p != null) {
            p.setVolume(vol, vol)
            p.start()
            if (vol < 1f) h.postDelayed(rampStep, 500)
        } else {
            try {
                tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
                h.post(toneLoop)
            } catch (e: Exception) {
            }
        }
        if (prefs.vibrate) vibrate()
    }

    private fun makePlayer(): MediaPlayer? {
        val uris = ArrayList<Uri>()
        prefs.ringtone?.let { uris.add(Uri.parse(it)) }
        RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)?.let { uris.add(it) }
        uris.add(Settings.System.DEFAULT_ALARM_ALERT_URI)
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.let { uris.add(it) }
        uris.add(Settings.System.DEFAULT_RINGTONE_URI)
        for (u in uris) {
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                mp.setDataSource(this, u)
                mp.isLooping = true
                mp.prepare()
                return mp
            } catch (e: Exception) {
                mp.release()
            }
        }
        return null
    }

    private fun vibrator(): Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
    } catch (e: Exception) {
        null
    }

    private fun vibrate() {
        val v = vibrator() ?: return
        val eff = VibrationEffect.createWaveform(longArrayOf(0, 800, 500), intArrayOf(0, 255, 0), 1)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(eff, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                v.vibrate(eff, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        } catch (e: Exception) {
        }
    }

    private fun silence() {
        h.removeCallbacks(rampStep)
        h.removeCallbacks(toneLoop)
        player?.let {
            try {
                it.stop()
            } catch (e: Exception) {
            }
            it.release()
        }
        player = null
        tone?.release()
        tone = null
        try {
            vibrator()?.cancel()
        } catch (e: Exception) {
        }
    }

    private fun update() {
        try {
            getSystemService(NotificationManager::class.java)
                ?.notify(Notif.ID, Notif.ring(this, label, scanning))
        } catch (e: Exception) {
        }
        changed()
    }

    private fun finishRing() {
        active = false
        scanning = false
        h.removeCallbacksAndMessages(null)
        silence()
        if (savedVolume >= 0) {
            try {
                val am = getSystemService(AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0)
            } catch (e: Exception) {
            }
        }
        savedVolume = -1
        prefs.ringActive = false
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        changed()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        silence()
        wake?.let { if (it.isHeld) it.release() }
        // prefs.ringActive bleibt gesetzt, falls das System uns beendet hat -> Neustart klingelt weiter
        active = false
        scanning = false
        changed()
        super.onDestroy()
    }
}
