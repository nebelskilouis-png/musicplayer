package de.schreiner.thingol;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int GOLD = 0xFFC9A227;
    private static final int TEXT = 0xFFECEAE6;
    private static final int GRAU = 0xFF9A9FA8;
    private static final int KARTE = 0xFF1C2026;

    private TextView status, gehoert, masseText, variantenText, mitschriebText;
    private Button startKnopf, lernKnopf;
    private LinearLayout inhalt;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Daten.laden(this);
        getWindow().setStatusBarColor(0xFF121417);
        getWindow().setNavigationBarColor(0xFF121417);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF121417);
        inhalt = new LinearLayout(this);
        inhalt.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        inhalt.setPadding(p, dp(28), p, dp(40));
        scroll.addView(inhalt);
        setContentView(scroll);

        TextView titel = text("Thingol", 34, GOLD);
        titel.setTypeface(Typeface.SERIF, Typeface.BOLD);
        inhalt.addView(titel);
        inhalt.addView(text("Werkstatt-Assistent · offline", 15, GRAU));

        // ---- Start
        LinearLayout k = karte();
        status = text("", 18, TEXT);
        k.addView(status);
        startKnopf = knopf("Start", v -> startStopp());
        startKnopf.setTextSize(20);
        k.addView(startKnopf);
        k.addView(text("Zuletzt gehört:", 14, GRAU));
        gehoert = text("", 16, TEXT);
        k.addView(gehoert);

        // ---- Name einlernen
        k = karte();
        k.addView(ueberschrift("Name einlernen"));
        k.addView(text("Start drücken, dann hier tippen und 5-mal „Thingol“ sagen – "
                + "mit kurzer Pause dazwischen. Nach jedem Mal piept es.", 15, GRAU));
        lernKnopf = knopf("Name einlernen", v -> lernen());
        k.addView(lernKnopf);
        variantenText = text("", 15, TEXT);
        k.addView(variantenText);
        k.addView(knopf("Gelernte Namen löschen", v -> frage("Gelernte Namen löschen?", () -> {
            Daten.varianten.clear();
            Daten.speichern(this);
            aktualisieren();
        })));

        // ---- Maße
        k = karte();
        k.addView(ueberschrift("Gemerkte Maße"));
        masseText = text("", 17, TEXT);
        k.addView(masseText);
        k.addView(knopf("Alle Maße löschen", v -> frage("Alle Maße löschen?", () -> {
            Daten.masse.clear();
            Daten.speichern(this);
            aktualisieren();
        })));

        // ---- Einstellungen
        k = karte();
        k.addView(ueberschrift("Einstellungen"));
        CheckBox duck = haken("Musik beim Antworten kurz leiser", Daten.ducken);
        duck.setOnCheckedChangeListener((c, an) -> {
            Daten.ducken = an;
            Daten.speichern(this);
        });
        k.addView(duck);
        CheckBox mit = haken("Mitschrieb speichern (nur auf dem Handy)", Daten.mitschrieb);
        mit.setOnCheckedChangeListener((c, an) -> {
            Daten.mitschrieb = an;
            Daten.speichern(this);
        });
        k.addView(mit);
        k.addView(knopf("Akku-Sparen für Thingol ausschalten", v -> akku()));

        // ---- Mitschrieb
        k = karte();
        k.addView(ueberschrift("Mitschrieb heute"));
        LinearLayout reihe = new LinearLayout(this);
        reihe.addView(knopf("Teilen", v -> teilen()), new LinearLayout.LayoutParams(0, -2, 1));
        reihe.addView(knopf("Löschen", v -> frage("Ganzen Mitschrieb löschen?", () -> {
            Daten.mitschriebLoeschen(this);
            aktualisieren();
        })), new LinearLayout.LayoutParams(0, -2, 1));
        k.addView(reihe);
        mitschriebText = text("", 14, GRAU);
        k.addView(mitschriebText);

        // ---- Hilfe
        k = karte();
        k.addView(ueberschrift("So fragst du"));
        k.addView(text(
                "„Thingol, merk dir Seitenteil 742“\n"
                        + "„Thingol, wie lang ist das Seitenteil?“\n"
                        + "„Thingol, Seitenteil minus 18“\n"
                        + "„Thingol, 742 geteilt durch 3“\n"
                        + "„Thingol, minus 18“ (rechnet mit dem letzten Ergebnis)\n"
                        + "„Thingol, merk dir das als Boden“\n"
                        + "„Thingol, die Hälfte von Boden“\n"
                        + "„Thingol, was hast du dir gemerkt?“\n"
                        + "„Thingol, vergiss Seitenteil“ · „vergiss alles“\n"
                        + "„Thingol, nochmal“ · „Thingol, stopp“\n"
                        + "„Thingol, wie spät?“\n\n"
                        + "Nur „Thingol“ sagen → Piep → dann fragen.\n"
                        + "Ohne Einheit = Millimeter. Zentimeter und Meter gehen auch.",
                16, TEXT));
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
        super.onPause();
    }

    void aktualisieren() {
        boolean an = HoerDienst.laeuft != null;
        status.setText(an ? HoerDienst.status : "Aus");
        startKnopf.setText(an ? "Stopp" : "Start");
        gehoert.setText(HoerDienst.zuletzt.isEmpty() ? "–" : HoerDienst.zuletzt);
        int rest = HoerDienst.kalibrierRest;
        lernKnopf.setText(rest > 0 ? "Sag jetzt „Thingol“ (noch " + rest + "×)" : "Name einlernen");

        variantenText.setText(Daten.varianten.isEmpty()
                ? "Noch nichts eingelernt (geht trotzdem, aber Einlernen macht es zuverlässiger)."
                : "Gelernt: " + String.join(", ", Daten.varianten));

        if (Daten.masse.isEmpty()) {
            masseText.setText("Noch keine.");
        } else {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Double> e : Daten.masse.entrySet()) {
                String n = e.getKey();
                sb.append(Character.toUpperCase(n.charAt(0))).append(n.substring(1))
                        .append(":  ").append(Befehle.mitEinheit(e.getValue(), 1)).append('\n');
            }
            masseText.setText(sb.toString().trim());
        }

        String m = Daten.mitschriebHeute(this);
        String[] zeilen = m.split("\n");
        List<String> letzte = new ArrayList<>();
        for (int i = zeilen.length - 1; i >= 0 && letzte.size() < 30; i--) {
            if (!zeilen[i].isEmpty()) letzte.add(zeilen[i]);
        }
        mitschriebText.setText(letzte.isEmpty() ? "Leer." : String.join("\n", letzte));
    }

    // ---------------------------------------------------------------- Aktionen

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
        startKnopf.postDelayed(this::aktualisieren, 300);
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
            Toast.makeText(this, "Erst auf Start drücken.", Toast.LENGTH_SHORT).show();
            return;
        }
        HoerDienst.kalibrierRest = HoerDienst.kalibrierRest > 0 ? 0 : 5;
        aktualisieren();
    }

    private void akku() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "Ist schon aus.", Toast.LENGTH_SHORT).show();
            return;
        }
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

    private void frage(String text, Runnable ja) {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setMessage(text)
                .setPositiveButton("Ja", (d, w) -> ja.run())
                .setNegativeButton("Nein", null)
                .show();
    }

    // ---------------------------------------------------------------- Bausteine

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(String s, int sp, int farbe) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(farbe);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private TextView ueberschrift(String s) {
        TextView t = text(s, 19, GOLD);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout karte() {
        LinearLayout k = new LinearLayout(this);
        k.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        k.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(KARTE);
        bg.setCornerRadius(dp(14));
        k.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        inhalt.addView(k, lp);
        return k;
    }

    private Button knopf(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(0xFF121417);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(GOLD);
        bg.setCornerRadius(dp(10));
        b.setBackground(bg);
        b.setOnClickListener(l);
        b.setPadding(dp(8), dp(12), dp(8), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(2), dp(8), dp(2), dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    private CheckBox haken(String s, boolean an) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        c.setTextSize(16);
        c.setTextColor(TEXT);
        c.setChecked(an);
        c.setButtonTintList(android.content.res.ColorStateList.valueOf(GOLD));
        c.setPadding(dp(4), dp(8), 0, dp(8));
        return c;
    }
}
