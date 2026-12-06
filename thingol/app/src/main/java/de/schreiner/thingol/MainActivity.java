package de.schreiner.thingol;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    // Farben
    private static final int HG = 0xFF0F1114;
    private static final int FLAECHE = 0xFF171A1F;
    private static final int KARTE = 0xFF1C2026;
    private static final int LINIE = 0xFF2A2F37;
    private static final int GOLD = 0xFFD4AF37;
    private static final int GOLD_DUNKEL = 0xFF8A6F1C;
    private static final int TEXT = 0xFFEDEBE7;
    private static final int GRAU = 0xFF8E949E;
    private static final int GRUEN = 0xFF4CC38A;
    private static final int GELB = 0xFFE8B84A;
    private static final int ROT = 0xFFE5736B;

    private FrameLayout seiten;
    private final View[] seite = new View[4];
    private final LinearLayout[] navPunkt = new LinearLayout[4];
    private int aktiv = 0;

    // Start
    private FrameLayout mikroKnopf;
    private ImageView mikroIcon;
    private View ring1, ring2;
    private ValueAnimator puls;
    private View statusPunkt;
    private TextView statusText, hinweis, gehoert, antwort;

    // Maße / Mitschrieb / Einstellungen
    private LinearLayout masseListe, mitschriebListe;
    private TextView masseUntertitel;
    private TextView lernUntertitel, akkuUntertitel;
    private TextView lernKnopf;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Daten.laden(this);

        LinearLayout wurzel = new LinearLayout(this);
        wurzel.setOrientation(LinearLayout.VERTICAL);
        wurzel.setBackgroundColor(HG);
        seiten = new FrameLayout(this);
        wurzel.addView(seiten, new LinearLayout.LayoutParams(-1, 0, 1));
        wurzel.addView(navLeiste(), new LinearLayout.LayoutParams(-1, -2));
        wurzel.setOnApplyWindowInsetsListener((v, ins) -> {
            int oben, unten;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = ins.getInsets(WindowInsets.Type.systemBars());
                oben = i.top;
                unten = i.bottom;
            } else {
                oben = ins.getSystemWindowInsetTop();
                unten = ins.getSystemWindowInsetBottom();
            }
            v.setPadding(0, oben, 0, unten);
            return ins;
        });
        setContentView(wurzel);

        seite[0] = startSeite();
        seite[1] = masseSeite();
        seite[2] = mitschriebSeite();
        seite[3] = einstellungenSeite();
        for (View s : seite) seiten.addView(s, new FrameLayout.LayoutParams(-1, -1));
        zeige(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        HoerDienst.beobachter = this::aktualisieren;
        aktualisieren();
    }

    @Override
    protected void onPause() {
        HoerDienst.beobachter = null;
        if (puls != null) puls.cancel();
        puls = null;
        super.onPause();
    }

    // ================================================================ Navigation

    private View navLeiste() {
        LinearLayout nav = new LinearLayout(this);
        nav.setBackgroundColor(FLAECHE);
        nav.setPadding(0, dp(10), 0, dp(10));
        String[] namen = {"Start", "Maße", "Mitschrieb", "Einstellungen"};
        int[] icons = {R.drawable.ic_home, R.drawable.ic_ruler, R.drawable.ic_notes, R.drawable.ic_tune};
        for (int i = 0; i < 4; i++) {
            final int nr = i;
            LinearLayout p = new LinearLayout(this);
            p.setOrientation(LinearLayout.VERTICAL);
            p.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout pille = new FrameLayout(this);
            ImageView ic = new ImageView(this);
            ic.setImageResource(icons[i]);
            pille.addView(ic, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            p.addView(pille, new LinearLayout.LayoutParams(dp(60), dp(32)));
            TextView t = tv(namen[i], 12, GRAU, false);
            t.setPadding(0, dp(4), 0, 0);
            p.addView(t);
            p.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                zeige(nr);
            });
            navPunkt[i] = p;
            nav.addView(p, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return nav;
    }

    private void zeige(int nr) {
        aktiv = nr;
        for (int i = 0; i < 4; i++) {
            boolean an = i == nr;
            seite[i].setVisibility(an ? View.VISIBLE : View.GONE);
            FrameLayout pille = (FrameLayout) navPunkt[i].getChildAt(0);
            ImageView ic = (ImageView) pille.getChildAt(0);
            TextView t = (TextView) navPunkt[i].getChildAt(1);
            pille.setBackground(an ? rund(0x33D4AF37, dp(16)) : null);
            ic.setImageTintList(ColorStateList.valueOf(an ? GOLD : GRAU));
            t.setTextColor(an ? TEXT : GRAU);
            t.setTypeface(an ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
        }
        aktualisieren();
    }

    // ================================================================ Start

    private View startSeite() {
        LinearLayout s = spalte();

        // Kopf
        LinearLayout kopf = new LinearLayout(this);
        kopf.setGravity(Gravity.CENTER_VERTICAL);
        ImageView krone = icon(R.drawable.ic_crown, GOLD);
        kopf.addView(krone, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView titel = tv("Thingol", 26, TEXT, false);
        titel.setTypeface(Typeface.create("serif", Typeface.BOLD));
        titel.setLetterSpacing(0.04f);
        titel.setPadding(dp(10), 0, 0, 0);
        kopf.addView(titel);
        s.addView(kopf);
        TextView unter = tv("Dein Werkstatt-Assistent · offline", 14, GRAU, false);
        unter.setPadding(dp(38), 0, 0, 0);
        s.addView(unter);

        // Mikrofon mit Puls-Ringen
        FrameLayout buehne = new FrameLayout(this);
        int gross = dp(150);
        ring1 = kreis(0x00000000, GOLD, dp(2));
        ring2 = kreis(0x00000000, GOLD, dp(2));
        buehne.addView(ring1, new FrameLayout.LayoutParams(gross, gross, Gravity.CENTER));
        buehne.addView(ring2, new FrameLayout.LayoutParams(gross, gross, Gravity.CENTER));
        mikroKnopf = new FrameLayout(this);
        mikroKnopf.setElevation(dp(8));
        mikroIcon = new ImageView(this);
        mikroKnopf.addView(mikroIcon, new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));
        mikroKnopf.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            startStopp();
        });
        buehne.addView(mikroKnopf, new FrameLayout.LayoutParams(gross, gross, Gravity.CENTER));
        s.addView(buehne, new LinearLayout.LayoutParams(-1, dp(260)));

        // Status-Chip
        LinearLayout chip = new LinearLayout(this);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(14), dp(8), dp(16), dp(8));
        chip.setBackground(rund(KARTE, dp(20)));
        statusPunkt = new View(this);
        chip.addView(statusPunkt, new LinearLayout.LayoutParams(dp(10), dp(10)));
        statusText = tv("", 15, TEXT, true);
        statusText.setPadding(dp(10), 0, 0, 0);
        chip.addView(statusText);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        s.addView(chip, clp);

        hinweis = tv("", 14, GRAU, false);
        hinweis.setGravity(Gravity.CENTER);
        hinweis.setPadding(dp(24), dp(12), dp(24), dp(8));
        s.addView(hinweis, new LinearLayout.LayoutParams(-1, -2));

        // Zuletzt
        LinearLayout k = karte(s);
        k.addView(label("ZULETZT GEHÖRT"));
        gehoert = tv("", 16, TEXT, false);
        k.addView(gehoert);
        k.addView(trenner());
        k.addView(label("THINGOL HAT GESAGT"));
        antwort = tv("", 17, GOLD, true);
        k.addView(antwort);

        // Beispiele
        s.addView(abschnitt("So fragst du"));
        k = karte(s);
        String[][] bsp = {
                {"Merken", "„Thingol, merk dir Seitenteil 742“"},
                {"Abfragen", "„Thingol, wie lang ist das Seitenteil?“"},
                {"Rechnen", "„Thingol, Seitenteil minus 18“"},
                {"Weiterrechnen", "„Thingol, geteilt durch 2“"},
                {"Ergebnis merken", "„Thingol, merk dir das als Boden“"},
                {"Alle Maße", "„Thingol, was hast du dir gemerkt?“"},
                {"Löschen", "„Thingol, vergiss Seitenteil“"},
                {"Sonst", "„nochmal“ · „stopp“ · „wie spät?“"},
        };
        for (int i = 0; i < bsp.length; i++) {
            if (i > 0) k.addView(trenner());
            k.addView(tv(bsp[i][0], 13, GRAU, false));
            k.addView(tv(bsp[i][1], 16, TEXT, false));
        }
        TextView fuss = tv("Nur „Thingol“ sagen → Piep → dann fragen.\nOhne Einheit rechnet er in Millimetern.",
                13, GRAU, false);
        fuss.setPadding(dp(4), dp(12), dp(4), 0);
        s.addView(fuss);
        return scroll(s);
    }

    // ================================================================ Maße

    private View masseSeite() {
        LinearLayout s = spalte();
        s.addView(seitenTitel("Maße"));
        masseUntertitel = tv("", 14, GRAU, false);
        s.addView(masseUntertitel);
        masseListe = new LinearLayout(this);
        masseListe.setOrientation(LinearLayout.VERTICAL);
        s.addView(masseListe);
        return scroll(s);
    }

    private void masseFuellen() {
        masseListe.removeAllViews();
        int n = Daten.masse.size();
        masseUntertitel.setText(n == 0 ? "Gemerkte Längen"
                : n + (n == 1 ? " Maß" : " Maße") + " gemerkt · antippen zum Löschen");
        if (n == 0) {
            masseListe.addView(leer(R.drawable.ic_ruler, "Noch keine Maße",
                    "Sag: „Thingol, merk dir Seitenteil 742“"));
            return;
        }
        LinearLayout k = karte(masseListe);
        k.setPadding(0, dp(4), 0, dp(4));
        boolean erste = true;
        for (Map.Entry<String, Double> e : Daten.masse.entrySet()) {
            if (!erste) k.addView(trenner(dp(16)));
            erste = false;
            final String name = e.getKey();
            LinearLayout z = new LinearLayout(this);
            z.setGravity(Gravity.CENTER_VERTICAL);
            z.setPadding(dp(16), dp(14), dp(16), dp(14));
            z.setBackground(ripple(0));
            z.addView(tv(gross(name), 17, TEXT, false), new LinearLayout.LayoutParams(0, -2, 1));
            TextView w = tv(Befehle.zahl(e.getValue(), 1), 20, GOLD, true);
            w.setFontFeatureSettings("tnum");
            z.addView(w);
            z.addView(tv(" mm", 14, GRAU, false));
            z.setOnClickListener(v -> frage(gross(name) + " löschen?", "Löschen", () -> {
                Daten.masse.remove(name);
                Daten.speichern(this);
                aktualisieren();
            }));
            k.addView(z);
        }
        TextView alle = textKnopf("Alle löschen", ROT);
        alle.setOnClickListener(v -> frage("Alle Maße löschen?", "Alle löschen", () -> {
            Daten.masse.clear();
            Daten.speichern(this);
            aktualisieren();
        }));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.END;
        lp.topMargin = dp(8);
        masseListe.addView(alle, lp);
    }

    // ================================================================ Mitschrieb

    private View mitschriebSeite() {
        LinearLayout s = spalte();
        LinearLayout kopf = new LinearLayout(this);
        kopf.setGravity(Gravity.CENTER_VERTICAL);
        kopf.addView(seitenTitel("Mitschrieb"), new LinearLayout.LayoutParams(0, -2, 1));
        kopf.addView(iconKnopf(R.drawable.ic_share, v -> teilen()));
        kopf.addView(iconKnopf(R.drawable.ic_delete, v -> frage("Ganzen Mitschrieb löschen?", "Löschen", () -> {
            Daten.mitschriebLoeschen(this);
            aktualisieren();
        })));
        s.addView(kopf);
        s.addView(tv("Heute · bleibt nur auf diesem Handy", 14, GRAU, false));
        mitschriebListe = new LinearLayout(this);
        mitschriebListe.setOrientation(LinearLayout.VERTICAL);
        s.addView(mitschriebListe);
        return scroll(s);
    }

    private void mitschriebFuellen() {
        mitschriebListe.removeAllViews();
        if (!Daten.mitschrieb) {
            mitschriebListe.addView(leer(R.drawable.ic_notes, "Mitschrieb ist aus",
                    "Einschalten unter Einstellungen"));
            return;
        }
        String[] zeilen = Daten.mitschriebHeute(this).split("\n");
        List<String> neu = new ArrayList<>();
        for (int i = zeilen.length - 1; i >= 0 && neu.size() < 200; i--) {
            if (!zeilen[i].trim().isEmpty()) neu.add(zeilen[i]);
        }
        if (neu.isEmpty()) {
            mitschriebListe.addView(leer(R.drawable.ic_notes, "Heute noch nichts",
                    "Was du beim Arbeiten sagst, landet hier"));
            return;
        }
        LinearLayout k = karte(mitschriebListe);
        k.setPadding(dp(16), dp(8), dp(16), dp(8));
        for (String z : neu) {
            String zeit = z.length() > 5 ? z.substring(0, 5) : "";
            String text = z.length() > 7 ? z.substring(7) : z;
            LinearLayout r = new LinearLayout(this);
            r.setPadding(0, dp(8), 0, dp(8));
            TextView t = tv(zeit, 13, GRAU, false);
            t.setFontFeatureSettings("tnum");
            r.addView(t, new LinearLayout.LayoutParams(dp(52), -2));
            r.addView(tv(text, 15, TEXT, false), new LinearLayout.LayoutParams(0, -2, 1));
            k.addView(r);
        }
    }

    // ================================================================ Einstellungen

    private View einstellungenSeite() {
        LinearLayout s = spalte();
        s.addView(seitenTitel("Einstellungen"));

        s.addView(abschnitt("Name"));
        LinearLayout k = karte(s);
        k.setPadding(0, 0, 0, 0);
        LinearLayout z = zeile("Name einlernen", "");
        lernUntertitel = (TextView) ((LinearLayout) z.getChildAt(0)).getChildAt(1);
        lernKnopf = pilleKnopf("Einlernen");
        lernKnopf.setOnClickListener(v -> lernen());
        z.addView(lernKnopf);
        k.addView(z);
        k.addView(trenner(dp(16)));
        LinearLayout zr = zeile("Gelernte Aussprache zurücksetzen", "Danach neu einlernen");
        zr.setBackground(ripple(0));
        zr.setOnClickListener(v -> frage("Gelernte Aussprache löschen?", "Zurücksetzen", () -> {
            Daten.varianten.clear();
            Daten.speichern(this);
            aktualisieren();
        }));
        k.addView(zr);

        s.addView(abschnitt("Ton"));
        k = karte(s);
        k.setPadding(0, 0, 0, 0);
        k.addView(schalter("Musik beim Antworten leiser",
                "Musik wird nie pausiert, nur kurz leiser", Daten.ducken, an -> {
                    Daten.ducken = an;
                    Daten.speichern(this);
                }));

        s.addView(abschnitt("Daten"));
        k = karte(s);
        k.setPadding(0, 0, 0, 0);
        k.addView(schalter("Mitschrieb speichern", "Bleibt nur auf dem Handy", Daten.mitschrieb, an -> {
            Daten.mitschrieb = an;
            Daten.speichern(this);
        }));

        s.addView(abschnitt("Akku"));
        k = karte(s);
        k.setPadding(0, 0, 0, 0);
        LinearLayout za = zeile("Akku-Sparen ausschalten", "");
        akkuUntertitel = (TextView) ((LinearLayout) za.getChildAt(0)).getChildAt(1);
        za.addView(icon(R.drawable.ic_chevron, GRAU), new LinearLayout.LayoutParams(dp(24), dp(24)));
        za.setBackground(ripple(0));
        za.setOnClickListener(v -> akku());
        k.addView(za);

        TextView info = tv("Thingol 1.0 · Spracherkennung offline mit Vosk", 12, GRAU, false);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, dp(28), 0, 0);
        s.addView(info, new LinearLayout.LayoutParams(-1, -2));
        return scroll(s);
    }

    // ================================================================ Aktualisieren

    void aktualisieren() {
        if (seiten == null || statusText == null) return;
        boolean an = HoerDienst.laeuft != null;
        String st = an ? HoerDienst.status : "Aus";
        int rest = HoerDienst.kalibrierRest;

        boolean hoert = an && st.startsWith("Hört");
        boolean fehler = st.startsWith("Fehler");
        int farbe = !an ? GRAU : hoert ? GRUEN : fehler ? ROT : GELB;
        statusPunkt.setBackground(rund(farbe, dp(5)));
        statusText.setText(rest > 0 ? "Einlernen · noch " + rest + "×"
                : hoert ? "Hört zu" : !an ? "Aus" : fehler ? "Fehler" : "Startet …");
        if (rest > 0) hinweis.setText("Sag jetzt deutlich „Thingol“");
        else if (hoert) hinweis.setText("Sag „Thingol“ und dann deine Frage.\nMusik läuft einfach weiter.");
        else if (!an) hinweis.setText("Tippen zum Starten");
        else hinweis.setText(st);

        GradientDrawable kn = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                an ? new int[]{0xFFE8C65A, 0xFFB8901F} : new int[]{0xFF2A2F37, 0xFF1E2228});
        kn.setShape(GradientDrawable.OVAL);
        if (!an) kn.setStroke(dp(1), LINIE);
        mikroKnopf.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), kn, null));
        mikroIcon.setImageResource(an ? R.drawable.ic_mic : R.drawable.ic_mic_off);
        mikroIcon.setImageTintList(ColorStateList.valueOf(an ? 0xFF1A1405 : GRAU));
        pulsieren(hoert && aktiv == 0);

        gehoert.setText(HoerDienst.zuletzt.isEmpty() ? "–" : "„" + HoerDienst.zuletzt + "“");
        antwort.setText(HoerDienst.antwort.isEmpty() ? "–" : HoerDienst.antwort);

        if (aktiv == 1) masseFuellen();
        if (aktiv == 2) mitschriebFuellen();
        if (aktiv == 3) {
            if (rest > 0) lernUntertitel.setText("Sag jetzt „Thingol“ – noch " + rest + "×");
            else if (Daten.varianten.isEmpty()) lernUntertitel.setText("5× „Thingol“ sagen – macht die Erkennung sicherer");
            else lernUntertitel.setText(Daten.varianten.size() + " Aussprachen gelernt");
            lernKnopf.setText(rest > 0 ? "Abbrechen" : "Einlernen");
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            boolean frei = pm.isIgnoringBatteryOptimizations(getPackageName());
            akkuUntertitel.setText(frei ? "Erledigt – Thingol läuft dauerhaft" : "Empfohlen, sonst stoppt Samsung die App");
            akkuUntertitel.setTextColor(frei ? GRUEN : GELB);
        }
    }

    private void pulsieren(boolean an) {
        if (!an) {
            if (puls != null) puls.cancel();
            puls = null;
            ring1.setAlpha(0);
            ring2.setAlpha(0);
            return;
        }
        if (puls != null) return;
        puls = ValueAnimator.ofFloat(0f, 1f);
        puls.setDuration(2200);
        puls.setRepeatCount(ValueAnimator.INFINITE);
        puls.setInterpolator(new LinearInterpolator());
        puls.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            ring(ring1, t);
            ring(ring2, (t + 0.5f) % 1f);
        });
        puls.start();
    }

    private static void ring(View r, float t) {
        float s = 1f + 0.55f * t;
        r.setScaleX(s);
        r.setScaleY(s);
        r.setAlpha(0.55f * (1f - t));
    }

    // ================================================================ Aktionen

    private void startStopp() {
        if (HoerDienst.laeuft != null) {
            startService(new Intent(this, HoerDienst.class).setAction(HoerDienst.STOPP));
            return;
        }
        List<String> fehlt = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fehlt.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            fehlt.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!fehlt.isEmpty()) {
            requestPermissions(fehlt.toArray(new String[0]), 1);
            return;
        }
        starten();
    }

    private void starten() {
        startForegroundService(new Intent(this, HoerDienst.class));
        seiten.postDelayed(this::aktualisieren, 300);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            starten();
        } else {
            Toast.makeText(this, "Ohne Mikrofon kann Thingol nicht zuhören.", Toast.LENGTH_LONG).show();
        }
    }

    private void lernen() {
        if (HoerDienst.laeuft == null) {
            Toast.makeText(this, "Erst auf Start das Mikrofon antippen.", Toast.LENGTH_SHORT).show();
            return;
        }
        HoerDienst.kalibrierRest = HoerDienst.kalibrierRest > 0 ? 0 : 5;
        aktualisieren();
    }

    private void akku() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void teilen() {
        String m = Daten.mitschriebHeute(this);
        if (m.isEmpty()) {
            Toast.makeText(this, "Mitschrieb ist leer.", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Thingol Mitschrieb")
                .putExtra(Intent.EXTRA_TEXT, m);
        startActivity(Intent.createChooser(i, "Mitschrieb teilen"));
    }

    private void frage(String text, String ok, Runnable ja) {
        AlertDialog d = new AlertDialog.Builder(this, R.style.Dialog)
                .setMessage(text)
                .setPositiveButton(ok, (x, w) -> ja.run())
                .setNegativeButton("Abbrechen", null)
                .show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ROT);
        d.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(GRAU);
    }

    // ================================================================ Bausteine

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private static String gross(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private TextView tv(String s, float sp, int farbe, boolean fett) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(farbe);
        t.setLineSpacing(0, 1.2f);
        if (fett) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private GradientDrawable rund(int farbe, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(farbe);
        g.setCornerRadius(radius);
        return g;
    }

    private RippleDrawable ripple(int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x1FFFFFFF), null, rund(0xFFFFFFFF, radius));
    }

    private View kreis(int fuellung, int rand, int breite) {
        View v = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fuellung);
        g.setStroke(breite, rand);
        v.setBackground(g);
        v.setAlpha(0);
        return v;
    }

    private ImageView icon(int res, int farbe) {
        ImageView i = new ImageView(this);
        i.setImageResource(res);
        i.setImageTintList(ColorStateList.valueOf(farbe));
        return i;
    }

    private View iconKnopf(int res, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(this);
        f.addView(icon(res, TEXT), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        f.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, null));
        f.setOnClickListener(l);
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return f;
    }

    private LinearLayout spalte() {
        LinearLayout s = new LinearLayout(this);
        s.setOrientation(LinearLayout.VERTICAL);
        s.setPadding(dp(20), dp(20), dp(20), dp(32));
        return s;
    }

    private ScrollView scroll(View inhalt) {
        ScrollView sv = new ScrollView(this);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(inhalt);
        return sv;
    }

    private TextView seitenTitel(String s) {
        TextView t = tv(s, 28, TEXT, true);
        t.setPadding(0, dp(4), 0, dp(2));
        return t;
    }

    private TextView abschnitt(String s) {
        TextView t = tv(s, 14, GOLD, true);
        t.setPadding(dp(4), dp(24), 0, 0);
        return t;
    }

    private TextView label(String s) {
        TextView t = tv(s, 11, GRAU, true);
        t.setLetterSpacing(0.1f);
        t.setPadding(0, 0, 0, dp(4));
        return t;
    }

    private LinearLayout karte(ViewGroup eltern) {
        LinearLayout k = new LinearLayout(this);
        k.setOrientation(LinearLayout.VERTICAL);
        k.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable g = rund(KARTE, dp(20));
        g.setStroke(dp(1), 0xFF23272E);
        k.setBackground(g);
        k.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        eltern.addView(k, lp);
        return k;
    }

    private View trenner() {
        View v = new View(this);
        v.setBackgroundColor(LINIE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.7f)));
        lp.setMargins(0, dp(10), 0, dp(10));
        v.setLayoutParams(lp);
        return v;
    }

    private View trenner(int einzug) {
        View v = new View(this);
        v.setBackgroundColor(LINIE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.7f)));
        lp.setMargins(einzug, 0, einzug, 0);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout zeile(String titel, String unter) {
        LinearLayout z = new LinearLayout(this);
        z.setGravity(Gravity.CENTER_VERTICAL);
        z.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout texte = new LinearLayout(this);
        texte.setOrientation(LinearLayout.VERTICAL);
        texte.addView(tv(titel, 16, TEXT, false));
        texte.addView(tv(unter, 13, GRAU, false));
        z.addView(texte, new LinearLayout.LayoutParams(0, -2, 1));
        return z;
    }

    interface An {
        void setzen(boolean an);
    }

    private LinearLayout schalter(String titel, String unter, boolean an, An l) {
        LinearLayout z = zeile(titel, unter);
        Switch sw = new Switch(this);
        sw.setChecked(an);
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{GOLD, 0xFF9097A0}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{GOLD_DUNKEL, 0xFF3A3F47}));
        sw.setOnCheckedChangeListener((b, x) -> l.setzen(x));
        z.addView(sw);
        z.setBackground(ripple(0));
        z.setOnClickListener(v -> sw.toggle());
        return z;
    }

    private TextView pilleKnopf(String s) {
        TextView t = tv(s, 14, 0xFF1A1405, true);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rund(GOLD, dp(18)), null));
        return t;
    }

    private TextView textKnopf(String s, int farbe) {
        TextView t = tv(s, 15, farbe, true);
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        t.setBackground(ripple(dp(18)));
        return t;
    }

    private View leer(int icon, String titel, String unter) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(24), dp(64), dp(24), dp(24));
        FrameLayout kreis = new FrameLayout(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(KARTE);
        kreis.setBackground(g);
        kreis.addView(icon(icon, GOLD), new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        l.addView(kreis, new LinearLayout.LayoutParams(dp(88), dp(88)));
        TextView t = tv(titel, 18, TEXT, true);
        t.setPadding(0, dp(16), 0, dp(4));
        l.addView(t);
        TextView u = tv(unter, 14, GRAU, false);
        u.setGravity(Gravity.CENTER);
        l.addView(u);
        return l;
    }
}
