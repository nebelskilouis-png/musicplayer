package de.schreiner.tresor;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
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

    static final int BG = 0xFF101216, CARD = 0xFF1E222A, CARD2 = 0xFF2A2F38, TXT = 0xFFECEFF4,
            SUB = 0xFF9AA3B2, ACC = 0xFF4F8EF7, RED = 0xFFE5534B;
    static final int REQ_DELETE = 10, REQ_PERM = 11;

    FrameLayout root;
    Vault vault;
    SharedPreferences sp;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService exec = Executors.newFixedThreadPool(3);
    final ExecutorService importExec = Executors.newSingleThreadExecutor();
    LruCache<String, Bitmap> cache;

    boolean locked = true, allowLeave = false, bioPrompted = false;
    String screen = "", lastScreen = "albums";
    Vault.Album curAlbum;
    final Set<String> sel = new LinkedHashSet<>();
    ArrayList<Uri> pendingGalleryDelete = new ArrayList<>();

    // ======================================================================
    // Lebenszyklus / Sperre
    // ======================================================================

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Tresor: keine Screenshots, leere Vorschau im App-Wechsler
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);

        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets i = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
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
            t.setPadding(dp(24), dp(24), dp(24), dp(24));
            root.addView(t);
            return;
        }
        if (!sp.contains("hash")) showSetup(false);
        else showLock();
    }

    @Override
    protected void onResume() {
        super.onResume();
        allowLeave = false;
        if (vault == null) return;
        if (locked && "lock".equals(screen) && !bioPrompted && bioOn()) {
            bioPrompted = true;
            root.postDelayed(this::startBio, 250);
        }
        if (!locked && "settings".equals(screen)) showSettings();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // App verlassen -> sofort sperren (außer bei eigenen Systemdialogen)
        if (!allowLeave && vault != null && sp.contains("hash") && !"setup".equals(screen)) lockNow();
    }

    void lockNow() {
        locked = true;
        bioPrompted = false;
        sel.clear();
        cache.evictAll();
        showLock();
    }

    void unlock() {
        locked = false;
        sp.edit().putInt("fails", 0).putLong("lockUntil", 0).apply();
        hideKeyboard();
        if ("album".equals(lastScreen) && curAlbum != null && vault.albums.contains(curAlbum)) showAlbum(curAlbum);
        else if ("settings".equals(lastScreen)) showSettings();
        else showAlbums();
        if (!pendingGalleryDelete.isEmpty()) {
            ArrayList<Uri> l = pendingGalleryDelete;
            pendingGalleryDelete = new ArrayList<>();
            deleteFromGallery(l);
        }
    }

    @Override
    public void onBackPressed() {
        switch (screen) {
            case "album":
                if (!sel.isEmpty()) { sel.clear(); showAlbum(curAlbum); }
                else showAlbums();
                return;
            case "viewer":
            case "picker":
                showAlbum(curAlbum);
                return;
            case "settings":
                showAlbums();
                return;
            case "setupChange":
                showSettings();
                return;
            default:
                super.onBackPressed();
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
                .putInt("fails", 0).putLong("lockUntil", 0).commit();
    }

    boolean checkSecret(String s) {
        byte[] salt = Base64.decode(sp.getString("salt", ""), Base64.NO_WRAP);
        byte[] want = Base64.decode(sp.getString("hash", ""), Base64.NO_WRAP);
        return MessageDigest.isEqual(want, pbkdf2(s, salt));
    }

    static String validate(String type, String s) {
        switch (type) {
            case "pattern":
                return s.split("-").length < 4 ? "Mindestens 4 Punkte verbinden" : null;
            case "pass":
                return s.length() < 4 ? "Mindestens 4 Zeichen" : null;
            default:
                return s.length() < 4 ? "Mindestens 4 Ziffern" : null;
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
            bp.authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                    if (locked) unlock();
                }
            });
        } catch (Exception e) {
            toast("Biometrie nicht verfügbar");
        }
    }

    // ======================================================================
    // Sperrbildschirm + Einrichtung
    // ======================================================================

    void showLock() {
        screen = "lock";
        root.removeAllViews();
        LinearLayout l = vbox();
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(24), dp(40), dp(24), dp(24));
        l.addView(text("🔒", 46, TXT));
        TextView title = text("Tresor gesperrt", 22, TXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(8), 0, dp(4));
        l.addView(title);
        TextView msg = text(typeName(lockType()) + " eingeben", 15, SUB);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, 0, 0, dp(20));
        l.addView(msg);

        l.addView(buildInput(lockType(), s -> {
            long until = sp.getLong("lockUntil", 0);
            long now = System.currentTimeMillis();
            if (now < until) {
                msg.setText("Zu viele Fehlversuche – warte " + ((until - now) / 1000 + 1) + " s");
                msg.setTextColor(RED);
                return;
            }
            if (checkSecret(s)) {
                unlock();
            } else {
                int fails = sp.getInt("fails", 0) + 1;
                SharedPreferences.Editor ed = sp.edit().putInt("fails", fails);
                if (fails >= 5) {
                    long wait = 30000L * (fails - 4);
                    ed.putLong("lockUntil", now + wait);
                    msg.setText("Falsch. Gesperrt für " + wait / 1000 + " s");
                } else {
                    msg.setText("Falsch (" + fails + "/5)");
                }
                ed.apply();
                msg.setTextColor(RED);
            }
        }));

        if (bioOn()) {
            TextView bio = secondary("👆  Mit Biometrie entsperren", v -> startBio());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = dp(24);
            l.addView(bio, lp);
        }
        root.addView(scroll(l));
    }

    /** Eingabefeld je nach Sperrart. Ergebnis kommt im Callback. */
    View buildInput(String type, Consumer<String> done) {
        if ("pattern".equals(type)) {
            PatternView pv = new PatternView(this);
            pv.setListener(done::accept);
            return pv;
        }
        if ("pass".equals(type)) {
            LinearLayout box = vbox();
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            EditText et = new EditText(this);
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            et.setTextColor(TXT);
            et.setHintTextColor(SUB);
            et.setHint("Passwort");
            et.setSingleLine(true);
            et.setImeOptions(EditorInfo.IME_ACTION_DONE);
            et.setBackground(rounded(CARD, 12));
            et.setPadding(dp(16), dp(14), dp(16), dp(14));
            Runnable go = () -> {
                String s = et.getText().toString();
                et.setText("");
                if (!s.isEmpty()) done.accept(s);
            };
            et.setOnEditorActionListener((v, id, ev) -> { go.run(); return true; });
            box.addView(et, new LinearLayout.LayoutParams(dp(280), -2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(280), -2);
            lp.topMargin = dp(14);
            box.addView(primary("OK", v -> go.run()), lp);
            et.requestFocus();
            return box;
        }
        // PIN-Tastatur
        LinearLayout box = vbox();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView dots = text("", 28, TXT);
        dots.setGravity(Gravity.CENTER);
        dots.setMinHeight(dp(48));
        StringBuilder sb = new StringBuilder();
        Runnable upd = () -> {
            StringBuilder d = new StringBuilder();
            for (int i = 0; i < sb.length(); i++) d.append("● ");
            dots.setText(d.toString().trim());
        };
        box.addView(dots);
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
        for (int r = 0; r < 4; r++) {
            LinearLayout row = hbox();
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 3; c++) {
                final String k = keys[r * 3 + c];
                TextView b = text(k, 26, "✓".equals(k) ? ACC : TXT);
                b.setGravity(Gravity.CENTER);
                b.setBackground(ripple(CARD, 40));
                b.setOnClickListener(v -> {
                    if ("⌫".equals(k)) {
                        if (sb.length() > 0) sb.setLength(sb.length() - 1);
                    } else if ("✓".equals(k)) {
                        String s = sb.toString();
                        sb.setLength(0);
                        if (!s.isEmpty()) done.accept(s);
                    } else if (sb.length() < 16) {
                        sb.append(k);
                    }
                    upd.run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(76), dp(76));
                lp.setMargins(dp(8), dp(6), dp(8), dp(6));
                row.addView(b, lp);
            }
            box.addView(row);
        }
        return box;
    }

    void showSetup(boolean change) {
        screen = change ? "setupChange" : "setup";
        root.removeAllViews();
        LinearLayout l = vbox();
        l.setPadding(dp(24), dp(24), dp(24), dp(24));
        if (change) l.addView(topBar(iconBtn("‹", v -> showSettings()), "Sperrmethode ändern"));
        TextView t = text(change ? "Neue Sperre wählen" : "Willkommen im Tresor", 24, TXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(24), 0, dp(6));
        l.addView(t);
        l.addView(text("Womit soll der Tresor gesperrt werden?", 16, SUB));
        String[][] opts = {{"pin", "🔢  PIN (Zahlencode)"}, {"pass", "🔤  Passwort"}, {"pattern", "⠿  Muster"}};
        for (String[] o : opts) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(14);
            l.addView(secondary(o[1], v -> setupEnter(o[0], change, null)), lp);
        }
        if (bioAvailable()) {
            TextView h = text("Fingerabdruck / Gesicht kannst du danach zusätzlich einschalten.", 14, SUB);
            h.setPadding(0, dp(18), 0, 0);
            l.addView(h);
        }
        root.addView(scroll(l));
    }

    void setupEnter(String type, boolean change, String first) {
        root.removeAllViews();
        LinearLayout l = vbox();
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(24), dp(24), dp(24), dp(24));
        l.addView(topBar(iconBtn("‹", v -> showSetup(change)), typeName(type) + " festlegen"));
        TextView msg = text(first == null ? "Neue(s) " + typeName(type) + " eingeben" : "Zur Bestätigung wiederholen", 16, SUB);
        msg.setPadding(0, dp(20), 0, dp(20));
        l.addView(msg);
        l.addView(buildInput(type, s -> {
            if (first == null) {
                String err = validate(type, s);
                if (err != null) { msg.setText(err); msg.setTextColor(RED); return; }
                setupEnter(type, change, s);
            } else if (first.equals(s)) {
                saveSecret(type, s);
                hideKeyboard();
                afterSetup(change);
            } else {
                toast("Stimmt nicht überein – nochmal");
                setupEnter(type, change, null);
            }
        }));
        root.addView(scroll(l));
    }

    void afterSetup(boolean change) {
        locked = false;
        Runnable next = () -> { if (change) showSettings(); else showAlbums(); };
        if (bioAvailable() && !sp.getBoolean("bio", false)) {
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Biometrie")
                    .setMessage("Zusätzlich mit Fingerabdruck / Gesicht entsperren?")
                    .setPositiveButton("Ja", (d, w) -> { sp.edit().putBoolean("bio", true).apply(); next.run(); })
                    .setNegativeButton("Nein", (d, w) -> next.run())
                    .setCancelable(false)
                    .show();
        } else {
            toast("Gespeichert");
            next.run();
        }
    }

    // ======================================================================
    // Albenübersicht
    // ======================================================================

    int imgSort() { return sp.getInt("imgSort", 0); }
    int albumSort() { return sp.getInt("albumSort", 0); }
    int cols() { return sp.getInt("cols", 3); }

    void showAlbums() {
        screen = "albums";
        lastScreen = "albums";
        sel.clear();
        root.removeAllViews();
        LinearLayout page = vbox();
        page.addView(topBar(null, "Tresor",
                iconBtn("＋", v -> albumNameDialog(null)),
                iconBtn("⚙", v -> showSettings()),
                iconBtn("🔒", v -> lockNow())));
        List<Vault.Album> list = vault.sortedAlbums(albumSort());
        if (list.isEmpty()) {
            TextView e = text("Noch keine Alben.\n\nTippe oben auf ＋ um ein Album zu erstellen.", 16, SUB);
            e.setGravity(Gravity.CENTER);
            e.setPadding(dp(32), dp(80), dp(32), 0);
            page.addView(e);
            root.addView(page);
            return;
        }
        GridView g = new GridView(this);
        g.setNumColumns(2);
        g.setHorizontalSpacing(dp(12));
        g.setVerticalSpacing(dp(14));
        g.setPadding(dp(12), dp(4), dp(12), dp(12));
        g.setClipToPadding(false);
        g.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        g.setAdapter(new BaseAdapter() {
            public int getCount() { return list.size(); }
            public Object getItem(int p) { return list.get(p); }
            public long getItemId(int p) { return p; }

            public View getView(int p, View cv, ViewGroup parent) {
                Vault.Album a = list.get(p);
                LinearLayout cell = vbox();
                SquareImageView iv = new SquareImageView(MainActivity.this);
                iv.setBackground(rounded(CARD, 14));
                iv.setClipToOutline(true);
                cell.addView(iv, new LinearLayout.LayoutParams(-1, -2));
                TextView n = text(a.name, 16, TXT);
                n.setSingleLine(true);
                n.setEllipsize(TextUtils.TruncateAt.END);
                n.setPadding(dp(2), dp(6), dp(2), 0);
                cell.addView(n);
                cell.addView(text(a.images.size() + (a.images.size() == 1 ? " Bild" : " Bilder"), 13, SUB));
                Vault.Img c = Vault.coverOf(a, imgSort());
                if (c != null) loadThumb(iv, c);
                else {
                    iv.setScaleType(ImageView.ScaleType.CENTER);
                    iv.setImageDrawable(null);
                }
                return cell;
            }
        });
        g.setOnItemClickListener((p, v, pos, id) -> showAlbum(list.get(pos)));
        g.setOnItemLongClickListener((p, v, pos, id) -> { albumMenu(list.get(pos)); return true; });
        page.addView(g, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(page);
    }

    void albumNameDialog(Vault.Album a) {
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("Name");
        et.setTextColor(TXT);
        if (a != null) { et.setText(a.name); et.setSelection(a.name.length()); }
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(et);
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(a == null ? "Neues Album" : "Album umbenennen")
                .setView(f)
                .setPositiveButton(a == null ? "Erstellen" : "Speichern", (dd, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) n = "Album";
                    if (a == null) {
                        Vault.Album na = vault.createAlbum(n);
                        showAlbum(na);
                    } else {
                        a.name = n;
                        a.modified = System.currentTimeMillis();
                        vault.save();
                        if ("album".equals(screen)) showAlbum(a); else showAlbums();
                    }
                })
                .setNegativeButton("Abbrechen", null)
                .create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        et.requestFocus();
    }

    void albumMenu(Vault.Album a) {
        String[] items = {"Umbenennen", "Cover zurücksetzen (erstes Bild)", "Album löschen"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(a.name)
                .setItems(items, (d, w) -> {
                    if (w == 0) albumNameDialog(a);
                    else if (w == 1) {
                        a.cover = null;
                        vault.save();
                        toast("Cover = erstes Bild");
                        if ("album".equals(screen)) showAlbum(a); else showAlbums();
                    } else confirm("Album „" + a.name + "“ mit " + a.images.size() + " Bildern endgültig löschen?",
                            () -> { vault.deleteAlbum(a); showAlbums(); });
                })
                .show();
    }

    // ======================================================================
    // Album
    // ======================================================================

    void showAlbum(Vault.Album a) {
        if (a == null || !vault.albums.contains(a)) { showAlbums(); return; }
        screen = "album";
        lastScreen = "album";
        curAlbum = a;
        root.removeAllViews();
        FrameLayout frame = new FrameLayout(this);
        LinearLayout page = vbox();
        List<Vault.Img> imgs = Vault.sorted(a, imgSort());

        if (sel.isEmpty()) {
            page.addView(topBar(iconBtn("‹", v -> showAlbums()), a.name,
                    iconBtn("⋮", v -> albumOptions(a))));
        } else {
            page.addView(topBar(iconBtn("✕", v -> { sel.clear(); showAlbum(a); }), sel.size() + " ausgewählt",
                    iconBtn("🗑", v -> deleteImages(a, selected(a))),
                    iconBtn("⋮", v -> selectionMenu(a, imgs))));
        }

        if (imgs.isEmpty()) {
            TextView e = text("Album ist leer.\n\nTippe unten auf „＋ Bilder“.", 16, SUB);
            e.setGravity(Gravity.CENTER);
            e.setPadding(dp(32), dp(80), dp(32), 0);
            page.addView(e);
        } else {
            GridView g = new GridView(this);
            int n = cols();
            g.setNumColumns(n);
            int gap = n >= 5 ? dp(2) : dp(3);
            g.setHorizontalSpacing(gap);
            g.setVerticalSpacing(gap);
            g.setPadding(gap, 0, gap, dp(90));
            g.setClipToPadding(false);
            g.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            g.setAdapter(new BaseAdapter() {
                public int getCount() { return imgs.size(); }
                public Object getItem(int p) { return imgs.get(p); }
                public long getItemId(int p) { return p; }

                public View getView(int p, View cv, ViewGroup parent) {
                    FrameLayout cell;
                    SquareImageView iv;
                    TextView check;
                    if (cv instanceof FrameLayout) {
                        cell = (FrameLayout) cv;
                        iv = (SquareImageView) cell.getChildAt(0);
                        check = (TextView) cell.getChildAt(1);
                    } else {
                        cell = new FrameLayout(MainActivity.this);
                        iv = new SquareImageView(MainActivity.this);
                        iv.setBackgroundColor(CARD);
                        cell.addView(iv, new FrameLayout.LayoutParams(-1, -2));
                        check = text("✓", 16, Color.WHITE);
                        check.setGravity(Gravity.CENTER);
                        check.setBackground(rounded(ACC, 12));
                        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
                        lp.setMargins(dp(6), dp(6), dp(6), dp(6));
                        cell.addView(check, lp);
                    }
                    Vault.Img img = imgs.get(p);
                    boolean on = sel.contains(img.id);
                    check.setVisibility(on ? View.VISIBLE : View.GONE);
                    iv.setAlpha(on ? 0.55f : 1f);
                    boolean isCover = img.id.equals(a.cover);
                    iv.setPadding(0, 0, 0, 0);
                    iv.setContentDescription(isCover ? "Cover" : null);
                    loadThumb(iv, img);
                    return cell;
                }
            });
            g.setOnItemClickListener((p, v, pos, id) -> {
                if (!sel.isEmpty()) toggleSel(a, imgs.get(pos), g);
                else showViewer(a, imgs, pos);
            });
            g.setOnItemLongClickListener((p, v, pos, id) -> { toggleSel(a, imgs.get(pos), g); return true; });
            page.addView(g, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
        frame.addView(page);

        if (sel.isEmpty()) {
            TextView fab = primary("＋ Bilder", v -> pickImages());
            fab.setTextSize(17);
            fab.setElevation(dp(6));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            lp.setMargins(dp(20), dp(20), dp(20), dp(24));
            frame.addView(fab, lp);
        }
        root.addView(frame);
    }

    void toggleSel(Vault.Album a, Vault.Img img, GridView g) {
        boolean wasEmpty = sel.isEmpty();
        if (!sel.remove(img.id)) sel.add(img.id);
        if (wasEmpty != sel.isEmpty()) {
            int first = g.getFirstVisiblePosition();
            showAlbum(a);
            restoreScroll(first);
        } else {
            ((BaseAdapter) g.getAdapter()).notifyDataSetChanged();
            // Titel aktualisieren
            View bar = ((ViewGroup) ((ViewGroup) root.getChildAt(0)).getChildAt(0)).getChildAt(0);
            if (bar instanceof LinearLayout) {
                View t = ((LinearLayout) bar).getChildAt(1);
                if (t instanceof TextView) ((TextView) t).setText(sel.size() + " ausgewählt");
            }
        }
    }

    void restoreScroll(int first) {
        GridView g = findGrid(root);
        if (g != null) g.setSelection(first);
    }

    GridView findGrid(View v) {
        if (v instanceof GridView) return (GridView) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                GridView g = findGrid(vg.getChildAt(i));
                if (g != null) return g;
            }
        }
        return null;
    }

    List<Vault.Img> selected(Vault.Album a) {
        ArrayList<Vault.Img> l = new ArrayList<>();
        for (Vault.Img i : a.images) if (sel.contains(i.id)) l.add(i);
        return l;
    }

    void albumOptions(Vault.Album a) {
        String[] items = {"Umbenennen", "Sortierung", "Vorschaugröße", "Cover zurücksetzen (erstes Bild)", "Album löschen"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: albumNameDialog(a); break;
                        case 1:
                            choice("Sortierung", Vault.IMG_SORTS, imgSort(), i -> {
                                sp.edit().putInt("imgSort", i).apply();
                                showAlbum(a);
                            });
                            break;
                        case 2:
                            choice("Vorschaugröße", SIZE_NAMES, cols() - 2, i -> {
                                sp.edit().putInt("cols", i + 2).apply();
                                showAlbum(a);
                            });
                            break;
                        case 3:
                            a.cover = null;
                            vault.save();
                            toast("Cover = erstes Bild");
                            break;
                        default:
                            confirm("Album „" + a.name + "“ mit " + a.images.size() + " Bildern endgültig löschen?",
                                    () -> { vault.deleteAlbum(a); showAlbums(); });
                    }
                })
                .show();
    }

    static final String[] SIZE_NAMES = {"Sehr groß (2 Spalten)", "Groß (3 Spalten)", "Mittel (4 Spalten)",
            "Klein (5 Spalten)", "Sehr klein (6 Spalten)"};

    void selectionMenu(Vault.Album a, List<Vault.Img> all) {
        List<Vault.Img> s = selected(a);
        ArrayList<String> items = new ArrayList<>();
        if (s.size() == 1) items.add("Als Album-Cover setzen");
        items.add("Alle auswählen");
        items.add("In anderes Album verschieben");
        items.add("Zurück in die Galerie");
        items.add("Löschen");
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String it = items.get(w);
                    switch (it) {
                        case "Als Album-Cover setzen":
                            setCover(a, s.get(0));
                            sel.clear();
                            showAlbum(a);
                            break;
                        case "Alle auswählen":
                            for (Vault.Img i : all) sel.add(i.id);
                            showAlbum(a);
                            break;
                        case "In anderes Album verschieben":
                            moveImages(a, s, () -> { sel.clear(); showAlbum(a); });
                            break;
                        case "Zurück in die Galerie":
                            restoreImages(a, s, () -> { sel.clear(); showAlbum(a); });
                            break;
                        default:
                            deleteImages(a, s);
                    }
                })
                .show();
    }

    void setCover(Vault.Album a, Vault.Img i) {
        a.cover = i.id;
        vault.save();
        toast("Als Cover gesetzt");
    }

    void deleteImages(Vault.Album a, List<Vault.Img> imgs) {
        if (imgs.isEmpty()) return;
        confirm(imgs.size() + (imgs.size() == 1 ? " Bild" : " Bilder") + " endgültig löschen?", () -> {
            vault.removeImages(a, imgs);
            sel.clear();
            showAlbum(a);
        });
    }

    void moveImages(Vault.Album from, List<Vault.Img> imgs, Runnable after) {
        ArrayList<Vault.Album> targets = new ArrayList<>();
        for (Vault.Album x : vault.sortedAlbums(albumSort())) if (x != from) targets.add(x);
        String[] names = new String[targets.size() + 1];
        for (int i = 0; i < targets.size(); i++) names[i] = targets.get(i).name;
        names[targets.size()] = "＋ Neues Album …";
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Verschieben nach")
                .setItems(names, (d, w) -> {
                    if (w < targets.size()) {
                        vault.moveImages(from, targets.get(w), imgs);
                        toast("Verschoben nach „" + targets.get(w).name + "“");
                        after.run();
                    } else {
                        EditText et = new EditText(this);
                        et.setSingleLine(true);
                        et.setHint("Name");
                        et.setTextColor(TXT);
                        FrameLayout f = new FrameLayout(this);
                        f.setPadding(dp(20), dp(8), dp(20), 0);
                        f.addView(et);
                        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                                .setTitle("Neues Album")
                                .setView(f)
                                .setPositiveButton("Erstellen", (d2, w2) -> {
                                    String n = et.getText().toString().trim();
                                    Vault.Album na = vault.createAlbum(n.isEmpty() ? "Album" : n);
                                    vault.moveImages(from, na, imgs);
                                    toast("Verschoben nach „" + na.name + "“");
                                    after.run();
                                })
                                .setNegativeButton("Abbrechen", null)
                                .show();
                    }
                })
                .show();
    }

    /** Bilder wieder in die normale Galerie (Bilder/Tresor) legen und aus dem Tresor entfernen. */
    void restoreImages(Vault.Album a, List<Vault.Img> imgs, Runnable after) {
        if (imgs.isEmpty()) return;
        confirm(imgs.size() + (imgs.size() == 1 ? " Bild" : " Bilder")
                + " zurück in die Galerie legen (Ordner Bilder/Tresor) und aus dem Tresor entfernen?", () -> {
            AlertDialog pd = progressDialog("Wiederherstellen …");
            importExec.execute(() -> {
                ArrayList<Vault.Img> ok = new ArrayList<>();
                ContentResolver cr = getContentResolver();
                for (Vault.Img i : imgs) {
                    try {
                        byte[] data = vault.readImage(i);
                        ContentValues cv = new ContentValues();
                        cv.put(MediaStore.Images.Media.DISPLAY_NAME, i.name);
                        cv.put(MediaStore.Images.Media.MIME_TYPE, i.mime);
                        cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tresor");
                        cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                        if (i.taken > 0) cv.put(MediaStore.Images.Media.DATE_TAKEN, i.taken);
                        Uri u = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
                        if (u == null) continue;
                        try (OutputStream os = cr.openOutputStream(u)) {
                            if (os == null) throw new Exception("no stream");
                            os.write(data);
                        }
                        ContentValues cv2 = new ContentValues();
                        cv2.put(MediaStore.Images.Media.IS_PENDING, 0);
                        cr.update(u, cv2, null, null);
                        ok.add(i);
                    } catch (Exception e) {
                        // überspringen
                    }
                }
                ui.post(() -> {
                    pd.dismiss();
                    vault.removeImages(a, ok);
                    toast(ok.size() + " in Galerie wiederhergestellt"
                            + (ok.size() < imgs.size() ? " (" + (imgs.size() - ok.size()) + " Fehler)" : ""));
                    if (!locked) after.run();
                });
            });
        });
    }

    // ======================================================================
    // Bildansicht
    // ======================================================================

    void showViewer(Vault.Album a, List<Vault.Img> list0, int index) {
        screen = "viewer";
        ArrayList<Vault.Img> list = new ArrayList<>(list0);
        final int[] idx = {index};
        root.removeAllViews();
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        ZoomImageView z = new ZoomImageView(this);
        f.addView(z, new FrameLayout.LayoutParams(-1, -1));

        TextView title = text("", 17, TXT);
        LinearLayout bar = hbox();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xAA000000);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.addView(iconBtn("‹", v -> showAlbum(a)));
        title.setPadding(dp(8), 0, 0, 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        f.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        Runnable[] load = new Runnable[1];
        load[0] = () -> {
            Vault.Img img = list.get(idx[0]);
            title.setText((idx[0] + 1) + " / " + list.size() + (img.id.equals(a.cover) ? "   ★ Cover" : ""));
            z.setTag(img.id);
            Bitmap t = cache.get("t" + img.id);
            z.setImageBitmap(t);
            exec.execute(() -> {
                try {
                    byte[] d = vault.readImage(img);
                    Bitmap bm = Vault.rotate(Vault.decodeSampled(d, 2560), img.rot);
                    ui.post(() -> { if (!locked && img.id.equals(z.getTag())) z.setImageBitmap(bm); });
                } catch (Throwable e) {
                    ui.post(() -> { if (!locked) toast("Bild konnte nicht geladen werden"); });
                }
            });
        };

        bar.addView(iconBtn("🗑", v -> {
            Vault.Img img = list.get(idx[0]);
            confirm("Bild endgültig löschen?", () -> {
                ArrayList<Vault.Img> one = new ArrayList<>();
                one.add(img);
                vault.removeImages(a, one);
                list.remove(idx[0]);
                if (list.isEmpty()) { showAlbum(a); return; }
                if (idx[0] >= list.size()) idx[0] = list.size() - 1;
                load[0].run();
            });
        }));
        bar.addView(iconBtn("⋮", v -> {
            Vault.Img img = list.get(idx[0]);
            String[] items = {"Als Album-Cover setzen", "In anderes Album verschieben", "Zurück in die Galerie"};
            ArrayList<Vault.Img> one = new ArrayList<>();
            one.add(img);
            Runnable afterRemove = () -> {
                list.remove(img);
                if (list.isEmpty()) { showAlbum(a); return; }
                if (idx[0] >= list.size()) idx[0] = list.size() - 1;
                if ("viewer".equals(screen)) load[0].run();
            };
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setItems(items, (d, w) -> {
                        if (w == 0) { setCover(a, img); load[0].run(); }
                        else if (w == 1) moveImages(a, one, afterRemove);
                        else restoreImages(a, one, afterRemove);
                    })
                    .show();
        }));

        z.setListener(new ZoomImageView.Listener() {
            @Override
            public void onSwipe(int dir) {
                int n = idx[0] + dir;
                if (n < 0 || n >= list.size()) return;
                idx[0] = n;
                load[0].run();
            }

            @Override
            public void onTap() {
                bar.setVisibility(bar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            }
        });
        root.addView(f);
        load[0].run();
    }

    // ======================================================================
    // Bilder aus der Galerie holen
    // ======================================================================

    static class G {
        long id;
        Uri uri;
        String name, mime, bucket;
        long taken;
        int orient;
    }

    void pickImages() {
        String[] perms = Build.VERSION.SDK_INT >= 34
                ? new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"}
                : Build.VERSION.SDK_INT >= 33
                ? new String[]{"android.permission.READ_MEDIA_IMAGES"}
                : new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
        boolean any = false;
        for (String p : perms) if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) any = true;
        if (any) showPicker();
        else {
            allowLeave = true;
            requestPermissions(perms, REQ_PERM);
        }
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
        if (a == null) return;
        screen = "picker";
        root.removeAllViews();
        LinearLayout page = vbox();
        LinkedHashSet<Long> chosen = new LinkedHashSet<>();
        ArrayList<G> all = new ArrayList<>();
        ArrayList<G> shown = new ArrayList<>();

        TextView title = text("Bilder wählen", 20, TXT);
        TextView add = primary("Hinzufügen", null);
        add.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout bar = topBar(iconBtn("‹", v -> showAlbum(a)), "");
        bar.removeViewAt(1);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(8), 0, 0, 0);
        bar.addView(title, 1, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView allBtn = iconBtn("Alle", null);
        allBtn.setTextSize(15);
        bar.addView(allBtn);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
        alp.setMargins(dp(4), 0, dp(8), 0);
        bar.addView(add, alp);
        page.addView(bar);

        Spinner sp2 = new Spinner(this);
        sp2.setBackground(rounded(CARD, 10));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(44));
        slp.setMargins(dp(10), 0, dp(10), dp(8));
        page.addView(sp2, slp);

        TextView loading = text("Lade Galerie …", 15, SUB);
        loading.setPadding(dp(20), dp(20), dp(20), dp(20));
        page.addView(loading);

        GridView g = new GridView(this);
        g.setNumColumns(4);
        g.setHorizontalSpacing(dp(2));
        g.setVerticalSpacing(dp(2));
        g.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        page.addView(g, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(page);

        Runnable updTitle = () -> title.setText(chosen.isEmpty() ? "Bilder wählen" : chosen.size() + " gewählt");

        BaseAdapter ad = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int p) { return shown.get(p); }
            public long getItemId(int p) { return shown.get(p).id; }

            public View getView(int p, View cv, ViewGroup parent) {
                FrameLayout cell;
                SquareImageView iv;
                TextView check;
                if (cv instanceof FrameLayout) {
                    cell = (FrameLayout) cv;
                    iv = (SquareImageView) cell.getChildAt(0);
                    check = (TextView) cell.getChildAt(1);
                } else {
                    cell = new FrameLayout(MainActivity.this);
                    iv = new SquareImageView(MainActivity.this);
                    iv.setBackgroundColor(CARD);
                    cell.addView(iv, new FrameLayout.LayoutParams(-1, -2));
                    check = text("✓", 14, Color.WHITE);
                    check.setGravity(Gravity.CENTER);
                    check.setBackground(rounded(ACC, 11));
                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.END);
                    lp.setMargins(dp(5), dp(5), dp(5), dp(5));
                    cell.addView(check, lp);
                }
                G it = shown.get(p);
                boolean on = chosen.contains(it.id);
                check.setVisibility(on ? View.VISIBLE : View.GONE);
                iv.setAlpha(on ? 0.5f : 1f);
                loadGalleryThumb(iv, it);
                return cell;
            }
        };
        g.setAdapter(ad);
        g.setOnItemClickListener((p, v, pos, id) -> {
            G it = shown.get(pos);
            if (!chosen.remove(it.id)) chosen.add(it.id);
            ad.notifyDataSetChanged();
            updTitle.run();
        });
        allBtn.setOnClickListener(v -> {
            boolean allOn = true;
            for (G it : shown) if (!chosen.contains(it.id)) { allOn = false; break; }
            for (G it : shown) { if (allOn) chosen.remove(it.id); else chosen.add(it.id); }
            ad.notifyDataSetChanged();
            updTitle.run();
        });
        add.setOnClickListener(v -> {
            if (chosen.isEmpty()) { toast("Erst Bilder antippen"); return; }
            ArrayList<G> picks = new ArrayList<>();
            for (G it : all) if (chosen.contains(it.id)) picks.add(it);
            importPicks(a, picks);
        });

        exec.execute(() -> {
            ArrayList<G> res = new ArrayList<>();
            TreeSet<String> buckets = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            String[] proj = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.ORIENTATION,
                    MediaStore.Images.Media.BUCKET_DISPLAY_NAME};
            Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            try (Cursor c = getContentResolver().query(base, proj, null, null,
                    MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        G it = new G();
                        it.id = c.getLong(0);
                        it.uri = ContentUris.withAppendedId(base, it.id);
                        it.name = c.getString(1);
                        it.mime = c.getString(2);
                        long taken = c.isNull(3) ? 0 : c.getLong(3);
                        long added = c.isNull(4) ? 0 : c.getLong(4) * 1000L;
                        it.taken = taken > 0 ? taken : added;
                        it.orient = c.isNull(5) ? 0 : c.getInt(5);
                        it.bucket = c.isNull(6) ? "Sonstige" : c.getString(6);
                        buckets.add(it.bucket);
                        res.add(it);
                    }
                }
            } catch (Exception e) {
                // leer lassen
            }
            ui.post(() -> {
                if (!"picker".equals(screen)) return;
                all.addAll(res);
                shown.addAll(res);
                loading.setVisibility(res.isEmpty() ? View.VISIBLE : View.GONE);
                if (res.isEmpty()) loading.setText("Keine Bilder gefunden.");
                ArrayList<String> names = new ArrayList<>();
                names.add("Alle Bilder (" + res.size() + ")");
                ArrayList<String> keys = new ArrayList<>();
                keys.add(null);
                for (String bk : buckets) {
                    int n = 0;
                    for (G it : res) if (bk.equals(it.bucket)) n++;
                    names.add(bk + " (" + n + ")");
                    keys.add(bk);
                }
                ArrayAdapter<String> sa = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
                    @Override
                    public View getView(int position, View convertView, ViewGroup parent) {
                        TextView t = (TextView) super.getView(position, convertView, parent);
                        t.setTextColor(TXT);
                        t.setPadding(dp(12), 0, dp(12), 0);
                        return t;
                    }
                };
                sa.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                sp2.setAdapter(sa);
                sp2.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override
                    public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                        String k = keys.get(position);
                        shown.clear();
                        for (G it : all) if (k == null || k.equals(it.bucket)) shown.add(it);
                        ad.notifyDataSetChanged();
                        g.setSelection(0);
                    }

                    @Override
                    public void onNothingSelected(AdapterView<?> parent) { }
                });
                ad.notifyDataSetChanged();
            });
        });
    }

    void loadGalleryThumb(ImageView iv, G it) {
        String key = "g" + it.id;
        iv.setTag(key);
        Bitmap b = cache.get(key);
        if (b != null) { iv.setImageBitmap(b); return; }
        iv.setImageDrawable(null);
        exec.execute(() -> {
            if (!key.equals(iv.getTag())) return;
            try {
                Bitmap bm = getContentResolver().loadThumbnail(it.uri, new Size(256, 256), null);
                ui.post(() -> {
                    if (locked) return;
                    cache.put(key, bm);
                    if (key.equals(iv.getTag())) iv.setImageBitmap(bm);
                });
            } catch (Exception ignored) { }
        });
    }

    /** Bilder verschlüsselt in den Tresor kopieren, danach aus der Galerie löschen. */
    void importPicks(Vault.Album a, List<G> picks) {
        showAlbum(a);
        AlertDialog pd = progressDialog("Importiere 0 / " + picks.size() + " …");
        long now = System.currentTimeMillis();
        importExec.execute(() -> {
            ArrayList<Vault.Img> done = new ArrayList<>();
            ArrayList<Uri> okUris = new ArrayList<>();
            int k = 0;
            for (G p : picks) {
                k++;
                try {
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
                    done.add(vault.storeImage(data, bo.toByteArray(), p.name, p.mime, p.taken, rot, now));
                    okUris.add(p.uri);
                } catch (Throwable e) {
                    // Bild überspringen
                }
                final int kk = k;
                ui.post(() -> {
                    TextView tv = pd.findViewById(android.R.id.message);
                    if (tv != null) tv.setText("Importiere " + kk + " / " + picks.size() + " …");
                });
            }
            ui.post(() -> {
                pd.dismiss();
                vault.addImages(a, done);
                int fail = picks.size() - done.size();
                toast(done.size() + " Bild(er) im Tresor" + (fail > 0 ? ", " + fail + " fehlgeschlagen" : ""));
                if (!locked) {
                    if ("album".equals(screen) && curAlbum == a) showAlbum(a);
                    if (!okUris.isEmpty()) deleteFromGallery(okUris);
                } else {
                    pendingGalleryDelete.addAll(okUris);
                }
            });
        });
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

    void showSettings() {
        screen = "settings";
        lastScreen = "settings";
        root.removeAllViews();
        LinearLayout page = vbox();
        page.addView(topBar(iconBtn("‹", v -> showAlbums()), "Einstellungen"));
        LinearLayout l = vbox();
        l.setPadding(dp(18), 0, dp(18), dp(40));

        // Vorschaugröße
        section(l, "Vorschaugröße in Alben");
        TextView sizeLbl = text(SIZE_NAMES[cols() - 2], 15, TXT);
        l.addView(sizeLbl);
        SeekBar sb = new SeekBar(this);
        sb.setMax(4);
        sb.setProgress(cols() - 2);
        sb.setProgressTintList(ColorStateList.valueOf(ACC));
        sb.setThumbTintList(ColorStateList.valueOf(ACC));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                sp.edit().putInt("cols", p + 2).apply();
                sizeLbl.setText(SIZE_NAMES[p]);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        l.addView(sb, new LinearLayout.LayoutParams(-1, dp(44)));
        LinearLayout hint = hbox();
        TextView big = text("groß", 13, SUB);
        TextView small = text("klein", 13, SUB);
        small.setGravity(Gravity.END);
        hint.addView(big, new LinearLayout.LayoutParams(0, -2, 1f));
        hint.addView(small, new LinearLayout.LayoutParams(0, -2, 1f));
        l.addView(hint);

        section(l, "Sortierung der Bilder");
        radio(l, Vault.IMG_SORTS, imgSort(), i -> sp.edit().putInt("imgSort", i).apply());

        section(l, "Sortierung der Alben");
        radio(l, Vault.ALBUM_SORTS, albumSort(), i -> sp.edit().putInt("albumSort", i).apply());

        section(l, "Sperre");
        l.addView(text("Aktuell: " + typeName(lockType()), 15, TXT));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = dp(10);
        l.addView(secondary("Sperrmethode ändern (PIN / Passwort / Muster)", v -> showSetup(true)), blp);
        Switch bio = new Switch(this);
        bio.setText("Mit Fingerabdruck / Gesicht entsperren");
        bio.setTextColor(TXT);
        bio.setTextSize(15);
        bio.setPadding(0, dp(14), 0, dp(6));
        bio.setChecked(sp.getBoolean("bio", false));
        bio.setEnabled(bioAvailable());
        bio.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean("bio", on).apply());
        l.addView(bio);
        if (!bioAvailable()) l.addView(text("Keine Biometrie eingerichtet (in den Android-Einstellungen hinzufügen).", 13, SUB));
        TextView lockInfo = text("Der Tresor sperrt sich automatisch, sobald du die App verlässt. "
                + "In der App-Übersicht ist der Inhalt unsichtbar, Screenshots sind blockiert.", 13, SUB);
        lockInfo.setPadding(0, dp(8), 0, 0);
        l.addView(lockInfo);

        section(l, "Galerie");
        boolean canManage = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(this);
        l.addView(text("Hinzugefügte Bilder werden aus der Galerie gelöscht. Android fragt dabei normalerweise "
                + "nach. Mit der Erlaubnis „Medien verwalten“ fällt die Nachfrage weg.", 14, SUB));
        TextView st = text(canManage ? "✓ Erlaubnis erteilt – Löschen ohne Nachfrage" : "✗ Erlaubnis nicht erteilt", 15,
                canManage ? 0xFF57C47A : TXT);
        st.setPadding(0, dp(8), 0, 0);
        l.addView(st);
        if (Build.VERSION.SDK_INT >= 31 && !canManage) {
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = dp(10);
            l.addView(secondary("Erlaubnis „Medien verwalten“ öffnen", v -> {
                try {
                    allowLeave = true;
                    startActivity(new Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    allowLeave = false;
                    toast("Nicht verfügbar");
                }
            }), mlp);
        }

        section(l, "Info");
        int total = 0;
        for (Vault.Album a : vault.albums) total += a.images.size();
        l.addView(text(vault.albums.size() + " Alben, " + total + " Bilder.\n\n"
                + "Bilder werden verschlüsselt (AES-256) nur in der App gespeichert. "
                + "Achtung: Wird die App deinstalliert oder werden ihre Daten gelöscht, sind alle Bilder weg. "
                + "Vorher mit „Zurück in die Galerie“ sichern.", 14, SUB));

        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(page);
    }

    void section(LinearLayout l, String title) {
        TextView t = text(title.toUpperCase(), 13, ACC);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.06f);
        t.setPadding(0, dp(26), 0, dp(8));
        l.addView(t);
    }

    void radio(LinearLayout l, String[] items, int cur, Consumer<Integer> onPick) {
        RadioGroup rg = new RadioGroup(this);
        int[] ids = new int[items.length];
        for (int i = 0; i < items.length; i++) {
            RadioButton rb = new RadioButton(this);
            ids[i] = View.generateViewId();
            rb.setId(ids[i]);
            rb.setText(items[i]);
            rb.setTextColor(TXT);
            rb.setTextSize(15);
            rb.setButtonTintList(ColorStateList.valueOf(ACC));
            rb.setPadding(dp(6), dp(8), 0, dp(8));
            rg.addView(rb);
        }
        rg.check(ids[Math.max(0, Math.min(cur, items.length - 1))]);
        rg.setOnCheckedChangeListener((g, id) -> {
            for (int i = 0; i < ids.length; i++) if (ids[i] == id) onPick.accept(i);
        });
        l.addView(rg);
    }

    // ======================================================================
    // Hilfen
    // ======================================================================

    void loadThumb(ImageView iv, Vault.Img img) {
        String key = "t" + img.id;
        iv.setTag(key);
        if (iv instanceof SquareImageView) iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap b = cache.get(key);
        if (b != null) { iv.setImageBitmap(b); return; }
        iv.setImageDrawable(null);
        exec.execute(() -> {
            if (!key.equals(iv.getTag())) return;
            try {
                byte[] d = vault.readThumb(img);
                Bitmap bm = android.graphics.BitmapFactory.decodeByteArray(d, 0, d.length);
                if (bm == null) return;
                ui.post(() -> {
                    if (locked) return;
                    cache.put(key, bm);
                    if (key.equals(iv.getTag())) iv.setImageBitmap(bm);
                });
            } catch (Exception ignored) { }
        });
    }

    void choice(String title, String[] items, int cur, Consumer<Integer> onPick) {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(items, cur, (d, w) -> { d.dismiss(); onPick.accept(w); })
                .show();
    }

    void confirm(String msg, Runnable yes) {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setMessage(msg)
                .setPositiveButton("Ja", (d, w) -> yes.run())
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    AlertDialog progressDialog(String msg) {
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setMessage(msg)
                .setCancelable(false)
                .create();
        d.show();
        return d;
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    void hideKeyboard() {
        View v = getCurrentFocus();
        if (v != null) {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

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

    GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    RippleDrawable ripple(int color, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), rounded(color, radiusDp), null);
    }

    TextView primary(String s, View.OnClickListener l) {
        TextView t = text(s, 16, Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(22), dp(14), dp(22), dp(14));
        t.setBackground(ripple(ACC, 24));
        if (l != null) t.setOnClickListener(l);
        return t;
    }

    TextView secondary(String s, View.OnClickListener l) {
        TextView t = text(s, 16, TXT);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(18), dp(16), dp(18), dp(16));
        t.setBackground(ripple(CARD, 14));
        t.setOnClickListener(l);
        return t;
    }

    TextView iconBtn(String s, View.OnClickListener l) {
        TextView t = text(s, 22, TXT);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(48));
        t.setMinHeight(dp(48));
        t.setPadding(dp(10), 0, dp(10), 0);
        t.setBackground(ripple(Color.TRANSPARENT, 24));
        if (l != null) t.setOnClickListener(l);
        return t;
    }

    LinearLayout topBar(View left, String title, View... actions) {
        LinearLayout b = hbox();
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(4), dp(4), dp(4), dp(4));
        b.setMinimumHeight(dp(56));
        if (left != null) b.addView(left);
        else b.addView(new View(this), new LinearLayout.LayoutParams(dp(8), 1));
        TextView t = text(title, 20, TXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(8), 0, dp(8), 0);
        b.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        for (View a : actions) b.addView(a);
        return b;
    }
}
