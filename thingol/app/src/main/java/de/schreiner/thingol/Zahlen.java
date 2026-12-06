package de.schreiner.thingol;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Deutsche Zahlwörter (so wie Vosk sie ausgibt) in Zahlen umwandeln. */
public final class Zahlen {
    private Zahlen() {}

    private static final Map<String, Integer> EINER = new HashMap<>();
    private static final Map<String, Integer> ZEHNER = new HashMap<>();

    static {
        String[] e = {"null", "eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun",
                "zehn", "elf", "zwölf", "dreizehn", "vierzehn", "fünfzehn", "sechzehn", "siebzehn",
                "achtzehn", "neunzehn"};
        for (int i = 0; i < e.length; i++) EINER.put(e[i], i);
        EINER.put("ein", 1);
        EINER.put("eine", 1);
        EINER.put("zwo", 2);
        String[] z = {"zwanzig", "dreißig", "vierzig", "fünfzig", "sechzig", "siebzig", "achtzig", "neunzig"};
        for (int i = 0; i < z.length; i++) ZEHNER.put(z[i], (i + 2) * 10);
        ZEHNER.put("dreissig", 30);
    }

    /** Ein Wort oder eine Ziffernfolge → Token. */
    public static final class Tok {
        public final String wort;   // gesetzt, wenn keine Zahl
        public final Double zahl;   // gesetzt, wenn Zahl

        Tok(String wort, Double zahl) {
            this.wort = wort;
            this.zahl = zahl;
        }

        @Override
        public String toString() {
            return zahl != null ? "#" + zahl : wort;
        }
    }

    private static boolean ziffern(String s) {
        return s.matches("\\d+([.,]\\d+)?");
    }

    /** Zusammengeschriebenes Zahlwort → Wert, sonst null. */
    public static Double wort(String s) {
        if (s == null || s.isEmpty()) return null;
        if (ziffern(s)) return Double.parseDouble(s.replace(',', '.'));
        if (s.equals("einhalb")) return 0.5;
        if (s.equals("anderthalb")) return 1.5;
        double plus = 0;
        if (s.endsWith("einhalb")) {
            plus = 0.5;
            s = s.substring(0, s.length() - 7);
        }
        Long v = bisMillion(s);
        return v == null ? null : v + plus;
    }

    private static Long bisMillion(String s) {
        int i = s.indexOf("tausend");
        if (i < 0) return bis999(s);
        Long l = i == 0 ? Long.valueOf(1) : bis999(s.substring(0, i));
        String r = s.substring(i + 7);
        if (r.startsWith("und")) r = r.substring(3);
        Long rv = r.isEmpty() ? Long.valueOf(0) : bis999(r);
        if (l == null || rv == null) return null;
        return l * 1000 + rv;
    }

    private static Long bis999(String s) {
        int i = s.indexOf("hundert");
        if (i < 0) return bis99(s);
        Long l;
        if (i == 0) l = 1L;
        else {
            Integer e = EINER.get(s.substring(0, i));
            l = (e != null && e >= 1) ? Long.valueOf(e) : null; // auch „zwölfhundert“
        }
        String r = s.substring(i + 7);
        if (r.startsWith("und")) r = r.substring(3);
        Long rv = r.isEmpty() ? Long.valueOf(0) : bis99(r);
        if (l == null || rv == null) return null;
        return l * 100 + rv;
    }

    private static Long bis99(String s) {
        Integer v = EINER.get(s);
        if (v != null) return (long) v;
        v = ZEHNER.get(s);
        if (v != null) return (long) v;
        int i = s.indexOf("und");
        if (i > 0) {
            Integer a = EINER.get(s.substring(0, i));
            Integer b = ZEHNER.get(s.substring(i + 3));
            if (a != null && a >= 1 && a <= 9 && b != null) return (long) (a + b);
        }
        return null;
    }

    /** Wörterliste → Tokens. Getrennt gesprochene Zahlteile werden zusammengefügt. */
    public static List<Tok> zerlegen(List<String> w) {
        List<Tok> out = new ArrayList<>();
        int n = w.size();
        int i = 0;
        while (i < n) {
            String a = w.get(i);
            if (wort(a) == null) {
                out.add(new Tok(a, null));
                i++;
                continue;
            }
            String acc = a;
            int j = i + 1;
            if (!ziffern(a)) {
                while (j < n) {
                    String b = w.get(j);
                    if (ziffern(b)) break;
                    if (b.equals("und") && j + 1 < n && !ziffern(w.get(j + 1))
                            && wort(acc + "und" + w.get(j + 1)) != null) {
                        acc = acc + "und" + w.get(j + 1);
                        j += 2;
                        continue;
                    }
                    if (wort(b) != null && !b.equals("einhalb") && wort(acc + b) != null) {
                        acc = acc + b;
                        j++;
                        continue;
                    }
                    break;
                }
            }
            double wert = wort(acc);
            // „komma fünf“, „komma zwei fünf“, „komma fünfundzwanzig“
            if (j + 1 < n && w.get(j).equals("komma")) {
                StringBuilder d = new StringBuilder();
                int k = j + 1;
                while (k < n) {
                    String b = w.get(k);
                    if (b.matches("\\d+")) {
                        d.append(b);
                        k++;
                        break;
                    }
                    Double dv = (b.equals("ein") || b.equals("eine")) ? null : wort(b);
                    if (dv == null || dv != Math.floor(dv)) break;
                    if (dv < 10) {
                        d.append(dv.longValue());
                        k++;
                        continue;
                    }
                    if (d.length() == 0) {
                        d.append(dv.longValue());
                        k++;
                    }
                    break;
                }
                if (d.length() > 0) {
                    wert += Double.parseDouble("0." + d);
                    j = k;
                }
            } else if (j < n && w.get(j).equals("einhalb")) {
                wert += 0.5;
                j++;
            }
            out.add(new Tok(null, wert));
            i = j;
        }
        return out;
    }
}
