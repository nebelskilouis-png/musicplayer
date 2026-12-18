package de.schreiner.tresor;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.BaseAdapter;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.CompositePageTransformer;
import androidx.viewpager2.widget.MarginPageTransformer;
import androidx.viewpager2.widget.ViewPager2;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public class MainActivity extends Activity {

    static final int BG = 0xFF0E0F13, SURF = 0xFF181A20, SURF2 = 0xFF23262E, TXT = 0xFFF2F3F7,
            SUB = 0xFF9097A6, ACC = 0xFF8AB4F8, ON_ACC = 0xFF0A1C3A, RED = 0xFFF28B82, GREEN = 0xFF81C995;
    static final int REQ_DELETE = 10, REQ_PERM = 11;
    static final int NONE = 0, FWD = 1, BACK = -1, FADE = 2;

    FrameLayout root;
    Vault vault;
    SharedPreferences sp;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService exec = Executors.newFixedThreadPool(3);
    final ExecutorService importExec = Executors.newSingleThreadExecutor();
    LruCache<String, Bitmap> cache;

    boolean locked = true, allowLeave = false, bioPrompted = false, arrange = false;
    String screen = "", lastScreen = "albums";
    Vault.Album curAlbum;
    final Set<String> sel = new LinkedHashSet<>();
    ArrayList<Uri> pendingGalleryDelete = new ArrayList<>();
    /** Ausgewählte Fotos/Videos, für die gerade das Ziel-Album gewählt wird */
    List<G> pendingPicks;
    boolean pickerNeedsReload = false;
    int insL, insT, insR, insB, imeB;

    // Sperr-Timing
    volatile boolean checking = false;
    boolean resumed = false;
    long leftAt = 0, openUntil = 0;
    TextView tempPill;
    static final long[] GRACE_MS = {0, 10000, 30000, 60000, 300000};
    static final String[] GRACE_NAMES = {"Sofort", "Nach 10 Sekunden", "Nach 30 Sekunden", "Nach 1 Minute", "Nach 5 Minuten"};
    static final int[] TEMP_MIN = {5, 10, 15, 30, 60};
    static final String[] TEMP_NAMES = {"5 Minuten", "10 Minuten", "15 Minuten", "30 Minuten", "1 Stunde"};
    static final String[] AFTER_IMPORT = {"Aus der Galerie löschen", "Jedes Mal fragen", "In der Galerie lassen"};

    // Album-Ansicht (für Auswahl ohne Neuaufbau)
    ArrayList<Vault.Img> curImgs;
    RecyclerView curRv;
    FrameLayout headBox;
    View curFab;

    // ======================================================================
    // Lebenszyklus / Sperre
    // ======================================================================

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        w.setDecorFitsSystemWindows(false);
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);

        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets s = ins.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars());
            android.graphics.Insets im = ins.getInsets(WindowInsets.Type.ime());
            insL = s.left; insT = s.top; insR = s.right; insB = s.bottom; imeB = im.bottom;
            applyPadding();
            return WindowInsets.CONSUMED;
        });
        setContentView(root);

        sp = getSharedPreferences("settings", MODE_PRIVATE);
        cache = new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 6)) {
            @Override
            protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
        };
        try {
            vault = Vault.get(this);
        } catch (Exception e) {
            TextView t = text("Tresor konnte nicht geöffnet werden:\n" + e, 16, RED);
            t.setPadding(dp(24), dp(48), dp(24), dp(24));
            root.addView(t);
            return;
        }
        if (!sp.contains("hash")) showSetup(false);
        else showLock();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        allowLeave = false;
        if (vault == null) return;
        if (locked && "lock".equals(screen) && !bioPrompted && bioOn()) {
            bioPrompted = true;
            root.postDelayed(this::startBio, 300);
        }
        if (!locked && "settings".equals(screen)) showSettings(NONE);
        if (!locked && "picker".equals(screen) && pickerNeedsReload && videoAccess()) {
            pickerNeedsReload = false;
            showPicker();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try { if (player != null && player.isPlaying()) player.pause(); } catch (Exception ignored) { }
        if (viewerPause != null) viewerPause.run();
        resumed = false;
    }

    @Override
    protected void onStart() {
        super.onStart();
        checkAway();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (vault == null || !sp.contains("hash") || "setup".equals(screen)) return;
        if (locked) {
            // schon gesperrt: Biometrie beim Zurückkommen wieder anbieten (nicht während der Abfrage selbst)
            if (!allowLeave) bioPrompted = false;
            return;
        }
        if (allowLeave) return;
        PowerManager pm = getSystemService(PowerManager.class);
        boolean screenOff = pm != null && !pm.isInteractive();
        if (screenOff && sp.getBoolean("lockScreenOff", true)) { lockNow(); return; }
        if (!tempOpen() && graceMs() <= 0) { lockNow(); return; }
        leftAt = SystemClock.elapsedRealtime();
        scheduleBgCheck();
    }

    long graceMs() { return GRACE_MS[Math.min(sp.getInt("grace", 0), GRACE_MS.length - 1)]; }

    int tempMinutes() { return TEMP_MIN[Math.min(sp.getInt("tempDur", 2), TEMP_MIN.length - 1)]; }

    boolean tempOpen() { return openUntil > SystemClock.elapsedRealtime(); }

    /** true, wenn die Abwesenheit so lang war, dass gesperrt werden muss. */
    boolean awayTooLong() {
        if (leftAt == 0 || tempOpen()) return false;
        long start = Math.max(leftAt, openUntil);
        return SystemClock.elapsedRealtime() - start >= graceMs();
    }

    void checkAway() {
        if (locked || leftAt == 0) { leftAt = 0; return; }
        ui.removeCallbacks(bgCheck);
        if (awayTooLong()) lockNow();
        leftAt = 0;
    }

    final Runnable bgCheck = new Runnable() {
        @Override
        public void run() {
            if (locked || leftAt == 0) return;
            if (awayTooLong()) lockNow();
            else scheduleBgCheck();
        }
    };

    void scheduleBgCheck() {
        ui.removeCallbacks(bgCheck);
        long now = SystemClock.elapsedRealtime();
        long due = Math.max(leftAt, openUntil) + graceMs();
        ui.postDelayed(bgCheck, Math.max(1000, due - now + 200));
    }

    // ---------- Temporär offen ----------

    final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!tempOpen()) {
                if (openUntil != 0) {
                    openUntil = 0;
                    if (!locked && resumed) toast("Offen-Modus abgelaufen – Tresor sperrt wieder beim Verlassen");
                }
                updatePill();
                return;
            }
            updatePill();
            ui.postDelayed(this, 1000);
        }
    };

    void startTempOpen() {
        openUntil = SystemClock.elapsedRealtime() + tempMinutes() * 60000L;
        toast("Tresor bleibt " + TEMP_NAMES[Math.min(sp.getInt("tempDur", 2), TEMP_NAMES.length - 1)] + " offen");
        ui.removeCallbacks(tick);
        ui.post(tick);
        if ("albums".equals(screen)) showAlbums(NONE);
    }

    void endTempOpen() {
        openUntil = 0;
        ui.removeCallbacks(tick);
        updatePill();
        if ("albums".equals(screen)) showAlbums(NONE);
    }

    void updatePill() {
        boolean show = tempOpen() && !locked && !"viewer".equals(screen) && !"video".equals(screen) && !"lock".equals(screen)
                && !screen.startsWith("setup");
        if (!show) {
            if (tempPill != null && tempPill.getParent() != null) ((ViewGroup) tempPill.getParent()).removeView(tempPill);
            return;
        }
        if (tempPill == null) {
            tempPill = text("", 14, ACC);
            tempPill.setTypeface(medium());
            tempPill.setGravity(Gravity.CENTER_VERTICAL);
            Drawable ic = getDrawable(R.drawable.ic_lock_open);
            if (ic != null) {
                ic = ic.mutate();
                ic.setTint(ACC);
                ic.setBounds(0, 0, dp(18), dp(18));
                tempPill.setCompoundDrawables(ic, null, null, null);
                tempPill.setCompoundDrawablePadding(dp(8));
            }
            tempPill.setPadding(dp(14), 0, dp(16), 0);
            tempPill.setBackground(new RippleDrawable(ColorStateList.valueOf(0x338AB4F8), rounded(SURF2, 18), null));
            tempPill.setElevation(dp(6));
            tempPill.setOnClickListener(v -> lockSheet());
        }
        long left = Math.max(0, openUntil - SystemClock.elapsedRealtime()) / 1000;
        tempPill.setText(String.format(java.util.Locale.GERMANY, "Offen · %d:%02d", left / 60, left % 60));
        if (tempPill.getParent() == null) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, dp(40), Gravity.BOTTOM | Gravity.START);
            lp.setMargins(dp(20), dp(20), dp(20), dp(28));
            root.addView(tempPill, lp);
        }
    }

    void lockSheet() {
        ArrayList<SItem> items = new ArrayList<>();
        items.add(new SItem(R.drawable.ic_lock, "Jetzt sperren", this::lockNow));
        String dur = TEMP_NAMES[Math.min(sp.getInt("tempDur", 2), TEMP_NAMES.length - 1)];
        if (tempOpen()) {
            items.add(new SItem(R.drawable.ic_timer, "Neu starten (" + dur + ")", this::startTempOpen));
            items.add(new SItem(R.drawable.ic_close, "Offen lassen beenden", this::endTempOpen));
        } else {
            items.add(new SItem(R.drawable.ic_lock_open, dur + " offen lassen", this::startTempOpen));
        }
        sheet(tempOpen() ? "Offen-Modus aktiv – sperrt sich danach automatisch wieder"
                : "Offen lassen: Beim Verlassen der App wird nicht gesperrt, bis die Zeit abgelaufen ist", items);
    }

    void lockNow() {
        locked = true;
        bioPrompted = false;
        leftAt = 0;
        openUntil = 0;
        checking = false;
        ui.removeCallbacks(bgCheck);
        ui.removeCallbacks(tick);
        arrange = false;
        pendingPicks = null;
        sel.clear();
        cache.evictAll();
        showLock();
    }

    void unlock() {
        locked = false;
        sp.edit().putInt("fails", 0).putLong("lockUntil", 0).apply();
        hideKeyboard();
        boolean albumOk = curAlbum != null && vault.albums.contains(curAlbum);
        if ("viewer".equals(lastScreen) && albumOk && sp.getBoolean("resume", true) && lastViewImg != null) {
            showAlbum(curAlbum, NONE);
            int idx = -1;
            for (int i = 0; i < curImgs.size(); i++) if (curImgs.get(i).id.equals(lastViewImg)) { idx = i; break; }
            if (idx >= 0) {
                saveAlbumScroll(curAlbum);
                showViewer(curAlbum, curImgs, idx);
            }
        } else if (("album".equals(lastScreen) || "viewer".equals(lastScreen)) && albumOk) showAlbum(curAlbum, FADE);
        else if ("settings".equals(lastScreen)) showSettings(FADE);
        else showAlbums(FADE);
        if (!pendingGalleryDelete.isEmpty()) {
            ArrayList<Uri> l = pendingGalleryDelete;
            pendingGalleryDelete = new ArrayList<>();
            afterImportGallery(l);
        }
    }

    @Override
    public void onBackPressed() {
        switch (screen) {
            case "album":
                if (arrange) { arrange = false; showAlbum(curAlbum, NONE); }
                else if (!sel.isEmpty()) { sel.clear(); refreshAlbumState(); }
                else showAlbums(BACK);
                return;
            case "albums":
                if (pendingPicks != null) { pendingPicks = null; showAlbums(BACK); return; }
                if (arrange) { arrange = false; showAlbums(NONE); return; }
                super.onBackPressed();
                return;
            case "video":
                if (videoBack != null) videoBack.run(); else showAlbum(curAlbum, BACK);
                return;
            case "viewer":
                if (viewerBack != null) viewerBack.run(); else showAlbum(curAlbum, BACK);
                return;
            case "picker":
                showAlbum(curAlbum, BACK);
                return;
            case "settings":
                showAlbums(BACK);
                return;
            case "setupChange":
                showSettings(BACK);
                return;
            default:
                super.onBackPressed();
        }
    }

    // ---------- Bildschirmwechsel ----------

    void setScreen(String name, View v, int dir) {
        if (screenCleanup != null) {
            Runnable c = screenCleanup;
            screenCleanup = null;
            c.run();
        }
        screen = name;
        if (!"viewer".equals(name) && !"video".equals(name)) systemBars(true);
        root.removeAllViews();
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        applyPadding();
        updatePill();
        if (dir == NONE) return;
        v.setAlpha(0f);
        if (dir == FWD || dir == BACK) v.setTranslationX(dp(32) * dir);
        v.animate().alpha(1f).translationX(0f).setDuration(dir == FADE ? 180 : 230)
                .setInterpolator(new DecelerateInterpolator(1.8f)).start();
    }

    void applyPadding() {
        if ("viewer".equals(screen) || "video".equals(screen)) root.setPadding(0, 0, 0, 0);
        else root.setPadding(insL, insT, insR, Math.max(insB, imeB));
    }

    void systemBars(boolean show) {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        if (show) c.show(WindowInsets.Type.systemBars());
        else {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.systemBars());
        }
    }

    // ---------- Code / Passwort / Muster ----------

    String lockType() { return sp.getString("type", "pin"); }

    static String typeName(String t) {
        switch (t) {
            case "pass": return "Passwort";
            case "pattern": return "Muster";
            default: return "PIN";
        }
    }

    static byte[] pbkdf2(String s, byte[] salt) {
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return f.generateSecret(new PBEKeySpec(s.toCharArray(), salt, 40000, 256)).getEncoded();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    void saveSecret(String type, String s) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        sp.edit().putString("type", type)
                .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString("hash", Base64.encodeToString(pbkdf2(s, salt), Base64.NO_WRAP))
                .putInt("plen", "pin".equals(type) ? s.length() : 0)
                .putInt("fails", 0).putLong("lockUntil", 0).commit();
    }

    boolean checkSecret(String s) {
        byte[] salt = Base64.decode(sp.getString("salt", ""), Base64.NO_WRAP);
        byte[] want = Base64.decode(sp.getString("hash", ""), Base64.NO_WRAP);
        return MessageDigest.isEqual(want, pbkdf2(s, salt));
    }

    static String validate(String type, String s) {
        switch (type) {
            case "pattern": return s.split("-").length < 4 ? "Mindestens 4 Punkte verbinden" : null;
            case "pass": return s.length() < 4 ? "Mindestens 4 Zeichen" : null;
            default: return s.length() < 4 ? "Mindestens 4 Ziffern" : null;
        }
    }

    // ---------- Biometrie ----------

    boolean bioAvailable() {
        BiometricManager bm = getSystemService(BiometricManager.class);
        return bm != null && bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                == BiometricManager.BIOMETRIC_SUCCESS;
    }

    boolean bioOn() { return sp.getBoolean("bio", false) && bioAvailable(); }

    void startBio() {
        if (!locked || !bioOn() || isFinishing()) return;
        if (System.currentTimeMillis() < sp.getLong("lockUntil", 0)) return;
        try {
            BiometricPrompt bp = new BiometricPrompt.Builder(this)
                    .setTitle("Tresor entsperren")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    .setNegativeButton(typeName(lockType()) + " verwenden", getMainExecutor(), (d, w) -> { })
                    .build();
            allowLeave = true;
            bp.authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                    allowLeave = false;
                    if (locked) unlock();
                }

                @Override
                public void onAuthenticationError(int code, CharSequence msg) {
                    allowLeave = false;
                }
            });
        } catch (Exception e) {
            toast("Biometrie nicht verfügbar");
        }
    }

    // ======================================================================
    // Sperrbildschirm + Einrichtung
    // ======================================================================

    View lockHeader(int icon, String title, TextView msg) {
        LinearLayout l = vbox();
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView ic = new ImageView(this);
        ic.setImageResource(icon);
        ic.setColorFilter(ACC);
        ic.setScaleType(ImageView.ScaleType.CENTER);
        ic.setBackground(oval(SURF2));
        l.addView(ic, new LinearLayout.LayoutParams(dp(72), dp(72)));
        TextView t = text(title, 26, TXT);
        t.setTypeface(medium());
        t.setPadding(0, dp(18), 0, dp(6));
        l.addView(t);
        msg.setGravity(Gravity.CENTER);
        l.addView(msg);
        return l;
    }

    void showLock() {
        LinearLayout l = vbox();
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(24), dp(56), dp(24), dp(32));
        TextView msg = text(typeName(lockType()) + " eingeben", 15, SUB);
        l.addView(lockHeader(R.drawable.ic_lock, "Tresor", msg));
        View spacer = new View(this);
        l.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        View[] inputHolder = new View[1];
        Consumer<String> check = s -> {
            if (checking) return;
            long until = sp.getLong("lockUntil", 0);
            long now = System.currentTimeMillis();
            if (now < until) {
                msg.setText("Zu viele Fehlversuche – warte " + ((until - now) / 1000 + 1) + " s");
                msg.setTextColor(RED);
                shake(inputHolder[0]);
                return;
            }
            checking = true;
            exec.execute(() -> {
                boolean ok = checkSecret(s);
                ui.post(() -> {
                    checking = false;
                    if (!locked || !"lock".equals(screen)) return;
                    lockResult(ok, s, msg, inputHolder[0]);
                });
            });
        };
        String type = lockType();
        View input;
        if ("pin".equals(type)) input = pinPad(sp.getInt("plen", 0), check, true);
        else input = buildInput(type, check);
        inputHolder[0] = input;
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams("pin".equals(type) ? -1 : -2, -2);
        ilp.gravity = Gravity.CENTER_HORIZONTAL;
        ilp.topMargin = dp(28);
        l.addView(input, ilp);

        if (bioOn() && !"pin".equals(type)) {
            TextView bio = textBtn("Mit Biometrie entsperren", v -> startBio());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = dp(20);
            l.addView(bio, lp);
        }
        View spacer2 = new View(this);
        l.addView(spacer2, new LinearLayout.LayoutParams(1, 0, 1f));
        setScreen("lock", scroll(l), NONE);
    }

    void lockResult(boolean ok, String s, TextView msg, View input) {
        if (ok) {
            if ("pin".equals(lockType())) sp.edit().putInt("plen", s.length()).apply();
            unlock();
            return;
        }
        long now = System.currentTimeMillis();
        int fails = sp.getInt("fails", 0) + 1;
        SharedPreferences.Editor ed = sp.edit().putInt("fails", fails);
        if (fails >= 5) {
            long wait = 30000L * (fails - 4);
            ed.putLong("lockUntil", now + wait);
            msg.setText("Falsch – gesperrt für " + wait / 1000 + " s");
        } else {
            msg.setText("Falsch, bitte erneut versuchen");
        }
        ed.apply();
        msg.setTextColor(RED);
        shake(input);
        if (input != null) input.performHapticFeedback(HapticFeedbackConstants.REJECT);
    }

    /** Passwort- oder Muster-Eingabe. */
    View buildInput(String type, Consumer<String> done) {
        if ("pattern".equals(type)) {
            PatternView pv = new PatternView(this);
            pv.setListener(done::accept);
            return pv;
        }
        if ("pin".equals(type)) return pinPad(0, done, false);
        LinearLayout box = vbox();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        EditText et = field("Passwort");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        Runnable go = () -> {
            String s = et.getText().toString();
            et.setText("");
            if (!s.isEmpty()) done.accept(s);
        };
        et.setOnEditorActionListener((v, id, ev) -> { go.run(); return true; });
        box.addView(et, new LinearLayout.LayoutParams(dp(300), -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(300), dp(52));
        lp.topMargin = dp(16);
        box.addView(filledBtn("Weiter", v -> go.run()), lp);
        et.requestFocus();
        return box;
    }

    /** PIN-Tastatur. autoLen>0: prüft automatisch bei dieser Länge. */
    View pinPad(int autoLen, Consumer<String> done, boolean lockScreen) {
        // feste Maße, damit immer 3 Tasten nebeneinander passen
        LinearLayout box = vbox();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout dots = hbox();
        dots.setGravity(Gravity.CENTER);
        dots.setMinimumHeight(dp(28));
        StringBuilder sb = new StringBuilder();
        Runnable upd = () -> {
            dots.removeAllViews();
            int n = Math.max(autoLen > 0 ? autoLen : 4, sb.length());
            for (int i = 0; i < n; i++) {
                View d = new View(this);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                if (i < sb.length()) g.setColor(ACC);
                else g.setStroke(dp(1.5f), 0xFF5A606C);
                d.setBackground(g);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(13), dp(13));
                lp.setMargins(dp(7), 0, dp(7), 0);
                dots.addView(d, lp);
            }
        };
        upd.run();
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
        dlp.bottomMargin = dp(28);
        box.addView(dots, dlp);

        Runnable submit = () -> {
            if (checking) return;
            String s = sb.toString();
            sb.setLength(0);
            upd.run();
            if (!s.isEmpty()) done.accept(s);
        };
        PinPadView pad = new PinPadView(this);
        if (autoLen == 0) pad.setLeftIcon(R.drawable.ic_check, ACC);
        else if (lockScreen && bioOn()) pad.setLeftIcon(R.drawable.ic_fingerprint, TXT);
        else pad.setLeftIcon(0, 0);
        pad.setListener(k -> {
            switch (k) {
                case "L":
                    if (autoLen == 0) submit.run(); else startBio();
                    return;
                case "B":
                    if (sb.length() > 0) sb.setLength(sb.length() - 1);
                    upd.run();
                    return;
                case "BL":
                    sb.setLength(0);
                    upd.run();
                    return;
                default:
                    if (checking) return;
                    if (autoLen > 0 && sb.length() >= autoLen) return;
                    if (sb.length() < 16) sb.append(k);
                    upd.run();
                    if (autoLen > 0 && sb.length() == autoLen) pad.postDelayed(submit, 60);
            }
        });
        box.addView(pad, new LinearLayout.LayoutParams(-1, -2));
        return box;
    }

    View roundIcon(int res, int tint, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(tint);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        iv.setOnClickListener(l);
        return iv;
    }

    void showSetup(boolean change) {
        LinearLayout l = vbox();
        if (change) l.addView(header(iconBtn(R.drawable.ic_back, "Zurück", v -> showSettings(BACK)), "Sperrmethode", null));
        LinearLayout body = vbox();
        body.setPadding(dp(24), dp(change ? 8 : 64), dp(24), dp(24));
        TextView msg = text("Womit soll der Tresor gesperrt werden?", 15, SUB);
        body.addView(lockHeader(R.drawable.ic_shield, change ? "Neue Sperre" : "Tresor einrichten", msg));
        LinearLayout c = card();
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(32);
        body.addView(c, clp);
        c.addView(row(R.drawable.ic_lock, "PIN", "Zahlencode, mindestens 4 Ziffern", null, v -> setupEnter("pin", change, null)));
        c.addView(row(R.drawable.ic_edit, "Passwort", "Buchstaben, Zahlen, Zeichen", null, v -> setupEnter("pass", change, null)));
        c.addView(row(R.drawable.ic_grid, "Muster", "Mindestens 4 Punkte verbinden", null, v -> setupEnter("pattern", change, null)));
        if (bioAvailable()) {
            TextView h = text("Fingerabdruck / Gesicht kannst du danach zusätzlich einschalten.", 13, SUB);
            h.setGravity(Gravity.CENTER);
            h.setPadding(dp(8), dp(18), dp(8), 0);
            body.addView(h);
        }
        l.addView(body);
        setScreen(change ? "setupChange" : "setup", scroll(l), FADE);
    }

    void setupEnter(String type, boolean change, String first) {
        LinearLayout l = vbox();
        l.addView(header(iconBtn(R.drawable.ic_back, "Zurück", v -> showSetup(change)), typeName(type) + " festlegen", null));
        LinearLayout body = vbox();
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(24), dp(16), dp(24), dp(24));
        TextView msg = text(first == null ? "Neue(s) " + typeName(type) + " eingeben" : "Zur Bestätigung wiederholen", 15, SUB);
        body.addView(lockHeader("pattern".equals(type) ? R.drawable.ic_grid : R.drawable.ic_lock,
                first == null ? typeName(type) : "Bestätigen", msg));
        View[] holder = new View[1];
        View input = buildInput(type, s -> {
            if (first == null) {
                String err = validate(type, s);
                if (err != null) { msg.setText(err); msg.setTextColor(RED); shake(holder[0]); return; }
                setupEnter(type, change, s);
            } else if (first.equals(s)) {
                saveSecret(type, s);
                hideKeyboard();
                afterSetup(change);
            } else {
                toast("Stimmt nicht überein – nochmal");
                setupEnter(type, change, null);
            }
        });
        holder[0] = input;
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams("pin".equals(type) ? -1 : -2, -2);
        ilp.topMargin = dp(32);
        ilp.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(input, ilp);
        l.addView(body);
        setScreen(change ? "setupChange" : "setup", scroll(l), FWD);
    }

    void afterSetup(boolean change) {
        locked = false;
        Runnable next = () -> { if (change) showSettings(BACK); else showAlbums(FADE); };
        if (bioAvailable() && !sp.getBoolean("bio", false)) {
            dlg(new AlertDialog.Builder(this, R.style.Dlg)
                    .setTitle("Biometrie")
                    .setMessage("Zusätzlich mit Fingerabdruck / Gesicht entsperren?")
                    .setPositiveButton("Ja", (d, w) -> { sp.edit().putBoolean("bio", true).apply(); next.run(); })
                    .setNegativeButton("Nein", (d, w) -> next.run())
                    .setCancelable(false));
        } else {
            toast("Gespeichert");
            next.run();
        }
    }

    // ======================================================================
    // Albenübersicht
    // ======================================================================

    int imgSort() { return sp.getInt("imgSort", 4); }
    int albumSort() { return sp.getInt("albumSort", 4); }
    int cols() { return sp.getInt("cols", 3); }

    void showAlbums(int dir) {
        lastScreen = "albums";
        sel.clear();
        FrameLayout frame = new FrameLayout(this);
        LinearLayout page = vbox();

        LinearLayout head = hbox();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(20), dp(10), dp(6), 0);
        head.setMinimumHeight(dp(64));
        List<Vault.Album> list = new ArrayList<>(vault.sortedAlbums(albumSort()));
        int total = 0;
        for (Vault.Album a : list) total += a.images.size();
        boolean choosing = pendingPicks != null;
        if (choosing) {
            head.setPadding(dp(4), dp(4), dp(6), 0);
            head.addView(iconBtn(R.drawable.ic_close, "Abbrechen", v -> { pendingPicks = null; showAlbums(BACK); }));
            TextView t = text("Album wählen", 20, TXT);
            t.setTypeface(medium());
            t.setPadding(dp(8), 0, 0, 0);
            head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            head.addView(iconBtn(R.drawable.ic_add, "Neues Album", v -> albumNameDialog(null)));
        } else if (arrange) {
            head.setPadding(dp(4), dp(4), dp(6), 0);
            head.addView(iconBtn(R.drawable.ic_close, "Fertig", v -> { arrange = false; showAlbums(NONE); }));
            TextView t = text("Alben anordnen", 20, TXT);
            t.setTypeface(medium());
            t.setPadding(dp(8), 0, 0, 0);
            head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            head.addView(pillBtn("Fertig", v -> { arrange = false; showAlbums(NONE); }));
        } else {
            TextView t = text("Tresor", 32, TXT);
            t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            head.addView(iconBtn(R.drawable.ic_add, "Neues Album", v -> albumNameDialog(null)));
            head.addView(iconBtn(R.drawable.ic_sort, "Sortieren", v -> albumSortSheet(list)));
            head.addView(iconBtn(R.drawable.ic_settings, "Einstellungen", v -> showSettings(FWD)));
            head.addView(iconBtn(tempOpen() ? R.drawable.ic_lock_open : R.drawable.ic_lock, "Sperren", v -> lockSheet()));
        }
        page.addView(head);
        TextView subl = text(choosing ? pendingPicks.size() + (pendingPicks.size() == 1 ? " Element" : " Elemente")
                + " hinzufügen – tippe auf ein Album oder oben auf ＋"
                : arrange ? "Album gedrückt halten und an die neue Stelle ziehen"
                : list.size() + (list.size() == 1 ? " Album" : " Alben") + " · " + total + (total == 1 ? " Bild" : " Bilder"), 14, SUB);
        subl.setPadding(dp(20), dp(2), dp(20), dp(10));
        page.addView(subl);

        if (list.isEmpty()) {
            page.addView(emptyState(R.drawable.ic_photos, "Noch keine Alben", "Tippe auf „Hinzufügen“ oder oben auf ＋ für ein neues Album."),
                    new LinearLayout.LayoutParams(-1, 0, 1f));
        } else {
            RecyclerView rv = new RecyclerView(this);
            rv.setLayoutManager(new GridLayoutManager(this, 2));
            rv.setPadding(dp(14), 0, dp(14), dp(110));
            rv.setClipToPadding(false);
            rv.setItemAnimator(arrange ? smoothAnimator() : null);
            Ad<Vault.Album> ad = new Ad<Vault.Album>(list) {
                View create(ViewGroup p) {
                    LinearLayout cell = vbox();
                    cell.setPadding(dp(6), dp(4), dp(6), dp(14));
                    cell.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                    FrameLayout coverBox = new FrameLayout(MainActivity.this);
                    SquareImageView iv = new SquareImageView(MainActivity.this);
                    iv.setBackground(rounded(SURF, 22));
                    iv.setClipToOutline(true);
                    coverBox.addView(iv, new FrameLayout.LayoutParams(-1, -2));
                    ImageView drag = new ImageView(MainActivity.this);
                    drag.setImageResource(R.drawable.ic_drag);
                    drag.setColorFilter(Color.WHITE);
                    drag.setScaleType(ImageView.ScaleType.CENTER);
                    drag.setBackground(oval(0x88000000));
                    FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP | Gravity.END);
                    dl.setMargins(dp(8), dp(8), dp(8), dp(8));
                    coverBox.addView(drag, dl);
                    cell.addView(coverBox);
                    TextView n = text("", 16, TXT);
                    n.setTypeface(medium());
                    n.setSingleLine(true);
                    n.setEllipsize(TextUtils.TruncateAt.END);
                    n.setPadding(dp(4), dp(8), dp(4), 0);
                    cell.addView(n);
                    TextView c = text("", 13, SUB);
                    c.setPadding(dp(4), dp(1), dp(4), 0);
                    cell.addView(c);
                    return cell;
                }

                void bind(View v, Vault.Album a) {
                    LinearLayout cell = (LinearLayout) v;
                    FrameLayout coverBox = (FrameLayout) cell.getChildAt(0);
                    SquareImageView iv = (SquareImageView) coverBox.getChildAt(0);
                    coverBox.getChildAt(1).setVisibility(arrange ? View.VISIBLE : View.GONE);
                    ((TextView) cell.getChildAt(1)).setText(a.name);
                    ((TextView) cell.getChildAt(2)).setText(countText(a) + (Vault.norm(a.loc).isEmpty() ? "" : " · Speicherkarte"));
                    Vault.Img c = Vault.coverOf(a, Vault.sortOf(a, imgSort()));
                    if (c != null) loadThumb(iv, c);
                    else {
                        iv.setTag(null);
                        iv.setScaleType(ImageView.ScaleType.CENTER);
                        iv.setImageResource(R.drawable.ic_photos);
                        iv.setColorFilter(0xFF4A505C);
                    }
                    pressEffect(v);
                    if (arrange) {
                        v.setOnClickListener(null);
                        v.setOnLongClickListener(null);
                        v.setClickable(false);
                        v.setLongClickable(false);
                    } else {
                        v.setOnClickListener(x -> {
                            if (pendingPicks != null) {
                                List<G> pk = pendingPicks;
                                pendingPicks = null;
                                importPicks(a, pk);
                            } else showAlbum(a, FWD);
                        });
                        v.setOnLongClickListener(x -> {
                            if (pendingPicks != null) return false;
                            x.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            albumSheet(a);
                            return true;
                        });
                    }
                }
            };
            rv.setAdapter(ad);
            if (arrange) {
                dragHelper(list, ad, () -> {
                    vault.setAlbumOrder(new ArrayList<>(list));
                    sp.edit().putInt("albumSort", 4).apply();
                }).attachToRecyclerView(rv);
            }
            page.addView(rv, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
        frame.addView(page);
        curFab = null;
        if (!arrange && !choosing) {
            View fab = extFab(R.drawable.ic_add, "Hinzufügen", v -> { curAlbum = null; pickImages(); });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, dp(56), Gravity.BOTTOM | Gravity.END);
            lp.setMargins(dp(20), dp(20), dp(20), dp(20));
            frame.addView(fab, lp);
            curFab = fab;
        }
        setScreen("albums", frame, dir);
    }

    void albumSortSheet(List<Vault.Album> shown) {
        ArrayList<SItem> items = new ArrayList<>();
        int cur = albumSort();
        for (int i = 0; i < Vault.ALBUM_SORTS.length; i++) {
            final int k = i;
            SItem it = new SItem(0, Vault.ALBUM_SORTS[i], () -> {
                if (k == 4 && cur != 4) vault.setAlbumOrder(new ArrayList<>(shown));
                sp.edit().putInt("albumSort", k).apply();
                showAlbums(NONE);
            });
            it.checked = i == cur;
            items.add(it);
        }
        items.add(new SItem(R.drawable.ic_drag, "Alben anordnen …", () -> startArrangeAlbums(shown)));
        sheet("Alben sortieren", items);
    }

    void startArrangeAlbums(List<Vault.Album> shown) {
        if (albumSort() != 4) {
            vault.setAlbumOrder(new ArrayList<>(shown));
            sp.edit().putInt("albumSort", 4).apply();
        }
        arrange = true;
        showAlbums(NONE);
    }

    void albumSheet(Vault.Album a) {
        ArrayList<SItem> items = new ArrayList<>();
        items.add(new SItem(R.drawable.ic_edit, "Umbenennen", () -> albumNameDialog(a)));
        items.add(new SItem(R.drawable.ic_star, "Cover zurücksetzen (erstes Bild)", () -> {
            a.cover = null;
            vault.save();
            toast("Cover = erstes Bild");
            if ("album".equals(screen)) showAlbum(a, NONE); else showAlbums(NONE);
        }));
        if ("albums".equals(screen)) {
            items.add(new SItem(R.drawable.ic_drag, "Alben anordnen …",
                    () -> startArrangeAlbums(vault.sortedAlbums(albumSort()))));
        }
        SItem del = new SItem(R.drawable.ic_delete, "Album löschen", () ->
                confirm("Album löschen?", "„" + a.name + "“ mit " + a.images.size() + " Bildern wird endgültig gelöscht.",
                        "Löschen", () -> { vault.deleteAlbum(a); showAlbums(BACK); }));
        del.color = RED;
        items.add(del);
        sheet(a.name, items);
    }

    void albumNameDialog(Vault.Album a) {
        EditText et = field("Albumname");
        et.setSingleLine(true);
        if (a != null) { et.setText(a.name); et.setSelection(a.name.length()); }
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(24), dp(8), dp(24), 0);
        f.addView(et);
        AlertDialog d = dlg(new AlertDialog.Builder(this, R.style.Dlg)
                .setTitle(a == null ? "Neues Album" : "Album umbenennen")
                .setView(f)
                .setPositiveButton(a == null ? "Erstellen" : "Speichern", (dd, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) n = "Album";
                    if (a == null) {
                        Vault.Album na = newAlbum(n);
                        if (pendingPicks != null) {
                            List<G> pk = pendingPicks;
                            pendingPicks = null;
                            importPicks(na, pk);
                        } else showAlbum(na, FWD);
                    } else {
                        a.name = n;
                        a.modified = System.currentTimeMillis();
                        vault.save();
                        if ("album".equals(screen)) showAlbum(a, NONE); else showAlbums(NONE);
                    }
                })
                .setNegativeButton("Abbrechen", null));
        if (d.getWindow() != null) d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        et.requestFocus();
    }

    // ======================================================================
    // Album
    // ======================================================================

    void saveAlbumScroll(Vault.Album a) {
        if (curRv != null && curRv.getLayoutManager() != null) {
            savedScroll = curRv.getLayoutManager().onSaveInstanceState();
            savedScrollAlbum = a;
        }
    }

    void showAlbum(Vault.Album a, int dir) {
        // Scroll-Position behalten (gleiches Album neu aufgebaut oder zurück aus der Bildansicht)
        android.os.Parcelable keep = null;
        if ("album".equals(screen) && curAlbum == a && curRv != null && curRv.getLayoutManager() != null)
            keep = curRv.getLayoutManager().onSaveInstanceState();
        else if (savedScrollAlbum == a) keep = savedScroll;
        savedScroll = null;
        savedScrollAlbum = null;
        if (a == null || !vault.albums.contains(a)) { showAlbums(BACK); return; }
        lastScreen = "album";
        curAlbum = a;
        int mode = Vault.sortOf(a, imgSort());
        curImgs = new ArrayList<>(Vault.sorted(a, mode));
        ArrayList<Vault.Img> imgs = curImgs;

        FrameLayout frame = new FrameLayout(this);
        LinearLayout page = vbox();
        headBox = new FrameLayout(this);
        page.addView(headBox);

        curRv = null;
        if (imgs.isEmpty()) {
            page.addView(emptyState(R.drawable.ic_photos, "Album ist leer",
                    "Tippe auf „Hinzufügen“, um Bilder aus der Galerie in den Tresor zu holen."),
                    new LinearLayout.LayoutParams(-1, 0, 1f));
        } else {
            int n = cols();
            int gap = n >= 5 ? dp(1.5f) : dp(2.5f);
            RecyclerView rv = new RecyclerView(this);
            rv.setLayoutManager(new GridLayoutManager(this, n));
            rv.setPadding(gap, 0, gap, dp(110));
            rv.setClipToPadding(false);
            rv.setItemAnimator(arrange ? smoothAnimator() : null);
            float radius = !sp.getBoolean("roundThumbs", true) ? 0 : n <= 3 ? 6 : 3;
            Ad<Vault.Img> ad = new Ad<Vault.Img>(imgs) {
                View create(ViewGroup p) {
                    FrameLayout cell = new FrameLayout(MainActivity.this);
                    cell.setPadding(gap, gap, gap, gap);
                    cell.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                    SquareImageView iv = new SquareImageView(MainActivity.this);
                    iv.setBackground(rounded(SURF, radius));
                    iv.setClipToOutline(true);
                    cell.addView(iv, new FrameLayout.LayoutParams(-1, -2));
                    ImageView star = new ImageView(MainActivity.this);
                    star.setImageResource(R.drawable.ic_star);
                    star.setColorFilter(Color.WHITE);
                    star.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                    star.setPadding(dp(3), dp(3), dp(3), dp(3));
                    star.setBackground(oval(0x77000000));
                    FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.BOTTOM | Gravity.START);
                    sl.setMargins(dp(6), dp(6), dp(6), dp(6));
                    cell.addView(star, sl);
                    ImageView check = new ImageView(MainActivity.this);
                    check.setImageResource(R.drawable.ic_check);
                    check.setColorFilter(ON_ACC);
                    check.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                    check.setPadding(dp(3), dp(3), dp(3), dp(3));
                    GradientDrawable cg = new GradientDrawable();
                    cg.setShape(GradientDrawable.OVAL);
                    cg.setColor(ACC);
                    cg.setStroke(dp(2), BG);
                    check.setBackground(cg);
                    FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
                    cl.setMargins(dp(6), dp(6), dp(6), dp(6));
                    cell.addView(check, cl);
                    View ring = new View(MainActivity.this);
                    cell.addView(ring, new FrameLayout.LayoutParams(-1, -1));
                    FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
                    bl.setMargins(dp(5), dp(5), dp(5), dp(5));
                    cell.addView(durBadge(), bl);
                    return cell;
                }

                void bind(View v, Vault.Img img) {
                    FrameLayout cell = (FrameLayout) v;
                    SquareImageView iv = (SquareImageView) cell.getChildAt(0);
                    boolean on = sel.contains(img.id);
                    cell.getChildAt(1).setVisibility(img.id.equals(a.cover) && sel.isEmpty() ? View.VISIBLE : View.GONE);
                    cell.getChildAt(2).setVisibility(on ? View.VISIBLE : View.GONE);
                    float s = on ? 0.84f : 1f;
                    iv.setScaleX(s);
                    iv.setScaleY(s);
                    TextView badge = (TextView) cell.getChildAt(4);
                    badge.setVisibility(img.video ? View.VISIBLE : View.GONE);
                    if (img.video) badge.setText(fmtDur(img.dur));
                    loadThumb(iv, img);
                    if (arrange) {
                        v.setOnClickListener(null);
                        v.setOnLongClickListener(null);
                        v.setClickable(false);
                        v.setLongClickable(false);
                    } else {
                        v.setOnClickListener(x -> {
                            if (!sel.isEmpty()) toggleSel(img);
                            else {
                                saveAlbumScroll(a);
                                showViewer(a, curImgs, curImgs.indexOf(img));
                            }
                        });
                        v.setOnLongClickListener(x -> {
                            x.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            toggleSel(img);
                            return true;
                        });
                    }
                }
            };
            rv.setAdapter(ad);
            if (keep != null && rv.getLayoutManager() != null) rv.getLayoutManager().onRestoreInstanceState(keep);
            if (arrange) {
                dragHelper(imgs, ad, () -> vault.setImageOrder(a, new ArrayList<>(imgs))).attachToRecyclerView(rv);
            }
            page.addView(rv, new LinearLayout.LayoutParams(-1, 0, 1f));
            curRv = rv;
        }
        frame.addView(page);

        View fab = extFab(R.drawable.ic_add, "Hinzufügen", v -> pickImages());
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, dp(56), Gravity.BOTTOM | Gravity.END);
        lp.setMargins(dp(20), dp(20), dp(20), dp(20));
        frame.addView(fab, lp);
        curFab = fab;
        buildAlbumHeader();
        setScreen("album", frame, dir);
    }

    void buildAlbumHeader() {
        Vault.Album a = curAlbum;
        headBox.removeAllViews();
        LinearLayout box = vbox();
        int mode = Vault.sortOf(a, imgSort());
        if (arrange) {
            box.addView(header(iconBtn(R.drawable.ic_close, "Fertig", v -> { arrange = false; showAlbum(a, NONE); }),
                    "Anordnen", pillBtn("Fertig", v -> { arrange = false; showAlbum(a, NONE); })));
            box.addView(subline("Bild gedrückt halten und an die neue Stelle ziehen"));
        } else if (!sel.isEmpty()) {
            box.addView(header(iconBtn(R.drawable.ic_close, "Auswahl beenden", v -> { sel.clear(); refreshAlbumState(); }),
                    sel.size() + " ausgewählt",
                    iconBtn(R.drawable.ic_selectall, "Alle auswählen", v -> {
                        for (Vault.Img i : curImgs) sel.add(i.id);
                        refreshAlbumState();
                    }),
                    iconBtn(R.drawable.ic_move, "Verschieben", v -> moveImages(a, selected(a), () -> { sel.clear(); showAlbum(a, NONE); })),
                    iconBtn(R.drawable.ic_more, "Mehr", v -> selectionSheet(a))));
            box.addView(subline(" "));
        } else {
            box.addView(header(iconBtn(R.drawable.ic_back, "Zurück", v -> showAlbums(BACK)), a.name,
                    iconBtn(R.drawable.ic_sort, "Sortieren", v -> imgSortSheet(a)),
                    iconBtn(R.drawable.ic_more, "Mehr", v -> albumMoreSheet(a))));
            int n = a.images.size();
            box.addView(subline((n == 0 ? "Leer" : countText(a)) + " · " + Vault.IMG_SORTS[mode]));
        }
        headBox.addView(box);
        if (curFab != null) curFab.setVisibility(sel.isEmpty() && !arrange ? View.VISIBLE : View.GONE);
    }

    static String countText(Vault.Album a) {
        int v = 0;
        for (Vault.Img i : a.images) if (i.video) v++;
        int b = a.images.size() - v;
        StringBuilder sb = new StringBuilder();
        if (b > 0 || v == 0) sb.append(b).append(b == 1 ? " Bild" : " Bilder");
        if (v > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(v).append(v == 1 ? " Video" : " Videos");
        }
        return sb.toString();
    }

    static String fmtDur(long ms) {
        long sec = Math.max(0, ms / 1000);
        if (sec >= 3600) return String.format(java.util.Locale.GERMANY, "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60);
        return String.format(java.util.Locale.GERMANY, "%d:%02d", sec / 60, sec % 60);
    }

    TextView durBadge() {
        TextView t = text("", 11, Color.WHITE);
        t.setTypeface(medium());
        Drawable ic = getDrawable(R.drawable.ic_play);
        if (ic != null) {
            ic = ic.mutate();
            ic.setTint(Color.WHITE);
            ic.setBounds(0, 0, dp(12), dp(12));
            t.setCompoundDrawables(ic, null, null, null);
            t.setCompoundDrawablePadding(dp(2));
        }
        t.setPadding(dp(5), dp(2), dp(7), dp(2));
        t.setBackground(rounded(0x99000000, 10));
        return t;
    }

    TextView subline(String s) {
        TextView t = text(s, 13, SUB);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(20), 0, dp(20), dp(10));
        return t;
    }

    void toggleSel(Vault.Img img) {
        if (!sel.remove(img.id)) sel.add(img.id);
        refreshAlbumState();
    }

    void refreshAlbumState() {
        if (!"album".equals(screen)) return;
        buildAlbumHeader();
        if (curRv != null && curRv.getAdapter() != null) {
            // Auswahl animiert ein-/ausblenden
            for (int i = 0; i < curRv.getChildCount(); i++) {
                View c = curRv.getChildAt(i);
                int pos = curRv.getChildAdapterPosition(c);
                if (pos < 0 || pos >= curImgs.size()) continue;
                Vault.Img img = curImgs.get(pos);
                boolean on = sel.contains(img.id);
                FrameLayout cell = (FrameLayout) c;
                float s = on ? 0.84f : 1f;
                cell.getChildAt(0).animate().scaleX(s).scaleY(s).setDuration(140).start();
                cell.getChildAt(1).setVisibility(img.id.equals(curAlbum.cover) && sel.isEmpty() ? View.VISIBLE : View.GONE);
                cell.getChildAt(2).setVisibility(on ? View.VISIBLE : View.GONE);
            }
            curRv.post(() -> {
                RecyclerView.Adapter<?> ad = curRv.getAdapter();
                if (ad != null) ad.notifyItemRangeChanged(0, ad.getItemCount());
            });
        }
    }

    List<Vault.Img> selected(Vault.Album a) {
        ArrayList<Vault.Img> l = new ArrayList<>();
        for (Vault.Img i : curImgs) if (sel.contains(i.id)) l.add(i);
        return l;
    }

    void imgSortSheet(Vault.Album a) {
        int cur = Vault.sortOf(a, imgSort());
        ArrayList<SItem> items = new ArrayList<>();
        for (int i = 0; i < Vault.IMG_SORTS.length; i++) {
            final int k = i;
            SItem it = new SItem(0, Vault.IMG_SORTS[i], () -> {
                if (k == 4 && cur != 4) vault.setImageOrder(a, new ArrayList<>(curImgs));
                else { a.sort = k; vault.save(); }
                showAlbum(a, NONE);
            });
            it.checked = i == cur;
            items.add(it);
        }
        items.add(new SItem(R.drawable.ic_drag, "Bilder anordnen …", () -> startArrange(a)));
        sheet("Sortieren", items);
    }

    void startArrange(Vault.Album a) {
        if (Vault.sortOf(a, imgSort()) != 4) {
            vault.setImageOrder(a, new ArrayList<>(curImgs));
            toast("Eigene Reihenfolge aktiviert – neue Bilder kommen oben dazu");
        }
        sel.clear();
        arrange = true;
        showAlbum(a, NONE);
    }

    void albumMoreSheet(Vault.Album a) {
        ArrayList<SItem> items = new ArrayList<>();
        if (!a.images.isEmpty()) {
            items.add(new SItem(R.drawable.ic_drag, "Bilder anordnen", () -> startArrange(a)));
            items.add(new SItem(R.drawable.ic_selectall, "Bilder auswählen", () -> {
                sel.add(curImgs.get(0).id);
                refreshAlbumState();
            }));
        }
        items.add(new SItem(R.drawable.ic_grid, "Vorschaugröße", () -> {
            ArrayList<SItem> s = new ArrayList<>();
            for (int i = 0; i < SIZE_NAMES.length; i++) {
                final int k = i;
                SItem it = new SItem(0, SIZE_NAMES[i], () -> { sp.edit().putInt("cols", k + 2).apply(); showAlbum(a, NONE); });
                it.checked = cols() - 2 == i;
                s.add(it);
            }
            sheet("Vorschaugröße", s);
        }));
        items.add(new SItem(R.drawable.ic_edit, "Umbenennen", () -> albumNameDialog(a)));
        items.add(new SItem(R.drawable.ic_sd, "Speicherort: " + volLabel(a.loc), () -> albumLocSheet(a, () -> showAlbum(a, NONE))));
        items.add(new SItem(R.drawable.ic_star, "Cover zurücksetzen (erstes Bild)", () -> {
            a.cover = null;
            vault.save();
            toast("Cover = erstes Bild");
            showAlbum(a, NONE);
        }));
        SItem del = new SItem(R.drawable.ic_delete, "Album löschen", () ->
                confirm("Album löschen?", "„" + a.name + "“ mit " + a.images.size() + " Bildern wird endgültig gelöscht.",
                        "Löschen", () -> { vault.deleteAlbum(a); showAlbums(BACK); }));
        del.color = RED;
        items.add(del);
        sheet(a.name, items);
    }

    static final String[] SIZE_NAMES = {"Sehr groß (2 Spalten)", "Groß (3 Spalten)", "Mittel (4 Spalten)",
            "Klein (5 Spalten)", "Sehr klein (6 Spalten)"};

    void selectionSheet(Vault.Album a) {
        List<Vault.Img> s = selected(a);
        ArrayList<SItem> items = new ArrayList<>();
        if (s.size() == 1) items.add(new SItem(R.drawable.ic_star, "Als Album-Cover setzen", () -> {
            setCover(a, s.get(0));
            sel.clear();
            refreshAlbumState();
        }));
        Runnable done = () -> { sel.clear(); showAlbum(a, NONE); };
        items.add(new SItem(R.drawable.ic_copy, "In anderes Album kopieren", () -> copyImages(a, s, done)));
        items.add(new SItem(R.drawable.ic_copy, "In die Galerie kopieren (bleibt im Tresor)", () -> restoreImages(a, s, false, done)));
        items.add(new SItem(R.drawable.ic_restore, "In die Galerie verschieben (aus Tresor entfernen)", () -> restoreImages(a, s, true, done)));
        SItem del = new SItem(R.drawable.ic_delete, "Löschen", () -> deleteImages(a, s, () -> { sel.clear(); showAlbum(a, NONE); }));
        del.color = RED;
        items.add(del);
        sheet(s.size() + " ausgewählt", items);
    }

    void setCover(Vault.Album a, Vault.Img i) {
        a.cover = i.id;
        vault.save();
        toast("Als Album-Cover gesetzt");
    }

    void deleteImages(Vault.Album a, List<Vault.Img> imgs, Runnable after) {
        if (imgs.isEmpty()) return;
        confirm(imgs.size() == 1 ? "Bild löschen?" : imgs.size() + " Bilder löschen?",
                "Das kann nicht rückgängig gemacht werden.", "Löschen", () -> {
                    vault.removeImages(a, imgs);
                    after.run();
                });
    }

    void moveImages(Vault.Album from, List<Vault.Img> imgs, Runnable after) { albumTarget(from, imgs, false, after); }

    void copyImages(Vault.Album from, List<Vault.Img> imgs, Runnable after) { albumTarget(from, imgs, true, after); }

    void albumTarget(Vault.Album from, List<Vault.Img> imgs, boolean copy, Runnable after) {
        if (imgs.isEmpty()) return;
        Consumer<Vault.Album> go = to -> {
            if (!copy) {
                vault.moveImages(from, to, imgs);
                toast("Verschoben nach „" + to.name + "“");
                relocate(imgs, to.loc, after);
                return;
            }
            Prog pd = imgs.size() > 3 ? progress("Kopieren", imgs.size()) : null;
            ArrayList<Vault.Img> src = new ArrayList<>(imgs);
            String tl = targetLoc(to);
            importExec.execute(() -> {
                ArrayList<Vault.Img> out = new ArrayList<>();
                int k = 0;
                for (Vault.Img i : src) {
                    k++;
                    try { out.add(vault.duplicate(i, tl)); } catch (Exception ignored) { }
                    final int kk = k;
                    if (pd != null) ui.post(() -> pd.set(kk));
                }
                ui.post(() -> {
                    if (pd != null) pd.dismiss();
                    vault.addImages(to, out);
                    toast(out.size() + (out.size() == 1 ? " Bild" : " Bilder") + " kopiert nach „" + to.name + "“");
                    if (!locked) after.run();
                });
            });
        };
        ArrayList<SItem> items = new ArrayList<>();
        for (Vault.Album x : vault.sortedAlbums(albumSort())) {
            if (x == from) continue;
            items.add(new SItem(R.drawable.ic_photos, x.name, () -> go.accept(x)));
        }
        items.add(new SItem(R.drawable.ic_add, "Neues Album …", () -> {
            EditText et = field("Albumname");
            et.setSingleLine(true);
            FrameLayout f = new FrameLayout(this);
            f.setPadding(dp(24), dp(8), dp(24), 0);
            f.addView(et);
            dlg(new AlertDialog.Builder(this, R.style.Dlg)
                    .setTitle("Neues Album")
                    .setView(f)
                    .setPositiveButton("Erstellen", (d2, w2) -> {
                        String n = et.getText().toString().trim();
                        go.accept(newAlbum(n.isEmpty() ? "Album" : n));
                    })
                    .setNegativeButton("Abbrechen", null));
            et.requestFocus();
        }));
        sheet(copy ? "Kopieren nach" : "Verschieben nach", items);
    }

    /** Bilder wieder in die normale Galerie (Bilder/Tresor) legen und aus dem Tresor entfernen. */
    void restoreImages(Vault.Album a, List<Vault.Img> imgs, boolean remove, Runnable after) {
        if (imgs.isEmpty()) return;
        confirm(remove ? "In die Galerie verschieben?" : "In die Galerie kopieren?",
                (imgs.size() == 1 ? "Das Bild wird" : imgs.size() + " Bilder werden")
                + " im Ordner Tresor (Bilder bzw. Filme) gespeichert" + (remove ? " und aus dem Tresor entfernt." : ". Im Tresor bleibt es erhalten."),
                remove ? "Verschieben" : "Kopieren", () -> {
            Prog pd = progress(remove ? "In Galerie verschieben" : "In Galerie kopieren", imgs.size());
            importExec.execute(() -> {
                ArrayList<Vault.Img> ok = new ArrayList<>();
                ContentResolver cr = getContentResolver();
                int k = 0;
                for (Vault.Img i : imgs) {
                    k++;
                    try {
                        ContentValues cv = new ContentValues();
                        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, i.name);
                        cv.put(MediaStore.MediaColumns.MIME_TYPE, i.mime);
                        cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                                (i.video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES) + "/Tresor");
                        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
                        if (i.taken > 0) cv.put(MediaStore.MediaColumns.DATE_TAKEN, i.taken);
                        Uri u = cr.insert(i.video
                                ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                                : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
                        if (u != null) {
                            try (OutputStream os = cr.openOutputStream(u)) {
                                if (os == null) throw new Exception("no stream");
                                if (i.video) {
                                    try (InputStream vin = vault.openVideoStream(i)) { Vault.copyStream(vin, os); }
                                } else {
                                    os.write(vault.readImage(i));
                                }
                            }
                            ContentValues cv2 = new ContentValues();
                            cv2.put(MediaStore.MediaColumns.IS_PENDING, 0);
                            cr.update(u, cv2, null, null);
                            ok.add(i);
                        }
                    } catch (Exception e) {
                        // überspringen
                    }
                    final int kk = k;
                    ui.post(() -> pd.set(kk));
                }
                ui.post(() -> {
                    pd.dismiss();
                    if (remove) vault.removeImages(a, ok);
                    toast(ok.size() + (remove ? " in die Galerie verschoben" : " in die Galerie kopiert")
                            + (ok.size() < imgs.size() ? " (" + (imgs.size() - ok.size()) + " Fehler)" : ""));
                    if (!locked) after.run();
                });
            });
        });
    }

    // ======================================================================
    // Bildansicht (Wischen mit ViewPager2)
    // ======================================================================

    // ---------- Bildansicht: Zustand ----------
    String lastViewImg;
    Runnable viewerPause;
    Runnable viewerBack;
    android.os.Parcelable savedScroll;
    Vault.Album savedScrollAlbum;
    String resumePosId;
    long resumePos;

    static final float[][] ZOOM_LV = {{2f, 5f}, {2.5f, 6f}, {3f, 8f}, {3f, 12f}};
    static final String[] ZOOM_NAMES = {"2× und 5×", "2,5× und 6×", "3× und 8×", "3× und 12× (sehr stark)"};

    void applyZoomSetting() {
        float[] z = ZOOM_LV[Math.min(sp.getInt("zoomLvl", 1), ZOOM_LV.length - 1)];
        ZoomImageView.level1 = z[0];
        ZoomImageView.level2 = z[1];
    }

    /** Video-Wiedergabe direkt in der Bildansicht */
    class VP {
        MediaPlayer mp;
        Vault.VideoSource src;
        Surface surf;
        Vault.Img img;
        FrameLayout page;
        boolean prepared, released;
    }

    void showViewer(Vault.Album a, List<Vault.Img> list0, int index) {
        if (index < 0) return;
        applyZoomSetting();
        lastScreen = "viewer";
        curAlbum = a;
        ArrayList<Vault.Img> list = new ArrayList<>(list0);
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        boolean[] barsOn = {true};
        VP[] vp = {null};
        boolean[] dragging = {false};

        // --- Leisten (dezent, mit Verlauf) ---
        LinearLayout top = hbox();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x8C000000, 0x00000000}));
        top.setPadding(dp(4), insT + dp(2), dp(8), dp(28));
        TextView counter = text("", 15, 0xE6FFFFFF);
        LinearLayout bottomWrap = vbox();
        bottomWrap.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xA6000000, 0x00000000}));
        bottomWrap.setPadding(dp(8), dp(28), dp(8), insB + dp(10));
        LinearLayout bottom = hbox();
        bottom.setGravity(Gravity.CENTER);

        // --- Video-Leiste: Play/Pause, Zeit, großer Fortschrittsbalken ---
        LinearLayout vbar = hbox();
        vbar.setGravity(Gravity.CENTER_VERTICAL);
        vbar.setPadding(dp(4), 0, dp(8), dp(6));
        ImageView vPlay = new ImageView(this);
        vPlay.setImageResource(R.drawable.ic_play);
        vPlay.setColorFilter(Color.WHITE);
        vPlay.setScaleType(ImageView.ScaleType.CENTER);
        vPlay.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        vbar.addView(vPlay, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView vCur = text("0:00", 13, Color.WHITE);
        vCur.setMinWidth(dp(44));
        vCur.setGravity(Gravity.END);
        vbar.addView(vCur);
        SeekBar seek = new SeekBar(this);
        seek.setProgressTintList(ColorStateList.valueOf(ACC));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        seek.setMinHeight(dp(5));
        seek.setMaxHeight(dp(5));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(ACC);
        thumb.setStroke(dp(2), Color.WHITE);
        thumb.setSize(dp(20), dp(20));
        seek.setThumb(thumb);
        seek.setPadding(dp(16), 0, dp(16), 0);
        seek.setSplitTrack(false);
        vbar.addView(seek, new LinearLayout.LayoutParams(0, dp(48), 1f));
        TextView vTot = text("0:00", 13, Color.WHITE);
        vTot.setMinWidth(dp(44));
        vbar.addView(vTot);
        ImageView vMute = new ImageView(this);
        vMute.setColorFilter(Color.WHITE);
        vMute.setScaleType(ImageView.ScaleType.CENTER);
        vMute.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        vbar.addView(vMute, new LinearLayout.LayoutParams(dp(44), dp(48)));
        bottomWrap.addView(vbar, new LinearLayout.LayoutParams(-1, -2));
        bottomWrap.addView(bottom, new LinearLayout.LayoutParams(-1, -2));

        ViewPager2 pager = new ViewPager2(this);
        boolean[] muted = {sp.getBoolean("vMute", false)};

        Runnable[] hideLater = new Runnable[1];
        Runnable toggleBars = () -> {
            barsOn[0] = !barsOn[0];
            for (View v : new View[]{top, bottomWrap}) {
                v.animate().cancel();
                if (barsOn[0]) {
                    v.setVisibility(View.VISIBLE);
                    v.animate().alpha(1f).setDuration(180).start();
                } else {
                    v.animate().alpha(0f).setDuration(180).withEndAction(() -> { if (!barsOn[0]) v.setVisibility(View.INVISIBLE); }).start();
                }
            }
            systemBars(barsOn[0]);
            if (barsOn[0]) hideLater[0].run();
        };
        Runnable autoHide = () -> {
            VP p = vp[0];
            if (barsOn[0] && !dragging[0] && p != null && p.prepared && !p.released && p.mp.isPlaying())
                toggleBars.run();
        };
        hideLater[0] = () -> {
            ui.removeCallbacks(autoHide);
            if (sp.getBoolean("barsAuto", true)) ui.postDelayed(autoHide, 3000);
        };

        Runnable updMute = () -> vMute.setImageResource(muted[0] ? R.drawable.ic_volume_off : R.drawable.ic_volume);
        updMute.run();

        Runnable updVideoBar = () -> {
            if (list.isEmpty()) return;
            Vault.Img img = list.get(Math.min(pager.getCurrentItem(), list.size() - 1));
            vbar.setVisibility(img.video ? View.VISIBLE : View.GONE);
            if (!img.video) return;
            VP p = vp[0];
            boolean mine = p != null && p.img == img && !p.released;
            boolean playing = mine && p.prepared && p.mp.isPlaying();
            vPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            long dur = mine && p.prepared ? p.mp.getDuration() : img.dur;
            seek.setMax((int) Math.max(1, dur));
            vTot.setText(fmtDur(dur));
            if (!dragging[0]) {
                int pos = mine && p.prepared ? p.mp.getCurrentPosition() : 0;
                seek.setProgress(pos);
                vCur.setText(fmtDur(pos));
            }
        };

        Runnable stopVideo = () -> {
            VP p = vp[0];
            if (p == null) return;
            vp[0] = null;
            p.released = true;
            try { p.mp.release(); } catch (Exception ignored) { }
            if (p.surf != null) p.surf.release();
            try { p.src.close(); } catch (Exception ignored) { }
            p.page.getChildAt(1).setVisibility(View.GONE);
            p.page.getChildAt(0).setVisibility(View.VISIBLE);
            p.page.getChildAt(2).setVisibility(View.VISIBLE);
            updVideoBar.run();
        };

        java.util.function.BiConsumer<FrameLayout, Long>[] startVideo = new java.util.function.BiConsumer[1];
        startVideo[0] = (page, seekTo) -> {
            Object tag = page.getTag();
            if (!(tag instanceof Vault.Img)) return;
            Vault.Img img = (Vault.Img) tag;
            stopVideo.run();
            VP p = new VP();
            p.img = img;
            p.page = page;
            try {
                p.src = vault.openVideo(img);
            } catch (Exception e) {
                toast("Video konnte nicht geöffnet werden (Speicherkarte?)");
                return;
            }
            View poster = page.getChildAt(0);
            TextureView tv = (TextureView) page.getChildAt(1);
            page.getChildAt(2).setVisibility(View.GONE);
            tv.setVisibility(View.VISIBLE);
            Runnable fit = () -> {
                int w = img.vw, h = img.vh;
                if ((w <= 0 || h <= 0) && p.prepared && !p.released) { w = p.mp.getVideoWidth(); h = p.mp.getVideoHeight(); }
                int fw = page.getWidth(), fh = page.getHeight();
                if (w <= 0 || h <= 0 || fw == 0 || fh == 0) return;
                float sc = Math.min(fw / (float) w, fh / (float) h);
                tv.setLayoutParams(new FrameLayout.LayoutParams(Math.round(w * sc), Math.round(h * sc), Gravity.CENTER));
            };
            fit.run();
            p.mp = new MediaPlayer();
            p.mp.setLooping(sp.getBoolean("vLoop", false));
            if (muted[0]) p.mp.setVolume(0f, 0f);
            try {
                p.mp.setDataSource(p.src);
            } catch (Exception e) {
                toast("Video kann nicht abgespielt werden");
                return;
            }
            vp[0] = p;
            p.mp.setOnPreparedListener(x -> {
                if (p.released) return;
                p.prepared = true;
                fit.run();
                if (seekTo != null && seekTo > 0) x.seekTo(seekTo, MediaPlayer.SEEK_CLOSEST);
                x.start();
                updVideoBar.run();
                hideLater[0].run();
            });
            p.mp.setOnVideoSizeChangedListener((x, w, h) -> fit.run());
            p.mp.setOnCompletionListener(x -> {
                if (p.released) return;
                updVideoBar.run();
                int cur = pager.getCurrentItem();
                if (sp.getBoolean("vNext", false) && cur < list.size() - 1) {
                    pager.setCurrentItem(cur + 1, true);
                } else if (!barsOn[0]) {
                    toggleBars.run();
                }
            });
            p.mp.setOnErrorListener((x, what, extra) -> {
                toast("Video kann nicht abgespielt werden");
                if (vp[0] == p) stopVideo.run();
                return true;
            });
            boolean[] firstFrame = {true};
            TextureView.SurfaceTextureListener stl = new TextureView.SurfaceTextureListener() {
                void attach(SurfaceTexture st) {
                    if (p.released || p.surf != null) return;
                    p.surf = new Surface(st);
                    p.mp.setSurface(p.surf);
                    try { p.mp.prepareAsync(); } catch (Exception e) { toast("Video kann nicht abgespielt werden"); }
                }

                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { attach(st); }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {
                    if (firstFrame[0] && !p.released) {
                        firstFrame[0] = false;
                        poster.setVisibility(View.INVISIBLE);
                    }
                }
            };
            tv.setSurfaceTextureListener(stl);
            if (tv.isAvailable() && tv.getSurfaceTexture() != null) stl.onSurfaceTextureAvailable(tv.getSurfaceTexture(), tv.getWidth(), tv.getHeight());
        };

        Ad<Vault.Img> pad = new Ad<Vault.Img>(list) {
            View create(ViewGroup p) {
                FrameLayout pg = new FrameLayout(MainActivity.this);
                pg.setLayoutParams(new RecyclerView.LayoutParams(-1, -1));
                ZoomImageView z = new ZoomImageView(MainActivity.this);
                pg.addView(z, new FrameLayout.LayoutParams(-1, -1));
                TextureView tv = new TextureView(MainActivity.this);
                tv.setVisibility(View.GONE);
                pg.addView(tv, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
                ImageView play = new ImageView(MainActivity.this);
                play.setImageResource(R.drawable.ic_play);
                play.setColorFilter(Color.WHITE);
                play.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                play.setPadding(dp(20), dp(20), dp(16), dp(20));
                play.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44FFFFFF), oval(0x88000000), null));
                play.setElevation(dp(4));
                pg.addView(play, new FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER));
                pg.setOnClickListener(x -> toggleBars.run());
                return pg;
            }

            void bind(View v, Vault.Img img) {
                FrameLayout pg = (FrameLayout) v;
                pg.setTag(img);
                ZoomImageView z = (ZoomImageView) pg.getChildAt(0);
                z.setVisibility(View.VISIBLE);
                pg.getChildAt(1).setVisibility(View.GONE);
                z.setListener(new ZoomImageView.Listener() {
                    @Override
                    public void onTap() { toggleBars.run(); }

                    @Override
                    public void onDeepZoom() { if (!img.video) loadSharp(z, img); }
                });
                loadFull(z, img);
                View play = pg.getChildAt(2);
                play.setVisibility(img.video ? View.VISIBLE : View.GONE);
                play.setOnClickListener(x -> startVideo[0].accept(pg, 0L));
            }
        };
        pager.setAdapter(pad);
        pager.setOffscreenPageLimit(1);
        CompositePageTransformer tr = new CompositePageTransformer();
        tr.addTransformer(new MarginPageTransformer(dp(18)));
        tr.addTransformer((page, pos) -> {
            float ap = Math.min(1f, Math.abs(pos));
            float s = 1f - 0.08f * ap;
            page.setScaleX(s);
            page.setScaleY(s);
            page.setAlpha(1f - 0.35f * ap);
        });
        pager.setPageTransformer(tr);
        pager.setCurrentItem(Math.min(index, list.size() - 1), false);

        Runnable updCounter = () -> {
            if (list.isEmpty()) return;
            int p = pager.getCurrentItem();
            Vault.Img img = list.get(Math.min(p, list.size() - 1));
            counter.setText((p + 1) + " von " + list.size() + (img.id.equals(a.cover) ? "  ·  Cover" : ""));
        };
        Runnable onSelected = () -> {
            if (list.isEmpty()) return;
            updCounter.run();
            Vault.Img img = list.get(Math.min(pager.getCurrentItem(), list.size() - 1));
            lastViewImg = img.id;
            VP p = vp[0];
            if (p != null && p.img != img) stopVideo.run();
            updVideoBar.run();
            if (img.video && (vp[0] == null)) {
                long at = 0;
                if (img.id.equals(resumePosId)) { at = resumePos; resumePosId = null; }
                final long atF = at;
                boolean auto = sp.getBoolean("vAuto", true) || atF > 0;
                if (auto) pager.post(() -> {
                    FrameLayout pg = currentFrame(pager);
                    if (pg != null && pg.getTag() == img && vp[0] == null && "viewer".equals(screen)) startVideo[0].accept(pg, atF);
                });
            }
        };
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) { onSelected.run(); }
        });

        // Video-Steuerung
        vPlay.setOnClickListener(v -> {
            VP p = vp[0];
            Vault.Img img = list.get(pager.getCurrentItem());
            if (p == null || p.img != img) {
                FrameLayout pg = currentFrame(pager);
                if (pg != null) startVideo[0].accept(pg, (long) seek.getProgress());
                return;
            }
            if (!p.prepared) return;
            if (p.mp.isPlaying()) { p.mp.pause(); ui.removeCallbacks(autoHide); }
            else { p.mp.start(); hideLater[0].run(); }
            updVideoBar.run();
        });
        vMute.setOnClickListener(v -> {
            muted[0] = !muted[0];
            VP p = vp[0];
            if (p != null && !p.released) p.mp.setVolume(muted[0] ? 0f : 1f, muted[0] ? 0f : 1f);
            updMute.run();
        });
        long[] lastSeek = {0};
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int pr, boolean user) {
                if (!user) return;
                vCur.setText(fmtDur(pr));
                VP p = vp[0];
                long now = SystemClock.uptimeMillis();
                if (p != null && p.prepared && !p.released && now - lastSeek[0] > 120) {
                    lastSeek[0] = now;
                    p.mp.seekTo(pr, MediaPlayer.SEEK_CLOSEST_SYNC);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                dragging[0] = true;
                ui.removeCallbacks(autoHide);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                dragging[0] = false;
                VP p = vp[0];
                Vault.Img img = list.get(pager.getCurrentItem());
                if (p != null && p.img == img && p.prepared && !p.released) p.mp.seekTo(sb.getProgress(), MediaPlayer.SEEK_CLOSEST);
                else {
                    FrameLayout pg = currentFrame(pager);
                    if (pg != null) startVideo[0].accept(pg, (long) sb.getProgress());
                }
                hideLater[0].run();
            }
        });
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (!"viewer".equals(screen)) return;
            updVideoBar.run();
            ui.postDelayed(tick[0], 250);
        };

        f.addView(pager, new FrameLayout.LayoutParams(-1, -1));

        Runnable goBack = () -> backFromViewer(a, list, pager);
        top.addView(iconBtn(R.drawable.ic_back, "Zurück", v -> goBack.run()));
        counter.setPadding(dp(8), 0, 0, 0);
        top.addView(counter, new LinearLayout.LayoutParams(0, -2, 1f));
        f.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        Runnable afterRemove = () -> {
            stopVideo.run();
            int p = pager.getCurrentItem();
            if (p >= list.size()) return;
            list.remove(p);
            pad.notifyItemRemoved(p);
            if (list.isEmpty()) { showAlbum(a, BACK); return; }
            pager.post(onSelected);
        };
        boolean[] rotating = {false};
        bottom.addView(barAction(R.drawable.ic_rotate, "Drehen", v -> {
            if (rotating[0] || list.isEmpty()) return;
            Vault.Img img = list.get(pager.getCurrentItem());
            if (img.video) { toast("Videos können nicht gedreht werden"); return; }
            ZoomImageView z = currentPage(pager);
            rotating[0] = true;
            img.rot = (img.rot + 90) % 360;
            vault.save();
            exec.execute(() -> {
                try { vault.rotateThumb(img); } catch (Exception ignored) { }
                ui.post(() -> cache.remove("t" + img.id));
            });
            if (z == null) { rotating[0] = false; return; }
            Bitmap before = bitmapOf(z);
            z.rotateAnimated(() -> {
                Bitmap now = bitmapOf(z);
                if (now != null && now == before) z.setImageBitmap(Vault.rotateCopy(now, 90));
                rotating[0] = false;
            });
        }));
        bottom.addView(barAction(R.drawable.ic_star, "Cover", v -> {
            if (list.isEmpty()) return;
            setCover(a, list.get(pager.getCurrentItem()));
            updCounter.run();
        }));
        bottom.addView(barAction(R.drawable.ic_more, "Mehr", v -> {
            if (list.isEmpty()) return;
            Vault.Img img = list.get(pager.getCurrentItem());
            ArrayList<Vault.Img> one = new ArrayList<>();
            one.add(img);
            ArrayList<SItem> items = new ArrayList<>();
            items.add(new SItem(R.drawable.ic_move, "In anderes Album verschieben", () -> moveImages(a, one, afterRemove)));
            items.add(new SItem(R.drawable.ic_copy, "In anderes Album kopieren", () -> copyImages(a, one, () -> { })));
            items.add(new SItem(R.drawable.ic_copy, "In die Galerie kopieren (bleibt im Tresor)", () -> restoreImages(a, one, false, () -> { })));
            items.add(new SItem(R.drawable.ic_restore, "In die Galerie verschieben (aus Tresor entfernen)", () -> restoreImages(a, one, true, afterRemove)));
            SItem del = new SItem(R.drawable.ic_delete, "Löschen", () -> deleteImages(a, one, afterRemove));
            del.color = RED;
            items.add(del);
            sheet(null, items);
        }));
        f.addView(bottomWrap, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        screen = "viewer";
        viewerBack = goBack;
        viewerPause = () -> {
            VP p = vp[0];
            try { if (p != null && p.prepared && !p.released && p.mp.isPlaying()) p.mp.pause(); } catch (Exception ignored) { }
            updVideoBar.run();
        };
        setScreen("viewer", f, FADE);
        screenCleanup = () -> {
            ui.removeCallbacks(tick[0]);
            ui.removeCallbacks(autoHide);
            VP p = vp[0];
            if (p != null && p.prepared && !p.released) {
                try {
                    resumePosId = p.img.id;
                    resumePos = p.mp.getCurrentPosition();
                } catch (Exception ignored) { }
            }
            stopVideo.run();
            viewerBack = null;
            viewerPause = null;
        };
        updCounter.run();
        updVideoBar.run();
        ui.post(tick[0]);
        pager.post(onSelected);
    }

    /** Beim starken Zoomen das Bild in höherer Auflösung nachladen. */
    void loadSharp(ZoomImageView z, Vault.Img img) {
        int rot = img.rot;
        exec.execute(() -> {
            try {
                byte[] d = vault.readImage(img);
                Bitmap bm = Vault.rotate(Vault.decodeSampled(d, 5000), rot);
                ui.post(() -> {
                    if (!locked && bm != null && img.id.equals(z.getTag()) && img.rot == rot) z.swapKeepZoom(bm);
                });
            } catch (Throwable ignored) { }
        });
    }

    FrameLayout currentFrame(ViewPager2 pager) {
        View c = pager.getChildAt(0);
        if (!(c instanceof RecyclerView)) return null;
        RecyclerView.ViewHolder h = ((RecyclerView) c).findViewHolderForAdapterPosition(pager.getCurrentItem());
        return h != null && h.itemView instanceof FrameLayout ? (FrameLayout) h.itemView : null;
    }

    void backFromViewer(Vault.Album a, List<Vault.Img> list, ViewPager2 pager) {
        Vault.Img cur = list.isEmpty() ? null : list.get(Math.min(pager.getCurrentItem(), list.size() - 1));
        showAlbum(a, BACK);
        RecyclerView rv = curRv;
        if (cur != null && rv != null) {
            int p = curImgs.indexOf(cur);
            if (p >= 0) rv.post(() -> {
                if (!(rv.getLayoutManager() instanceof GridLayoutManager)) return;
                GridLayoutManager lm = (GridLayoutManager) rv.getLayoutManager();
                int first = lm.findFirstCompletelyVisibleItemPosition(), last = lm.findLastCompletelyVisibleItemPosition();
                if (first < 0 || p < first || p > last) lm.scrollToPositionWithOffset(p, rv.getHeight() / 3);
            });
        }
    }

    View barAction(int icon, String label, View.OnClickListener l) {
        LinearLayout b = vbox();
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(18), dp(6), dp(18), dp(6));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(Color.WHITE);
        b.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView t = text(label, 12, 0xD9FFFFFF);
        t.setPadding(0, dp(4), 0, 0);
        b.addView(t);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        b.setLayoutParams(lp);
        return b;
    }

    static Bitmap bitmapOf(ImageView v) {
        Drawable d = v.getDrawable();
        return d instanceof BitmapDrawable ? ((BitmapDrawable) d).getBitmap() : null;
    }

    ZoomImageView currentPage(ViewPager2 pager) {
        View c = pager.getChildAt(0);
        if (!(c instanceof RecyclerView)) return null;
        RecyclerView.ViewHolder h = ((RecyclerView) c).findViewHolderForAdapterPosition(pager.getCurrentItem());
        if (h == null || !(h.itemView instanceof FrameLayout)) return null;
        View z = ((FrameLayout) h.itemView).getChildAt(0);
        return z instanceof ZoomImageView ? (ZoomImageView) z : null;
    }

    void loadFull(ZoomImageView z, Vault.Img img) {
        z.setTag(img.id);
        Bitmap t = cache.get("t" + img.id);
        z.setImageBitmap(t);
        int rotAtStart = img.rot;
        exec.execute(() -> {
            try {
                if (img.video) {
                    if (t != null) return;
                    byte[] td = vault.readThumb(img);
                    Bitmap tb = BitmapFactory.decodeByteArray(td, 0, td.length);
                    ui.post(() -> { if (!locked && img.id.equals(z.getTag()) && tb != null) z.setImageBitmap(tb); });
                    return;
                }
                byte[] d = vault.readImage(img);
                Bitmap bm = Vault.rotate(Vault.decodeSampled(d, 2560), rotAtStart);
                ui.post(() -> {
                    if (locked || !img.id.equals(z.getTag()) || bm == null) return;
                    int diff = ((img.rot - rotAtStart) % 360 + 360) % 360;
                    z.setImageBitmap(diff == 0 ? bm : Vault.rotateCopy(bm, diff));
                });
            } catch (Throwable e) {
                ui.post(() -> { if (!locked) toast("Bild konnte nicht geladen werden"); });
            }
        });
    }

    // ======================================================================
    // Bilder aus der Galerie holen
    // ======================================================================

    static class G {
        long id;
        Uri uri;
        String name, mime, bucket;
        long taken, dur;
        int orient;
        boolean video;
    }

    void pickImages() {
        String[] perms = Build.VERSION.SDK_INT >= 34
                ? new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"}
                : Build.VERSION.SDK_INT >= 33
                ? new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"}
                : new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
        boolean any = false;
        for (String p : perms) if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) any = true;
        // Videos brauchen ab Android 13 eine eigene Erlaubnis – einmal extra nachfragen
        boolean videoMissing = Build.VERSION.SDK_INT >= 33 && !videoAccess();
        if (!any || (videoMissing && !sp.getBoolean("askedVideo", false))) {
            sp.edit().putBoolean("askedVideo", true).apply();
            allowLeave = true;
            requestPermissions(perms, REQ_PERM);
        } else showPicker();
    }

    boolean videoAccess() {
        if (Build.VERSION.SDK_INT < 33) return true;
        if (checkSelfPermission("android.permission.READ_MEDIA_VIDEO") == PackageManager.PERMISSION_GRANTED) return true;
        return Build.VERSION.SDK_INT >= 34
                && checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_PERM || locked) return;
        boolean any = false;
        for (int r : res) if (r == PackageManager.PERMISSION_GRANTED) any = true;
        if (any) showPicker();
        else toast("Ohne Zugriff auf Fotos können keine Bilder hinzugefügt werden");
    }

    void showPicker() {
        Vault.Album a = curAlbum;
        FrameLayout frame = new FrameLayout(this);
        LinearLayout page = vbox();
        LinkedHashSet<Long> chosen = new LinkedHashSet<>();
        ArrayList<G> all = new ArrayList<>();
        ArrayList<G> shown = new ArrayList<>();

        TextView allBtn = textBtn("Alle", null);
        LinearLayout bar = header(iconBtn(R.drawable.ic_back, "Zurück", v -> { if (a != null) showAlbum(a, BACK); else showAlbums(BACK); }), "Fotos & Videos auswählen", allBtn);
        TextView title = (TextView) bar.getChildAt(1);
        page.addView(bar);

        TextView folderBtn = text("Alle", 15, TXT);
        folderBtn.setTypeface(medium());
        folderBtn.setGravity(Gravity.CENTER_VERTICAL);
        folderBtn.setSingleLine(true);
        folderBtn.setEllipsize(TextUtils.TruncateAt.END);
        Drawable dd = getDrawable(R.drawable.ic_dropdown);
        if (dd != null) {
            dd = dd.mutate();
            dd.setTint(TXT);
            dd.setBounds(0, 0, dp(24), dp(24));
            folderBtn.setCompoundDrawables(null, null, dd, null);
        }
        folderBtn.setPadding(dp(16), 0, dp(10), 0);
        folderBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(SURF2, 14), null));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, dp(48));
        flp.setMargins(dp(14), 0, dp(14), dp(10));
        page.addView(folderBtn, flp);

        if (!videoAccess()) {
            TextView vh = text("Videos werden nicht angezeigt – Erlaubnis fehlt. Hier tippen zum Erlauben.", 13, ACC);
            vh.setPadding(dp(16), dp(10), dp(16), dp(10));
            vh.setBackground(new RippleDrawable(ColorStateList.valueOf(0x228AB4F8), rounded(SURF, 12), null));
            vh.setOnClickListener(v -> {
                try {
                    allowLeave = true;
                    pickerNeedsReload = true;
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                    toast("Berechtigungen → Fotos und Videos → Erlauben");
                } catch (Exception e) {
                    allowLeave = false;
                }
            });
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
            vlp.setMargins(dp(14), 0, dp(14), dp(8));
            page.addView(vh, vlp);
        }

        TextView loading = text("Lade Galerie …", 15, SUB);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(dp(20), dp(40), dp(20), dp(20));
        page.addView(loading);

        RecyclerView g = new RecyclerView(this);
        GridLayoutManager glm = new GridLayoutManager(this, 4);
        g.setLayoutManager(glm);
        g.setPadding(dp(1), 0, dp(1), dp(100));
        g.setClipToPadding(false);
        g.setItemAnimator(null);
        page.addView(g, new LinearLayout.LayoutParams(-1, 0, 1f));
        frame.addView(page);

        TextView add = (TextView) extFab(R.drawable.ic_add, "Hinzufügen", null);
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(-2, dp(56), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        alp.setMargins(dp(20), dp(20), dp(20), dp(20));
        frame.addView(add, alp);
        add.setVisibility(View.GONE);

        Runnable upd = () -> {
            title.setText(chosen.isEmpty() ? "Fotos & Videos auswählen" : chosen.size() + " ausgewählt");
            add.setText(chosen.isEmpty() ? "Hinzufügen" : chosen.size() + " hinzufügen");
            boolean show = !chosen.isEmpty();
            if (show && add.getVisibility() != View.VISIBLE) {
                add.setVisibility(View.VISIBLE);
                add.setTranslationY(dp(90));
                add.animate().translationY(0).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
            } else if (!show) add.setVisibility(View.GONE);
        };

        ArrayList<Object> rows = new ArrayList<>();
        Runnable rebuild = () -> {
            rows.clear();
            DayH cur = null;
            for (G it : shown) {
                String key = dayKey(it.taken);
                if (cur == null || !cur.key.equals(key)) {
                    cur = new DayH();
                    cur.key = key;
                    cur.label = dayLabel(it.taken);
                    rows.add(cur);
                }
                cur.items.add(it);
                rows.add(it);
            }
        };
        glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int pos) { return pos < rows.size() && rows.get(pos) instanceof DayH ? 4 : 1; }
        });

        RecyclerView.Adapter<RecyclerView.ViewHolder> ad = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @Override
            public int getItemCount() { return rows.size(); }

            @Override
            public int getItemViewType(int pos) { return rows.get(pos) instanceof DayH ? 0 : 1; }

            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                if (type == 0) {
                    LinearLayout h = hbox();
                    h.setGravity(Gravity.CENTER_VERTICAL);
                    h.setPadding(dp(14), dp(14), dp(6), dp(6));
                    h.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                    LinearLayout tx = vbox();
                    TextView t = text("", 15, TXT);
                    t.setTypeface(medium());
                    tx.addView(t);
                    tx.addView(text("", 12, SUB));
                    h.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
                    h.addView(textBtn("Alle", null));
                    return new RecyclerView.ViewHolder(h) { };
                }
                FrameLayout cell = new FrameLayout(MainActivity.this);
                cell.setPadding(dp(1), dp(1), dp(1), dp(1));
                cell.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                SquareImageView iv = new SquareImageView(MainActivity.this);
                iv.setBackgroundColor(SURF);
                cell.addView(iv, new FrameLayout.LayoutParams(-1, -2));
                ImageView check = new ImageView(MainActivity.this);
                check.setImageResource(R.drawable.ic_check);
                check.setColorFilter(ON_ACC);
                check.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                check.setPadding(dp(3), dp(3), dp(3), dp(3));
                GradientDrawable cg = new GradientDrawable();
                cg.setShape(GradientDrawable.OVAL);
                cg.setColor(ACC);
                cg.setStroke(dp(2), BG);
                check.setBackground(cg);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
                lp.setMargins(dp(5), dp(5), dp(5), dp(5));
                cell.addView(check, lp);
                FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
                bl.setMargins(dp(4), dp(4), dp(4), dp(4));
                cell.addView(durBadge(), bl);
                return new RecyclerView.ViewHolder(cell) { };
            }

            @Override
            public void onBindViewHolder(RecyclerView.ViewHolder h, int pos) {
                Object o = rows.get(pos);
                if (o instanceof DayH) {
                    DayH d = (DayH) o;
                    LinearLayout hv = (LinearLayout) h.itemView;
                    LinearLayout tx = (LinearLayout) hv.getChildAt(0);
                    ((TextView) tx.getChildAt(0)).setText(d.label);
                    int sel = 0;
                    for (G it : d.items) if (chosen.contains(it.id)) sel++;
                    ((TextView) tx.getChildAt(1)).setText(d.items.size() + (d.items.size() == 1 ? " Element" : " Elemente")
                            + (sel > 0 ? " · " + sel + " ausgewählt" : ""));
                    TextView btn = (TextView) hv.getChildAt(1);
                    boolean allDay = sel == d.items.size();
                    btn.setText(allDay ? "Keine" : "Alle");
                    btn.setOnClickListener(v -> {
                        boolean on = !allDay;
                        for (G it : d.items) { if (on) chosen.add(it.id); else chosen.remove(it.id); }
                        int start = rows.indexOf(d);
                        if (start >= 0) notifyItemRangeChanged(start, d.items.size() + 1);
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        upd.run();
                    });
                    return;
                }
                G it = (G) o;
                FrameLayout cell = (FrameLayout) h.itemView;
                SquareImageView iv = (SquareImageView) cell.getChildAt(0);
                View check = cell.getChildAt(1);
                TextView badge = (TextView) cell.getChildAt(2);
                badge.setVisibility(it.video ? View.VISIBLE : View.GONE);
                if (it.video) badge.setText(fmtDur(it.dur));
                boolean on = chosen.contains(it.id);
                check.setVisibility(on ? View.VISIBLE : View.GONE);
                float s = on ? 0.84f : 1f;
                iv.animate().cancel();
                iv.setScaleX(s);
                iv.setScaleY(s);
                loadGalleryThumb(iv, it);
                cell.setOnClickListener(v -> {
                    boolean nowOn = !chosen.remove(it.id);
                    if (nowOn) chosen.add(it.id);
                    float sc = nowOn ? 0.84f : 1f;
                    iv.animate().scaleX(sc).scaleY(sc).setDuration(130).start();
                    check.setVisibility(nowOn ? View.VISIBLE : View.GONE);
                    // Überschrift des Tages aktualisieren
                    int p = h.getBindingAdapterPosition();
                    for (int k = p; k >= 0; k--) {
                        if (rows.get(k) instanceof DayH) { notifyItemChanged(k); break; }
                    }
                    upd.run();
                });
            }
        };
        g.setAdapter(ad);
        allBtn.setOnClickListener(v -> {
            boolean allOn = true;
            for (G it : shown) if (!chosen.contains(it.id)) { allOn = false; break; }
            for (G it : shown) { if (allOn) chosen.remove(it.id); else chosen.add(it.id); }
            ad.notifyDataSetChanged();
            upd.run();
        });
        add.setOnClickListener(v -> {
            if (chosen.isEmpty()) return;
            ArrayList<G> picks = new ArrayList<>();
            for (G it : all) if (chosen.contains(it.id)) picks.add(it);
            if (a != null) importPicks(a, picks);
            else chooseAlbumFor(picks);
        });

        setScreen("picker", frame, FWD);

        exec.execute(() -> {
            ArrayList<G> res = new ArrayList<>();
            TreeSet<String> buckets = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            String[] proj = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.ORIENTATION,
                    MediaStore.Images.Media.BUCKET_DISPLAY_NAME};
            String[] vproj = {MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.MIME_TYPE, MediaStore.Video.Media.DATE_TAKEN,
                    MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.BUCKET_DISPLAY_NAME};
            for (int pass = 0; pass < 2; pass++) {
                boolean vid = pass == 1;
                Uri base = vid ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                try (Cursor c = getContentResolver().query(base, vid ? vproj : proj, null, null,
                        MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                    if (c != null) {
                        while (c.moveToNext()) {
                            G it = new G();
                            it.video = vid;
                            it.id = c.getLong(0);
                            it.uri = ContentUris.withAppendedId(base, it.id);
                            it.name = c.getString(1);
                            it.mime = c.getString(2);
                            long taken = c.isNull(3) ? 0 : c.getLong(3);
                            long added = c.isNull(4) ? 0 : c.getLong(4) * 1000L;
                            it.taken = taken > 0 ? taken : added;
                            if (vid) it.dur = c.isNull(5) ? 0 : c.getLong(5);
                            else it.orient = c.isNull(5) ? 0 : c.getInt(5);
                            it.bucket = c.isNull(6) ? "Sonstige" : c.getString(6);
                            buckets.add(it.bucket);
                            res.add(it);
                        }
                    }
                } catch (Exception e) {
                    // leer lassen
                }
            }
            res.sort((x, y) -> Long.compare(y.taken, x.taken));
            ui.post(() -> {
                if (!"picker".equals(screen)) return;
                all.addAll(res);
                shown.addAll(res);
                rebuild.run();
                loading.setVisibility(res.isEmpty() ? View.VISIBLE : View.GONE);
                if (res.isEmpty()) loading.setText("Keine Bilder gefunden.");
                ArrayList<String> keys = new ArrayList<>();
                keys.add(null);
                keys.addAll(buckets);
                ArrayList<String> labels = new ArrayList<>();
                for (String k : keys) {
                    int n = 0;
                    for (G it : res) if (k == null || k.equals(it.bucket)) n++;
                    labels.add((k == null ? "Alle Ordner" : k) + "  (" + n + ")");
                }
                folderBtn.setText(labels.get(0));
                folderBtn.setOnClickListener(v -> {
                    android.widget.ListPopupWindow pw = new android.widget.ListPopupWindow(this);
                    pw.setAnchorView(folderBtn);
                    pw.setModal(true);
                    pw.setWidth(folderBtn.getWidth());
                    pw.setHeight(Math.min(dp(56) * labels.size() + dp(16), dp(420)));
                    pw.setBackgroundDrawable(rounded(SURF2, 16));
                    pw.setVerticalOffset(dp(4));
                    pw.setAdapter(new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
                        @Override
                        public View getView(int position, View convertView, ViewGroup parent) {
                            TextView t = (TextView) super.getView(position, convertView, parent);
                            boolean on = labels.get(position).contentEquals(folderBtn.getText());
                            t.setTextColor(on ? ACC : TXT);
                            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                            t.setPadding(dp(18), 0, dp(18), 0);
                            t.setMinHeight(dp(52));
                            return t;
                        }
                    });
                    pw.setOnItemClickListener((parent, view, pos, id) -> {
                        String k = keys.get(pos);
                        folderBtn.setText(labels.get(pos));
                        shown.clear();
                        for (G it : all) if (k == null || k.equals(it.bucket)) shown.add(it);
                        rebuild.run();
                        ad.notifyDataSetChanged();
                        g.scrollToPosition(0);
                        pw.dismiss();
                    });
                    pw.show();
                });
                ad.notifyDataSetChanged();
            });
        });
    }

    static class DayH {
        String key, label;
        final ArrayList<G> items = new ArrayList<>();
    }

    static String dayKey(long t) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(t);
        return c.get(java.util.Calendar.YEAR) + "-" + c.get(java.util.Calendar.DAY_OF_YEAR);
    }

    static String dayLabel(long t) {
        java.util.Calendar now = java.util.Calendar.getInstance();
        String k = dayKey(t);
        if (k.equals(dayKey(now.getTimeInMillis()))) return "Heute";
        now.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (k.equals(dayKey(now.getTimeInMillis()))) return "Gestern";
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(t);
        boolean sameYear = c.get(java.util.Calendar.YEAR) == java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        return new java.text.SimpleDateFormat(sameYear ? "EEEE, d. MMMM" : "EEEE, d. MMMM yyyy", java.util.Locale.GERMANY)
                .format(new java.util.Date(t));
    }

    /** Nach der Auswahl: Ziel-Album aussuchen (oder neues anlegen). */
    void chooseAlbumFor(List<G> picks) {
        arrange = false;
        pendingPicks = new ArrayList<>(picks);
        showAlbums(FWD);
    }


    void styleChip(TextView t, boolean on) {
        t.setTextColor(on ? ON_ACC : TXT);
        t.setTypeface(on ? medium() : Typeface.DEFAULT);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(on ? ACC : SURF2, 18), null));
    }

    void loadGalleryThumb(ImageView iv, G it) {
        String key = "g" + it.id;
        iv.setTag(key);
        Bitmap b = cache.get(key);
        if (b != null) { iv.setImageBitmap(b); iv.setAlpha(1f); return; }
        iv.setImageDrawable(null);
        exec.execute(() -> {
            if (!key.equals(iv.getTag())) return;
            try {
                Bitmap bm = getContentResolver().loadThumbnail(it.uri, new Size(256, 256), null);
                ui.post(() -> {
                    if (locked) return;
                    cache.put(key, bm);
                    if (key.equals(iv.getTag())) fadeIn(iv, bm);
                });
            } catch (Exception ignored) { }
        });
    }

    /** Bilder verschlüsselt in den Tresor kopieren, danach aus der Galerie löschen. */
    void importPicks(Vault.Album a, List<G> picks) {
        showAlbum(a, BACK);
        Prog pd = progress("Wird verschlüsselt", picks.size());
        long now = System.currentTimeMillis();
        String loc = targetLoc(a);
        importExec.execute(() -> {
            ArrayList<Vault.Img> done = new ArrayList<>();
            ArrayList<Uri> okUris = new ArrayList<>();
            int k = 0;
            for (G p : picks) {
                k++;
                try {
                    if (p.video) {
                        done.add(importVideo(p, now, loc));
                        okUris.add(p.uri);
                        final int kv = k;
                        ui.post(() -> pd.set(kv));
                        continue;
                    }
                    byte[] data;
                    try (InputStream in = getContentResolver().openInputStream(p.uri)) {
                        if (in == null) throw new Exception("no stream");
                        data = Vault.readAll(in);
                    }
                    int rot = Vault.exifRotation(data);
                    if (rot == 0) rot = p.orient;
                    Bitmap t = Vault.rotate(Vault.decodeSampled(data, 480), rot);
                    if (t == null) throw new Exception("decode");
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    t.compress(Bitmap.CompressFormat.JPEG, 85, bo);
                    t.recycle();
                    done.add(vault.storeImage(data, bo.toByteArray(), p.name, p.mime, p.taken, rot, now, loc));
                    okUris.add(p.uri);
                } catch (Throwable e) {
                    // Bild überspringen
                }
                final int kk = k;
                ui.post(() -> pd.set(kk));
            }
            ui.post(() -> {
                pd.dismiss();
                vault.addImages(a, done);
                int fail = picks.size() - done.size();
                toast(done.size() + (done.size() == 1 ? " Element" : " Elemente") + " im Tresor"
                        + (fail > 0 ? ", " + fail + " fehlgeschlagen" : ""));
                if (!locked) {
                    if ("album".equals(screen) && curAlbum == a) showAlbum(a, NONE);
                    if (!okUris.isEmpty()) afterImportGallery(okUris);
                } else {
                    pendingGalleryDelete.addAll(okUris);
                }
            });
        });
    }

    void afterImportGallery(ArrayList<Uri> uris) {
        int m = sp.getInt("afterImport", 0);
        if (m == 2 || uris.isEmpty()) return;
        if (m == 1) {
            dlg(new AlertDialog.Builder(this, R.style.Dlg)
                    .setTitle("Aus der Galerie löschen?")
                    .setMessage((uris.size() == 1 ? "Das Bild ist" : uris.size() + " Bilder sind")
                            + " jetzt im Tresor. Soll" + (uris.size() == 1 ? " es" : "en sie") + " aus der Galerie gelöscht werden?")
                    .setPositiveButton("Löschen", (d, w) -> deleteFromGallery(uris))
                    .setNegativeButton("In Galerie lassen", null));
        } else {
            deleteFromGallery(uris);
        }
    }

    // ---------- Speicherort ----------

    Vault.Album newAlbum(String name) {
        Vault.Album a = vault.createAlbum(name);
        String d = sp.getString("defaultLoc", "");
        if (!d.isEmpty() && vault.locAvailable(d)) {
            a.loc = d;
            vault.save();
        }
        return a;
    }

    /** Ort für neue Dateien eines Albums; fehlt die Karte, aufs Handy. */
    String targetLoc(Vault.Album a) {
        String l = Vault.norm(a.loc);
        if (vault.locAvailable(l)) return l;
        toast("Speicherkarte nicht gefunden – wird auf dem Handy gespeichert");
        return "";
    }

    String volLabel(String loc) {
        loc = Vault.norm(loc);
        if (loc.isEmpty()) return "Handy-Speicher";
        for (Vault.Vol v : vault.volumes()) if (loc.equals(v.uuid)) return v.label;
        return "Speicherkarte (nicht eingesteckt)";
    }

    static String fmtSize(long b) {
        if (b >= 1024L * 1024 * 1024) return String.format(java.util.Locale.GERMANY, "%.1f GB", b / (1024.0 * 1024 * 1024));
        if (b >= 1024L * 1024) return String.format(java.util.Locale.GERMANY, "%.0f MB", b / (1024.0 * 1024));
        return String.format(java.util.Locale.GERMANY, "%.0f KB", b / 1024.0);
    }

    long albumBytes(Vault.Album a) {
        long t = 0;
        for (Vault.Img i : a.images) t += vault.fileSize(i);
        return t;
    }

    void albumLocSheet(Vault.Album a, Runnable after) {
        List<Vault.Vol> vols = vault.volumes();
        if (vols.size() < 2) { toast("Keine Speicherkarte erkannt"); return; }
        ArrayList<SItem> items = new ArrayList<>();
        for (Vault.Vol v : vols) {
            SItem it = new SItem(v.removable ? R.drawable.ic_sd : R.drawable.ic_phone,
                    v.label + "  ·  " + fmtSize(v.dir.getUsableSpace()) + " frei", () -> {
                int n = 0;
                long bytes = 0;
                for (Vault.Img i : a.images) if (!Vault.norm(i.loc).equals(v.uuid)) { n++; bytes += vault.fileSize(i); }
                if (n == 0) {
                    a.loc = v.uuid;
                    vault.save();
                    toast("„" + a.name + "“ liegt auf " + v.label);
                    after.run();
                    return;
                }
                confirm("Album verschieben?", n + (n == 1 ? " Datei" : " Dateien") + " (" + fmtSize(bytes) + ") von „" + a.name
                                + "“ kommen auf " + v.label + ".\n\nJede Datei wird erst kopiert und geprüft, "
                                + "erst danach wird das Original gelöscht.", "Verschieben", () -> {
                    a.loc = v.uuid;
                    vault.save();
                    relocate(new ArrayList<>(a.images), v.uuid, after);
                });
            });
            it.checked = v.uuid.equals(Vault.norm(a.loc));
            items.add(it);
        }
        sheet("Speicherort für „" + a.name + "“", items);
    }

    /** Dateien sicher an einen anderen Ort verschieben: kopieren → prüfen → speichern → Original löschen. */
    void relocate(List<Vault.Img> imgs0, String loc0, Runnable after) {
        String loc = Vault.norm(loc0);
        ArrayList<Vault.Img> imgs = new ArrayList<>();
        for (Vault.Img i : imgs0) if (!Vault.norm(i.loc).equals(loc)) imgs.add(i);
        if (imgs.isEmpty()) { after.run(); return; }
        if (!vault.locAvailable(loc)) {
            toast("Speicherkarte nicht gefunden – Dateien bleiben, wo sie sind");
            after.run();
            return;
        }
        long need = 0;
        for (Vault.Img i : imgs) need += vault.fileSize(i);
        if (vault.dirFor(loc).getUsableSpace() < need + 50L * 1024 * 1024) {
            toast("Nicht genug Platz: " + fmtSize(need) + " nötig");
            after.run();
            return;
        }
        Prog pd = progress("Wird verschoben", imgs.size());
        importExec.execute(() -> {
            int ok = 0, k = 0;
            for (Vault.Img i : imgs) {
                k++;
                try {
                    java.io.File old = vault.copyTo(i, loc);
                    boolean[] saved = {false};
                    String prev = i.loc;
                    java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                    ui.post(() -> {
                        try {
                            i.loc = loc;
                            vault.save();
                            saved[0] = true;
                        } catch (Exception e) {
                            i.loc = prev;
                        } finally {
                            latch.countDown();
                        }
                    });
                    latch.await();
                    if (saved[0]) {
                        //noinspection ResultOfMethodCallIgnored
                        old.delete();
                        ok++;
                    }
                } catch (Exception ignored) {
                    // Original bleibt unverändert
                }
                final int kk = k;
                ui.post(() -> pd.set(kk));
            }
            final int okF = ok;
            ui.post(() -> {
                pd.dismiss();
                int fail = imgs.size() - okF;
                toast(okF + (okF == 1 ? " Datei" : " Dateien") + " verschoben" + (fail > 0 ? ", " + fail + " nicht (Original bleibt)" : ""));
                if (!locked) after.run();
            });
        });
    }

    Vault.Img importVideo(G p, long now, String loc) throws Exception {
        Bitmap t = null;
        try { t = getContentResolver().loadThumbnail(p.uri, new Size(512, 512), null); } catch (Exception ignored) { }
        int w = 0, h = 0;
        long dur = p.dur;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, p.uri);
            w = parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            h = parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            int rot = parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
            if (rot == 90 || rot == 270) { int x = w; w = h; h = x; }
            if (dur <= 0) dur = parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if (t == null) t = r.getFrameAtTime(0);
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        if (t == null) {
            t = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888);
            t.eraseColor(SURF2);
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        t.compress(Bitmap.CompressFormat.JPEG, 85, bo);
        try (InputStream in = getContentResolver().openInputStream(p.uri)) {
            if (in == null) throw new Exception("no stream");
            return vault.storeVideo(in, bo.toByteArray(), p.name, p.mime, p.taken, dur, w, h, now, loc);
        }
    }

    static int parseInt(String s) {
        try { return s == null ? 0 : Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    // ======================================================================
    // Video-Player
    // ======================================================================

    MediaPlayer player;
    Runnable screenCleanup, videoBack;

    void showVideo(Vault.Img v, Runnable onBack) {
        Vault.VideoSource src;
        try {
            src = vault.openVideo(v);
        } catch (Exception e) {
            toast("Video konnte nicht geöffnet werden");
            return;
        }
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        TextureView tv = new TextureView(this);
        f.addView(tv, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        LinearLayout top = hbox();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x8C000000, 0x00000000}));
        top.setPadding(dp(4), insT + dp(2), dp(12), dp(28));
        top.addView(iconBtn(R.drawable.ic_back, "Zurück", x -> onBack.run()));
        TextView title = text(v.name, 15, 0xE6FFFFFF);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setPadding(dp(8), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        f.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        ImageView playBtn = new ImageView(this);
        playBtn.setImageResource(R.drawable.ic_pause);
        playBtn.setColorFilter(Color.WHITE);
        playBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        playBtn.setPadding(dp(20), dp(20), dp(20), dp(20));
        playBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44FFFFFF), oval(0x88000000), null));
        f.addView(playBtn, new FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER));

        LinearLayout bottom = hbox();
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0x8C000000, 0x00000000}));
        bottom.setPadding(dp(16), dp(32), dp(16), insB + dp(14));
        TextView cur = text("0:00", 13, Color.WHITE);
        TextView total = text(fmtDur(v.dur), 13, Color.WHITE);
        SeekBar seek = new SeekBar(this);
        seek.setProgressTintList(ColorStateList.valueOf(ACC));
        seek.setThumbTintList(ColorStateList.valueOf(ACC));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x66FFFFFF));
        seek.setMax((int) Math.max(1, v.dur));
        bottom.addView(cur);
        bottom.addView(seek, new LinearLayout.LayoutParams(0, dp(40), 1f));
        bottom.addView(total);
        f.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        MediaPlayer mp = new MediaPlayer();
        player = mp;
        boolean[] prepared = {false}, dragging = {false}, controls = {true}, released = {false};
        Surface[] surf = new Surface[1];

        Runnable fit = () -> {
            int w = v.vw, h = v.vh;
            if ((w <= 0 || h <= 0) && prepared[0] && !released[0]) { w = mp.getVideoWidth(); h = mp.getVideoHeight(); }
            int fw = f.getWidth(), fh = f.getHeight();
            if (w <= 0 || h <= 0 || fw == 0 || fh == 0) return;
            float sc = Math.min(fw / (float) w, fh / (float) h);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(w * sc), Math.round(h * sc), Gravity.CENTER);
            tv.setLayoutParams(lp);
        };
        Runnable updPlay = () -> playBtn.setImageResource(prepared[0] && !released[0] && mp.isPlaying()
                ? R.drawable.ic_pause : R.drawable.ic_play);
        Runnable hide = () -> {
            if (released[0] || !prepared[0] || !mp.isPlaying() || dragging[0]) return;
            controls[0] = false;
            for (View x : new View[]{top, bottom, playBtn})
                x.animate().alpha(0f).setDuration(200).withEndAction(() -> { if (!controls[0]) x.setVisibility(View.INVISIBLE); }).start();
            systemBars(false);
        };
        Runnable show = () -> {
            controls[0] = true;
            for (View x : new View[]{top, bottom, playBtn}) {
                x.setVisibility(View.VISIBLE);
                x.animate().alpha(1f).setDuration(160).start();
            }
            systemBars(true);
            ui.removeCallbacks(hide);
            ui.postDelayed(hide, 3000);
        };
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (released[0]) return;
            if (prepared[0] && !dragging[0]) {
                int pos = mp.getCurrentPosition();
                seek.setProgress(pos);
                cur.setText(fmtDur(pos));
            }
            ui.postDelayed(tick[0], 250);
        };

        mp.setOnPreparedListener(x -> {
            prepared[0] = true;
            int d = x.getDuration();
            if (d > 0) { seek.setMax(d); total.setText(fmtDur(d)); }
            fit.run();
            x.start();
            updPlay.run();
            ui.post(tick[0]);
            ui.postDelayed(hide, 2500);
        });
        mp.setOnVideoSizeChangedListener((x, w, h) -> fit.run());
        mp.setOnCompletionListener(x -> { updPlay.run(); show.run(); });
        mp.setOnErrorListener((x, what, extra) -> {
            toast("Video kann nicht abgespielt werden");
            return true;
        });
        try {
            mp.setDataSource(src);
        } catch (Exception e) {
            toast("Video kann nicht abgespielt werden");
        }
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                if (released[0]) return;
                surf[0] = new Surface(st);
                mp.setSurface(surf[0]);
                if (!prepared[0]) {
                    try { mp.prepareAsync(); } catch (Exception e) { toast("Video kann nicht abgespielt werden"); }
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        });
        f.addOnLayoutChangeListener((x, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol || b - t != ob - ot) f.post(fit); });

        playBtn.setOnClickListener(x -> {
            if (!prepared[0] || released[0]) return;
            if (mp.isPlaying()) { mp.pause(); show.run(); ui.removeCallbacks(hide); }
            else { mp.start(); show.run(); }
            updPlay.run();
        });
        f.setOnClickListener(x -> { if (controls[0]) { ui.removeCallbacks(hide); hide.run(); } else show.run(); });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean user) {
                if (user) cur.setText(fmtDur(p));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                dragging[0] = true;
                ui.removeCallbacks(hide);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                dragging[0] = false;
                if (prepared[0] && !released[0]) mp.seekTo(sb.getProgress());
                ui.postDelayed(hide, 3000);
            }
        });

        videoBack = onBack;
        setScreen("video", f, FADE);
        screenCleanup = () -> {
            released[0] = true;
            ui.removeCallbacks(tick[0]);
            ui.removeCallbacks(hide);
            try { mp.release(); } catch (Exception ignored) { }
            if (surf[0] != null) surf[0].release();
            try { src.close(); } catch (Exception ignored) { }
            if (player == mp) player = null;
        };
    }

    void deleteFromGallery(ArrayList<Uri> uris) {
        try {
            PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), uris);
            allowLeave = true;
            startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
        } catch (Exception e) {
            allowLeave = false;
            toast("Konnte Bilder nicht aus der Galerie löschen");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DELETE) {
            toast(res == RESULT_OK ? "Aus der Galerie gelöscht"
                    : "Nicht gelöscht – die Bilder sind noch zusätzlich in der Galerie");
        }
    }

    // ======================================================================
    // Einstellungen
    // ======================================================================

    void showSettings(int dir) {
        lastScreen = "settings";
        LinearLayout page = vbox();
        page.addView(header(iconBtn(R.drawable.ic_back, "Zurück", v -> showAlbums(BACK)), "Einstellungen", null));
        LinearLayout l = vbox();
        l.setPadding(dp(16), 0, dp(16), dp(40));

        // Darstellung
        section(l, "Darstellung");
        LinearLayout c1 = card();
        l.addView(c1);
        LinearLayout sz = vbox();
        sz.setPadding(dp(20), dp(14), dp(20), dp(10));
        LinearLayout szTop = hbox();
        szTop.setGravity(Gravity.CENTER_VERTICAL);
        ImageView szIc = new ImageView(this);
        szIc.setImageResource(R.drawable.ic_grid);
        szIc.setColorFilter(SUB);
        szTop.addView(szIc, new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout szTx = vbox();
        szTx.setPadding(dp(18), 0, 0, 0);
        szTx.addView(text("Vorschaugröße in Alben", 16, TXT));
        TextView sizeLbl = text(SIZE_NAMES[cols() - 2], 13, SUB);
        szTx.addView(sizeLbl);
        szTop.addView(szTx, new LinearLayout.LayoutParams(0, -2, 1f));
        sz.addView(szTop);
        SeekBar sb = new SeekBar(this);
        sb.setMax(4);
        sb.setProgress(cols() - 2);
        sb.setProgressTintList(ColorStateList.valueOf(ACC));
        sb.setThumbTintList(ColorStateList.valueOf(ACC));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3E48));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                sp.edit().putInt("cols", p + 2).apply();
                sizeLbl.setText(SIZE_NAMES[p]);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(-1, dp(40));
        sblp.topMargin = dp(6);
        sz.addView(sb, sblp);
        c1.addView(sz);

        // Sortierung
        section(l, "Sortierung");
        LinearLayout c2 = card();
        l.addView(c2);
        c2.addView(row(R.drawable.ic_photos, "Bilder (Standard)", Vault.IMG_SORTS[imgSort()], null, v -> {
            ArrayList<SItem> s = new ArrayList<>();
            for (int i = 0; i < Vault.IMG_SORTS.length; i++) {
                final int k = i;
                SItem it = new SItem(0, Vault.IMG_SORTS[i], () -> { sp.edit().putInt("imgSort", k).apply(); showSettings(NONE); });
                it.checked = imgSort() == i;
                s.add(it);
            }
            sheet("Standard-Sortierung für Bilder", s);
        }));
        c2.addView(row(R.drawable.ic_sort, "Alben", Vault.ALBUM_SORTS[albumSort()], null, v -> {
            ArrayList<SItem> s = new ArrayList<>();
            int cur = albumSort();
            for (int i = 0; i < Vault.ALBUM_SORTS.length; i++) {
                final int k = i;
                SItem it = new SItem(0, Vault.ALBUM_SORTS[i], () -> {
                    if (k == 4 && cur != 4) vault.setAlbumOrder(new ArrayList<>(vault.sortedAlbums(cur)));
                    sp.edit().putInt("albumSort", k).apply();
                    showSettings(NONE);
                });
                it.checked = cur == i;
                s.add(it);
            }
            sheet("Sortierung der Alben", s);
        }));
        TextView sortHint = text("Jedes Album kann über das Sortier-Symbol eine eigene Sortierung bekommen. "
                + "Bei „Eigene Reihenfolge“ kommen neue Bilder oben dazu und lassen sich per „Anordnen“ verschieben.", 13, SUB);
        sortHint.setPadding(dp(8), dp(8), dp(8), 0);
        l.addView(sortHint);

        // Sicherheit
        section(l, "Sicherheit");
        LinearLayout c3 = card();
        l.addView(c3);
        c3.addView(row(R.drawable.ic_lock, "Sperrmethode", typeName(lockType()), null, v -> showSetup(true)));
        Switch bio = makeSwitch(sp.getBoolean("bio", false));
        bio.setEnabled(bioAvailable());
        bio.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean("bio", on).apply());
        View bioRow = row(R.drawable.ic_fingerprint, "Biometrie",
                bioAvailable() ? "Fingerabdruck / Gesicht" : "Nicht eingerichtet (Android-Einstellungen)", bio,
                v -> { if (bio.isEnabled()) bio.toggle(); });
        c3.addView(bioRow);
        int gi = Math.min(sp.getInt("grace", 0), GRACE_NAMES.length - 1);
        c3.addView(row(R.drawable.ic_shield, "Sperren beim Verlassen", GRACE_NAMES[gi], null,
                v -> pickSetting("Sperren beim Verlassen", GRACE_NAMES, "grace", 0)));
        int ti = Math.min(sp.getInt("tempDur", 2), TEMP_NAMES.length - 1);
        c3.addView(row(R.drawable.ic_lock_open, "„Offen lassen“-Dauer", TEMP_NAMES[ti]
                        + (tempOpen() ? " · gerade aktiv" : " · über das Schloss oben starten"), null,
                v -> pickSetting("„Offen lassen“-Dauer", TEMP_NAMES, "tempDur", 2)));
        Switch so = makeSwitch(sp.getBoolean("lockScreenOff", true));
        so.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean("lockScreenOff", on).apply());
        c3.addView(row(R.drawable.ic_lock, "Bei Bildschirm aus sperren", "Auch im Offen-Modus sofort sperren", so,
                v -> so.toggle()));
        TextView lockHint = text("Die App-Vorschau im App-Wechsler ist immer verborgen. Im Offen-Modus bleibt der Tresor "
                + "beim Verlassen offen, bis die Zeit abgelaufen ist – danach sperrt er sich automatisch.", 13, SUB);
        lockHint.setPadding(dp(8), dp(8), dp(8), 0);
        l.addView(lockHint);

        // Galerie
        section(l, "Galerie");
        LinearLayout c4 = card();
        l.addView(c4);
        int ai = Math.min(sp.getInt("afterImport", 0), AFTER_IMPORT.length - 1);
        c4.addView(row(R.drawable.ic_photos, "Nach dem Hinzufügen", AFTER_IMPORT[ai], null,
                v -> pickSetting("Nach dem Hinzufügen in den Tresor", AFTER_IMPORT, "afterImport", 0)));
        boolean canManage = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(this);
        c4.addView(row(R.drawable.ic_delete, "Ohne Nachfrage löschen",
                canManage ? "Aktiv – hinzugefügte Bilder werden direkt aus der Galerie gelöscht"
                        : "Aus – Android fragt beim Hinzufügen jedes Mal nach. Tippen zum Erlauben", null,
                canManage || Build.VERSION.SDK_INT < 31 ? null : v -> {
                    try {
                        allowLeave = true;
                        startActivity(new Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        allowLeave = false;
                        toast("Nicht verfügbar");
                    }
                }));

        // Speicherort
        section(l, "Speicherort");
        LinearLayout c6 = card();
        l.addView(c6);
        List<Vault.Vol> vols = vault.volumes();
        for (Vault.Vol v : vols) {
            c6.addView(row(v.removable ? R.drawable.ic_sd : R.drawable.ic_phone, v.label,
                    fmtSize(v.dir.getUsableSpace()) + " frei", null, null));
        }
        if (vols.size() < 2) {
            TextView none = text("Keine Speicherkarte erkannt.", 14, SUB);
            none.setPadding(dp(20), 0, dp(20), dp(12));
            c6.addView(none);
        }
        if (vols.size() >= 2) {
            LinearLayout c7 = card();
            LinearLayout.LayoutParams c7lp = new LinearLayout.LayoutParams(-1, -2);
            c7lp.topMargin = dp(10);
            l.addView(c7, c7lp);
            c7.addView(row(R.drawable.ic_add, "Neue Alben speichern auf", volLabel(sp.getString("defaultLoc", "")), null, v -> {
                ArrayList<SItem> s = new ArrayList<>();
                String cur = sp.getString("defaultLoc", "");
                for (Vault.Vol x : vols) {
                    SItem it = new SItem(x.removable ? R.drawable.ic_sd : R.drawable.ic_phone, x.label, () -> {
                        sp.edit().putString("defaultLoc", x.uuid).apply();
                        showSettings(NONE);
                    });
                    it.checked = x.uuid.equals(cur);
                    s.add(it);
                }
                sheet("Neue Alben speichern auf", s);
            }));
            for (Vault.Album a : vault.sortedAlbums(albumSort())) {
                c7.addView(row(Vault.norm(a.loc).isEmpty() ? R.drawable.ic_phone : R.drawable.ic_sd, a.name,
                        volLabel(a.loc) + " · " + fmtSize(albumBytes(a)), null,
                        v -> albumLocSheet(a, () -> showSettings(NONE))));
            }
        }
        TextView locHint = text("Auch auf der Speicherkarte bleibt alles verschlüsselt. Vorschaubilder liegen immer auf dem Handy. "
                + "Ist die Karte nicht drin, lassen sich ihre Bilder nicht öffnen. Achtung: Beim Deinstallieren der App "
                + "löscht Android auch den Tresor-Ordner auf der Karte.", 13, SUB);
        locHint.setPadding(dp(8), dp(8), dp(8), 0);
        l.addView(locHint);

        // Bildansicht & Videos
        section(l, "Bildansicht & Videos");
        LinearLayout c8 = card();
        l.addView(c8);
        int zi = Math.min(sp.getInt("zoomLvl", 1), ZOOM_NAMES.length - 1);
        c8.addView(row(R.drawable.ic_add, "Zoom beim Doppeltippen", ZOOM_NAMES[zi] + " · 3. Tipp = zurück", null,
                v -> pickSetting("Zoom beim Doppeltippen (1. / 2. Tipp)", ZOOM_NAMES, "zoomLvl", 1)));
        c8.addView(boolRow(R.drawable.ic_play, "Videos automatisch abspielen", "Beim Wischen zu einem Video startet es sofort", "vAuto", true));
        c8.addView(boolRow(R.drawable.ic_rotate, "Video wiederholen", "Video startet am Ende von vorne (Loop)", "vLoop", false));
        c8.addView(boolRow(R.drawable.ic_move, "Nach dem Video weiter", "Am Ende automatisch zum nächsten Bild/Video (wenn kein Loop)", "vNext", false));
        c8.addView(boolRow(R.drawable.ic_volume_off, "Videos stumm starten", "Ton lässt sich im Video jederzeit einschalten", "vMute", false));
        c8.addView(boolRow(R.drawable.ic_more, "Leisten automatisch ausblenden", "Bei laufendem Video nach 3 Sekunden", "barsAuto", true));
        c8.addView(boolRow(R.drawable.ic_restore, "An gleicher Stelle weitermachen", "Nach dem Entsperren zurück zum zuletzt offenen Bild/Video", "resume", true));
        c8.addView(boolRow(R.drawable.ic_grid, "Abgerundete Vorschaubilder", "Ecken der Bilder im Album abrunden", "roundThumbs", true));

        // Info
        section(l, "Info");
        LinearLayout c5 = card();
        l.addView(c5);
        int total = 0;
        for (Vault.Album a : vault.albums) total += a.images.size();
        TextView info = text(vault.albums.size() + " Alben · " + total + " Bilder\n\n"
                + "Alle Bilder sind mit AES-256 verschlüsselt und liegen nur in dieser App. "
                + "Wird die App deinstalliert oder werden ihre Daten gelöscht, sind die Bilder weg – "
                + "vorher mit „Zurück in die Galerie“ sichern.", 14, SUB);
        info.setPadding(dp(20), dp(16), dp(20), dp(16));
        info.setLineSpacing(0, 1.15f);
        c5.addView(info);

        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setScreen("settings", page, dir);
    }

    Switch makeSwitch(boolean on) {
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ACC, 0xFFB0B4BC}));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0x888AB4F8, 0xFF3A3E48}));
        return sw;
    }

    View boolRow(int icon, String title, String sub, String key, boolean def) {
        Switch sw = makeSwitch(sp.getBoolean(key, def));
        sw.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean(key, on).apply());
        return row(icon, title, sub, sw, v -> sw.toggle());
    }

    void pickSetting(String title, String[] names, String key, int def) {
        int cur = Math.min(sp.getInt(key, def), names.length - 1);
        ArrayList<SItem> s = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            SItem it = new SItem(0, names[i], () -> { sp.edit().putInt(key, k).apply(); showSettings(NONE); });
            it.checked = cur == i;
            s.add(it);
        }
        sheet(title, s);
    }

    void section(LinearLayout l, String title) {
        TextView t = text(title, 13, ACC);
        t.setTypeface(medium());
        t.setPadding(dp(8), dp(24), 0, dp(8));
        l.addView(t);
    }

    // ======================================================================
    // Bausteine
    // ======================================================================

    /** Einfacher RecyclerView-Adapter über eine Liste. */
    abstract class Ad<T> extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        final List<T> items;

        Ad(List<T> l) { items = l; }

        abstract View create(ViewGroup p);

        abstract void bind(View v, T item);

        @Override
        public int getItemCount() { return items.size(); }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p, int type) {
            return new RecyclerView.ViewHolder(create(p)) { };
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder h, int pos) { bind(h.itemView, items.get(pos)); }
    }

    static <T> void moveItem(List<T> l, int from, int to) {
        T x = l.remove(from);
        l.add(to, x);
    }

    ItemTouchHelper dragHelper(List<?> items, RecyclerView.Adapter<?> ad, Runnable commit) {
        return new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN | ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT, 0) {
            boolean moved = false;

            @Override
            public boolean onMove(RecyclerView rv, RecyclerView.ViewHolder a, RecyclerView.ViewHolder b) {
                int from = a.getBindingAdapterPosition(), to = b.getBindingAdapterPosition();
                if (from < 0 || to < 0) return false;
                moveItem(items, from, to);
                ad.notifyItemMoved(from, to);
                moved = true;
                return true;
            }

            @Override
            public void onSwiped(RecyclerView.ViewHolder vh, int dir) { }

            @Override
            public boolean isLongPressDragEnabled() { return true; }

            @Override
            public float getMoveThreshold(RecyclerView.ViewHolder vh) { return 0.3f; }

            @Override
            public long getAnimationDuration(RecyclerView rv, int type, float dx, float dy) { return 220; }

            @Override
            public int interpolateOutOfBoundsScroll(RecyclerView rv, int viewSize, int viewSizeOutOfBounds,
                                                    int totalSize, long msSinceStartScroll) {
                // sanfteres Mitscrollen am Rand
                int dir = (int) Math.signum(viewSizeOutOfBounds);
                float f = Math.min(1f, Math.abs(viewSizeOutOfBounds) / (float) Math.max(1, viewSize));
                float ramp = Math.min(1f, msSinceStartScroll / 600f);
                return dir * Math.max(1, Math.round(dp(14) * f * ramp));
            }

            @Override
            public void onSelectedChanged(RecyclerView.ViewHolder vh, int state) {
                super.onSelectedChanged(vh, state);
                if (vh != null && state == ItemTouchHelper.ACTION_STATE_DRAG) {
                    vh.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    vh.itemView.animate().scaleX(1.07f).scaleY(1.07f).translationZ(dp(12))
                            .setDuration(200).setInterpolator(new android.view.animation.OvershootInterpolator(1.4f)).start();
                }
            }

            @Override
            public void clearView(RecyclerView rv, RecyclerView.ViewHolder vh) {
                super.clearView(rv, vh);
                vh.itemView.animate().scaleX(1f).scaleY(1f).translationZ(0f)
                        .setDuration(220).setInterpolator(new DecelerateInterpolator(1.6f)).start();
                if (moved) {
                    moved = false;
                    commit.run();
                }
            }
        });
    }

    RecyclerView.ItemAnimator smoothAnimator() {
        androidx.recyclerview.widget.DefaultItemAnimator an = new androidx.recyclerview.widget.DefaultItemAnimator();
        an.setMoveDuration(220);
        an.setSupportsChangeAnimations(false);
        return an;
    }

    void hideFabOnScroll(RecyclerView rv) {
        rv.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView r, int dx, int dy) {
                View fab = curFab;
                if (fab == null || fab.getVisibility() != View.VISIBLE) return;
                if (dy > 6) fab.animate().translationY(dp(120)).setDuration(180).start();
                else if (dy < -6) fab.animate().translationY(0).setDuration(180).start();
            }
        });
    }

    static class SItem {
        int icon, color;
        String label;
        Runnable run;
        boolean checked;

        SItem(int icon, String label, Runnable run) {
            this.icon = icon;
            this.label = label;
            this.run = run;
        }
    }

    /** Menü, das von unten hereinfährt. */
    void sheet(String title, List<SItem> items) {
        Dialog d = new Dialog(this, R.style.Sheet);
        LinearLayout box = vbox();
        GradientDrawable bg = new GradientDrawable();
        float r = dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        bg.setColor(SURF);
        box.setBackground(bg);
        box.setPadding(0, dp(10), 0, dp(16));
        View handle = new View(this);
        handle.setBackground(rounded(0xFF3A3E48, 3));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(dp(36), dp(4));
        hl.gravity = Gravity.CENTER_HORIZONTAL;
        hl.bottomMargin = dp(12);
        box.addView(handle, hl);
        if (title != null) {
            TextView t = text(title, 14, SUB);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(dp(24), 0, dp(24), dp(8));
            box.addView(t);
        }
        for (SItem it : items) {
            LinearLayout row = hbox();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(24), 0, dp(20), 0);
            row.setMinimumHeight(dp(54));
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, new ColorDrawable(Color.WHITE)));
            if (it.icon != 0) {
                ImageView ic = new ImageView(this);
                ic.setImageResource(it.icon);
                ic.setColorFilter(it.color != 0 ? it.color : SUB);
                row.addView(ic, new LinearLayout.LayoutParams(dp(24), dp(24)));
            }
            TextView tv = text(it.label, 16, it.color != 0 ? it.color : (it.checked ? ACC : TXT));
            tv.setPadding(it.icon != 0 ? dp(20) : 0, 0, dp(8), 0);
            row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
            if (it.checked) {
                ImageView ck = new ImageView(this);
                ck.setImageResource(R.drawable.ic_check);
                ck.setColorFilter(ACC);
                row.addView(ck, new LinearLayout.LayoutParams(dp(22), dp(22)));
            }
            row.setOnClickListener(v -> {
                d.dismiss();
                if (it.run != null) it.run.run();
            });
            box.addView(row);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        d.setContentView(sv);
        Window w = d.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(-1, -2);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        d.show();
    }

    AlertDialog dlg(AlertDialog.Builder b) {
        AlertDialog d = b.create();
        if (d.getWindow() != null) d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.show();
        return d;
    }

    void confirm(String title, String msg, String yes, Runnable run) {
        AlertDialog d = dlg(new AlertDialog.Builder(this, R.style.Dlg)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(yes, (x, w) -> run.run())
                .setNegativeButton("Abbrechen", null));
        if ("Löschen".equals(yes) && d.getButton(AlertDialog.BUTTON_POSITIVE) != null)
            d.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
    }

    class Prog {
        AlertDialog d;
        ProgressBar pb;
        TextView t;
        int max;

        void set(int k) {
            pb.setProgress(k);
            t.setText(k + " von " + max);
        }

        void dismiss() { d.dismiss(); }
    }

    Prog progress(String title, int max) {
        Prog p = new Prog();
        p.max = max;
        LinearLayout box = vbox();
        box.setPadding(dp(24), dp(8), dp(24), dp(4));
        p.pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        p.pb.setMax(Math.max(1, max));
        p.pb.setProgressTintList(ColorStateList.valueOf(ACC));
        p.pb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3E48));
        box.addView(p.pb, new LinearLayout.LayoutParams(-1, dp(12)));
        p.t = text("0 von " + max, 14, SUB);
        p.t.setPadding(0, dp(8), 0, 0);
        box.addView(p.t);
        p.d = dlg(new AlertDialog.Builder(this, R.style.Dlg).setTitle(title).setView(box).setCancelable(false));
        return p;
    }

    void loadThumb(ImageView iv, Vault.Img img) {
        String key = "t" + img.id;
        iv.clearColorFilter();
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (key.equals(iv.getTag()) && bitmapOf(iv) != null && bitmapOf(iv) == cache.get(key)) return;
        iv.setTag(key);
        Bitmap b = cache.get(key);
        if (b != null) { iv.setImageBitmap(b); iv.setAlpha(1f); return; }
        iv.setImageDrawable(null);
        exec.execute(() -> {
            if (!key.equals(iv.getTag())) return;
            try {
                byte[] d = vault.readThumb(img);
                Bitmap bm = BitmapFactory.decodeByteArray(d, 0, d.length);
                if (bm == null) return;
                ui.post(() -> {
                    if (locked) return;
                    cache.put(key, bm);
                    if (key.equals(iv.getTag())) fadeIn(iv, bm);
                });
            } catch (Exception ignored) { }
        });
    }

    void fadeIn(ImageView iv, Bitmap bm) {
        iv.setImageBitmap(bm);
        iv.setAlpha(0f);
        iv.animate().alpha(1f).setDuration(160).start();
    }

    void pressEffect(View v) {
        v.setOnTouchListener((x, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    if (!arrange) x.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100).start();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    x.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    break;
            }
            return false;
        });
    }

    View emptyState(int icon, String title, String sub) {
        LinearLayout l = vbox();
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(40), 0, dp(40), dp(80));
        ImageView ic = new ImageView(this);
        ic.setImageResource(icon);
        ic.setColorFilter(SUB);
        ic.setScaleType(ImageView.ScaleType.CENTER);
        ic.setBackground(oval(SURF));
        l.addView(ic, new LinearLayout.LayoutParams(dp(88), dp(88)));
        TextView t = text(title, 18, TXT);
        t.setTypeface(medium());
        t.setPadding(0, dp(18), 0, dp(6));
        l.addView(t);
        TextView s = text(sub, 14, SUB);
        s.setGravity(Gravity.CENTER);
        l.addView(s);
        return l;
    }

    void shake(View v) {
        if (v == null) return;
        ObjectAnimator.ofFloat(v, "translationX", 0, dp(14), -dp(14), dp(10), -dp(10), dp(5), -dp(5), 0)
                .setDuration(380).start();
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    void hideKeyboard() {
        View v = getCurrentFocus();
        if (v != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    static Typeface medium() { return Typeface.create("sans-serif-medium", Typeface.NORMAL); }

    LinearLayout vbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout hbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    ScrollView scroll(View v) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(v);
        return s;
    }

    TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTextColor(color);
        return t;
    }

    EditText field(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setTextColor(TXT);
        et.setHintTextColor(SUB);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        et.setSingleLine(true);
        et.setBackground(rounded(SURF2, 14));
        et.setPadding(dp(16), dp(14), dp(16), dp(14));
        return et;
    }

    GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    GradientDrawable oval(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    LinearLayout card() {
        LinearLayout c = vbox();
        c.setBackground(rounded(SURF, 22));
        c.setClipToOutline(true);
        c.setPadding(0, dp(4), 0, dp(4));
        return c;
    }

    View row(int icon, String title, String sub, View right, View.OnClickListener l) {
        LinearLayout r = hbox();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), dp(14), dp(16), dp(14));
        r.setMinimumHeight(dp(64));
        if (l != null) {
            r.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, new ColorDrawable(Color.WHITE)));
            r.setOnClickListener(l);
        }
        ImageView ic = new ImageView(this);
        ic.setImageResource(icon);
        ic.setColorFilter(SUB);
        r.addView(ic, new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout tx = vbox();
        tx.setPadding(dp(18), 0, dp(8), 0);
        tx.addView(text(title, 16, TXT));
        if (sub != null) tx.addView(text(sub, 13, SUB));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        if (right != null) r.addView(right);
        return r;
    }

    TextView filledBtn(String s, View.OnClickListener l) {
        TextView t = text(s, 16, ON_ACC);
        t.setTypeface(medium());
        t.setGravity(Gravity.CENTER);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), rounded(ACC, 26), null));
        if (l != null) t.setOnClickListener(l);
        return t;
    }

    TextView pillBtn(String s, View.OnClickListener l) {
        TextView t = filledBtn(s, l);
        t.setPadding(dp(18), dp(8), dp(18), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, 0, dp(10), 0);
        t.setLayoutParams(lp);
        return t;
    }

    TextView textBtn(String s, View.OnClickListener l) {
        TextView t = text(s, 15, ACC);
        t.setTypeface(medium());
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x228AB4F8), null, new ColorDrawable(Color.WHITE)));
        if (l != null) t.setOnClickListener(l);
        return t;
    }

    /** Erweiterter Schwebe-Button (Icon + Text). */
    View extFab(int icon, String label, View.OnClickListener l) {
        TextView t = text(label, 16, ON_ACC);
        t.setTypeface(medium());
        t.setGravity(Gravity.CENTER);
        Drawable ic = getDrawable(icon);
        if (ic != null) {
            ic = ic.mutate();
            ic.setTint(ON_ACC);
            ic.setBounds(0, 0, dp(22), dp(22));
            t.setCompoundDrawables(ic, null, null, null);
            t.setCompoundDrawablePadding(dp(10));
        }
        t.setPadding(dp(18), 0, dp(22), 0);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), rounded(ACC, 18), null));
        t.setElevation(dp(6));
        if (l != null) t.setOnClickListener(l);
        return t;
    }

    ImageView iconBtn(int res, String desc, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(TXT);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setContentDescription(desc);
        iv.setTooltipText(desc);
        iv.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        if (l != null) iv.setOnClickListener(l);
        return iv;
    }

    LinearLayout header(View left, String title, View... actions) {
        LinearLayout b = hbox();
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(4), dp(4), dp(4), dp(4));
        b.setMinimumHeight(dp(64));
        if (left != null) b.addView(left);
        TextView t = text(title, 20, TXT);
        t.setTypeface(medium());
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(left != null ? 8 : 20), 0, dp(8), 0);
        b.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        if (actions != null) for (View a : actions) if (a != null) b.addView(a);
        return b;
    }
}
