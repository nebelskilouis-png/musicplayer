package com.example.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Maschinen-Modus + Werkstatt-Modus: misst über das Mikrofon laufend Lautstärke und Klangfarbe.
 * Läuft als Vordergrund-Dienst (Typ "microphone"), damit es auch bei gesperrtem
 * Bildschirm weitermisst. Ausgewertet wird in Dart (NoisePauseService).
 * Es wird nichts aufgenommen oder gespeichert – nur der Pegel (dBFS) alle 100 ms.
 */
class NoiseMonitorService : Service() {

    companion object {
        private const val CHANNEL_ID = "kobalt_noise"
        private const val NOTIF_ID = 4711
        private const val SAMPLE_RATE = 16000
        private const val CHUNK = SAMPLE_RATE / 10 // 100 ms

        @Volatile
        var running = false
            private set

        /**
         * Bekommt alle 100 ms die Messwerte auf dem Haupt-Thread:
         * [0] = Pegel dBFS (-90..0), [1] = Sprach-Anteil (0..1, Energie 250–3500 Hz),
         * [2..13] = Klangfarbe (MFCC 1–12) der lauteren Abschnitte – für die Stimm-Erkennung.
         */
        var listener: ((DoubleArray) -> Unit)? = null

        /** Fehlermeldung (z. B. kein Mikrofon-Zugriff) auf dem Haupt-Thread. */
        var errorListener: ((String) -> Unit)? = null

        fun start(context: Context) {
            val i = Intent(context, NoiseMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NoiseMonitorService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val feats = VoiceFeatures(SAMPLE_RATE)
    private var thread: Thread? = null
    @Volatile
    private var stopRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val n = buildNotification()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            reportError("Mikrofon im Hintergrund nicht erlaubt: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (thread == null) startLoop()
        return START_NOT_STICKY
    }

    private fun startLoop() {
        stopRequested = false
        running = true
        thread = Thread {
            var rec: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf, CHUNK * 2 * 2)
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    reportError("Mikrofon konnte nicht geöffnet werden")
                    return@Thread
                }
                rec.startRecording()
                val buf = ShortArray(CHUNK)
                while (!stopRequested) {
                    var got = 0
                    while (got < CHUNK && !stopRequested) {
                        val r = rec.read(buf, got, CHUNK - got)
                        if (r <= 0) break
                        got += r
                    }
                    if (got <= 0) {
                        Thread.sleep(50)
                        continue
                    }
                    var sum = 0.0
                    for (k in 0 until got) {
                        val v = buf[k] / 32768.0
                        sum += v * v
                    }
                    val rms = sqrt(sum / got)
                    val db = if (rms <= 0.0000316) -90.0 else max(-90.0, 20 * log10(rms))
                    val out = DoubleArray(2 + VoiceFeatures.NUM_CEPS)
                    out[0] = db
                    try {
                        feats.compute(buf, got, out)
                    } catch (_: Exception) {
                    }
                    main.post { listener?.invoke(out) }
                }
            } catch (e: SecurityException) {
                reportError("Kein Mikrofon-Zugriff – bitte in den App-Berechtigungen erlauben")
            } catch (e: Exception) {
                reportError("Mikrofon-Fehler: ${e.message}")
            } finally {
                try {
                    rec?.stop()
                } catch (_: Exception) {
                }
                rec?.release()
                running = false
                // Abbruch durch Fehler: Dienst + Benachrichtigung beenden
                if (!stopRequested) main.post {
                    thread = null
                    stopSelf()
                }
            }
        }.apply {
            name = "kobalt-noise"
            isDaemon = true
            start()
        }
    }

    private fun reportError(msg: String) {
        main.post { errorListener?.invoke(msg) }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Maschinen-/Werkstatt-Modus", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Hört auf Maschinen bzw. deine Stimme und pausiert die Musik"
                    setShowBadge(false)
                }
            )
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("Kobalt hört mit")
            .setContentText("Maschinen- oder Werkstatt-Modus an – nichts wird aufgenommen")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopRequested = true
        thread = null
        running = false
        super.onDestroy()
    }
}
