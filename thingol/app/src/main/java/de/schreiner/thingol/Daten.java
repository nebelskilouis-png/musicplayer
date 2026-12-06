package de.schreiner.thingol;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Gemerkte Maße, gelernte Namens-Varianten, Einstellungen, Mitschrieb. */
final class Daten {
    private Daten() {}

    static final Map<String, Double> masse = new LinkedHashMap<>();
    static final List<String> varianten = new ArrayList<>();
    static boolean ducken = true;
    static boolean mitschrieb = true;
    private static boolean geladen;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("thingol", Context.MODE_PRIVATE);
    }

    static synchronized void laden(Context c) {
        if (geladen) return;
        geladen = true;
        SharedPreferences p = prefs(c);
        ducken = p.getBoolean("ducken", true);
        mitschrieb = p.getBoolean("mitschrieb", true);
        try {
            JSONArray a = new JSONArray(p.getString("masse", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONArray e = a.getJSONArray(i);
                masse.put(e.getString(0), e.getDouble(1));
            }
            JSONArray v = new JSONArray(p.getString("varianten", "[]"));
            for (int i = 0; i < v.length(); i++) varianten.add(v.getString(i));
        } catch (Exception ignored) {
        }
    }

    static synchronized void speichern(Context c) {
        try {
            JSONArray a = new JSONArray();
            for (Map.Entry<String, Double> e : masse.entrySet()) {
                JSONArray x = new JSONArray();
                x.put(e.getKey());
                x.put(e.getValue().doubleValue());
                a.put(x);
            }
            JSONArray v = new JSONArray();
            for (String s : varianten) v.put(s);
            prefs(c).edit()
                    .putString("masse", a.toString())
                    .putString("varianten", v.toString())
                    .putBoolean("ducken", ducken)
                    .putBoolean("mitschrieb", mitschrieb)
                    .apply();
        } catch (Exception ignored) {
        }
    }

    static synchronized void varianteHinzu(Context c, String v) {
        if (!varianten.contains(v)) varianten.add(v);
        speichern(c);
    }

    // ---------------------------------------------------------------- Mitschrieb

    private static File heute(Context c) {
        File dir = new File(c.getFilesDir(), "mitschrieb");
        dir.mkdirs();
        String tag = new SimpleDateFormat("yyyy-MM-dd", Locale.GERMANY).format(new Date());
        return new File(dir, tag + ".txt");
    }

    static void mitschreiben(Context c, String text) {
        if (!mitschrieb) return;
        String zeit = new SimpleDateFormat("HH:mm", Locale.GERMANY).format(new Date());
        try (FileOutputStream o = new FileOutputStream(heute(c), true)) {
            o.write((zeit + "  " + text + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    static String mitschriebHeute(Context c) {
        File f = heute(c);
        if (!f.exists()) return "";
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    static void mitschriebLoeschen(Context c) {
        File dir = new File(c.getFilesDir(), "mitschrieb");
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }
}
