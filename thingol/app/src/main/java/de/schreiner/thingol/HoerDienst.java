package de.schreiner.thingol;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.RecognitionListener;
import org.vosk.android.SpeechService;

import java.io.File;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Hört im Hintergrund zu (offline, Vosk). Hält KEINEN Audio-Fokus beim Zuhören,
 * deshalb läuft Musik ungestört weiter. Beim Antworten wird die Musik nur kurz leiser.
 */
public class HoerDienst extends Service implements RecognitionListener {
    static final String STOPP = "de.schreiner.thingol.STOPP";
    private static final String KANAL = "thingol";

    static volatile HoerDienst laeuft;
    static volatile String status = "Aus";
    static volatile String zuletzt = "";
    static volatile String antwort = "";
    static volatile int kalibrierRest = 0;
    static volatile Runnable beobachter;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Model model;
    private SpeechService sprache;
    private TextToSpeech tts;
    private volatile boolean ttsBereit;
    private PowerManager.WakeLock lock;
    private AudioManager audio;
    private AudioFocusRequest fokus;
    private ToneGenerator ton;
    private Befehle befehle;
    private long wartenBis;
    private boolean gestartet;
    private int nr;

    private final AudioAttributes sprachAttr = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    private final Runnable weiterHoeren = () -> {
        fokusWeg();
        if (sprache != null) sprache.setPause(false);
    };

    @Override
    public void onCreate() {
        super.onCreate();
        laeuft = this;
        Daten.laden(this);
        befehle = new Befehle(Daten.masse);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        try {
            ton = new ToneGenerator(AudioManager.STREAM_MUSIC, 70);
        } catch (RuntimeException ignored) {
        }
        tts = new TextToSpeech(this, st -> {
            if (st != TextToSpeech.SUCCESS) return;
            tts.setLanguage(Locale.GERMANY);
            tts.setAudioAttributes(sprachAttr);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { fertigGesprochen(); }
                @Override public void onError(String id) { fertigGesprochen(); }
                @Override public void onStop(String id, boolean interrupted) { fertigGesprochen(); }
            });
            ttsBereit = true;
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOPP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        vordergrund();
        if (lock == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "thingol:hoeren");
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        if (!gestartet) {
            gestartet = true;
            new Thread(this::starten, "thingol-start").start();
        }
        return START_NOT_STICKY;
    }

    private void vordergrund() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(KANAL, "Thingol hört zu", NotificationManager.IMPORTANCE_LOW));
        PendingIntent oeffnen = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopp = PendingIntent.getService(this, 1,
                new Intent(this, HoerDienst.class).setAction(STOPP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, KANAL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Thingol hört zu")
                .setContentText("Sag „Thingol …“ für eine Frage")
                .setContentIntent(oeffnen)
                .addAction(new Notification.Action.Builder(null, "Stopp", stopp).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(1, n);
        }
    }

    private void starten() {
        setStatus("Lade Sprachmodell … (beim ersten Mal kurz warten)");
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS);
            File dir = Modell.bereitstellen(this);
            model = new Model(dir.getAbsolutePath());
            Recognizer rec = new Recognizer(model, 16000.0f);
            main.post(() -> {
                if (laeuft != this) return;
                try {
                    sprache = new SpeechService(rec, 16000.0f);
                    sprache.startListening(this);
                    setStatus("Hört zu");
                } catch (Exception e) {
                    setStatus("Fehler Mikrofon: " + e.getMessage());
                }
            });
        } catch (Exception e) {
            setStatus("Fehler: " + e.getMessage());
        }
    }

    @Override
    public void onDestroy() {
        laeuft = null;
        main.removeCallbacksAndMessages(null);
        if (sprache != null) {
            sprache.stop();
            sprache.shutdown();
        }
        if (tts != null) tts.shutdown();
        fokusWeg();
        if (ton != null) ton.release();
        if (model != null) model.close();
        if (lock != null && lock.isHeld()) lock.release();
        kalibrierRest = 0;
        setStatus("Aus");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------------------------------------------------------- Erkennung

    @Override
    public void onPartialResult(String hypothesis) {}

    @Override
    public void onResult(String hypothesis) {
        verarbeite(text(hypothesis));
    }

    @Override
    public void onFinalResult(String hypothesis) {
        verarbeite(text(hypothesis));
    }

    @Override
    public void onError(Exception e) {
        setStatus("Fehler: " + e.getMessage());
    }

    @Override
    public void onTimeout() {}

    private static String text(String json) {
        try {
            return new JSONObject(json).optString("text", "").trim();
        } catch (Exception e) {
            return "";
        }
    }

    private void verarbeite(String text) {
        if (text.isEmpty()) return;
        zuletzt = text;
        Daten.mitschreiben(this, text);
        List<String> w = Befehle.woerter(text);

        if (kalibrierRest > 0) {
            String v = String.join("", w);
            if (v.length() >= 3 && v.length() <= 25) {
                Daten.varianteHinzu(this, v);
                kalibrierRest--;
                if (kalibrierRest == 0) sag("Fertig. Jetzt kenne ich meinen Namen.");
                else piep();
            }
            melden();
            return;
        }

        long jetzt = SystemClock.elapsedRealtime();
        List<String> befehl = null;
        int i = Weckwort.finde(w, Daten.varianten);
        if (i >= 0) befehl = w.subList(i, w.size());
        else if (jetzt < wartenBis) befehl = w;
        wartenBis = 0;
        if (befehl == null) {
            melden();
            return;
        }
        if (befehl.isEmpty()) {
            piep();
            wartenBis = jetzt + 8000; // nach dem Piep 8 Sekunden Zeit für die Frage
            melden();
            return;
        }
        String antwort = befehle.verarbeite(befehl, System.currentTimeMillis(), Calendar.getInstance());
        Daten.speichern(this);
        melden();
        if (antwort == null) return;
        if (antwort.isEmpty()) {
            if (tts != null) tts.stop();
            return;
        }
        sag(antwort);
    }

    // ---------------------------------------------------------------- Ausgabe

    private void piep() {
        if (ton != null) ton.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
    }

    private void sag(String s) {
        antwort = s;
        melden();
        if (!ttsBereit) {
            piep();
            return;
        }
        if (sprache != null) sprache.setPause(true); // sich selbst nicht zuhören
        fokusHolen();
        tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "t" + (++nr));
        main.removeCallbacks(weiterHoeren);
        main.postDelayed(weiterHoeren, 20000); // Sicherheit, falls TTS sich nicht meldet
    }

    private void fertigGesprochen() {
        main.removeCallbacks(weiterHoeren);
        main.postDelayed(weiterHoeren, 300);
    }

    private void fokusHolen() {
        if (!Daten.ducken || audio == null) return;
        fokus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(sprachAttr)
                .build();
        audio.requestAudioFocus(fokus);
    }

    private void fokusWeg() {
        if (fokus != null && audio != null) audio.abandonAudioFocusRequest(fokus);
        fokus = null;
    }

    // ---------------------------------------------------------------- UI

    private void setStatus(String s) {
        status = s;
        melden();
    }

    private void melden() {
        main.post(() -> {
            Runnable b = beobachter;
            if (b != null) b.run();
        });
    }
}
