package de.schreiner.thingol;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Versteht die Befehle nach „Thingol …“. Ohne Android, damit es testbar ist. */
public final class Befehle {

    /** Antwort, die nur das Sprechen abbricht. */
    public static final String STILL = "";

    private final Map<String, Double> masse; // Name → Millimeter
    public Double letztes;
    public int letzteDim;
    public String letzteAntwort;
    private long loeschenBis;

    public Befehle(Map<String, Double> masse) {
        this.masse = masse;
    }

    // ---------------------------------------------------------------- Hilfen

    public static List<String> woerter(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String t = s.toLowerCase(Locale.GERMAN).replaceAll("[^a-zäöüß0-9,. ]", " ").trim();
        if (t.isEmpty()) return out;
        for (String x : t.split("\\s+")) {
            x = x.replaceAll("^[.,]+|[.,]+$", "");
            if (!x.isEmpty()) out.add(x);
        }
        return out;
    }

    private static boolean hat(List<String> w, String... k) {
        for (String x : w) for (String y : k) if (x.equals(y)) return true;
        return false;
    }

    private static int anfang(List<String> w, String... k) {
        for (int i = 0; i < w.size(); i++) for (String y : k) if (w.get(i).startsWith(y)) return i;
        return -1;
    }

    private String sag(String s) {
        letzteAntwort = s;
        return s;
    }

    private static final Set<String> FUELL = new HashSet<>(Arrays.asList(
            "das", "die", "der", "den", "dem", "des", "ein", "eine", "einen", "einem", "als", "ist", "sind",
            "war", "waren", "gleich", "beträgt", "hat", "haben", "von", "vom", "für", "fürs", "zu", "auf",
            "dir", "mir", "mal", "bitte", "noch", "ergebnis", "es", "sein", "soll", "mit", "und", "wie",
            "was", "lang", "breit", "hoch", "tief", "dick", "groß", "viel", "wieviel", "sag", "sage",
            "kurz", "eben", "doch", "jetzt", "dann", "also", "so", "ja", "hier", "nur", "rechne",
            "rechnen", "rechnet", "gibt", "ergibt", "macht", "letzte", "letztes", "aus", "weg", "maß",
            "länge", "breite", "höhe", "tiefe", "dicke", "wert"));

    // ---------------------------------------------------------------- Namen

    static final class Treffer {
        final String name;
        final int start, laenge, abstand;

        Treffer(String name, int start, int laenge, int abstand) {
            this.name = name;
            this.start = start;
            this.laenge = laenge;
            this.abstand = abstand;
        }
    }

    private static String ohneLeer(String s) {
        return s.replace(" ", "");
    }

    /** Sucht ein gemerktes Maß in den Wörtern (ab „von“, nur genau dort wenn nurDort). */
    private Treffer findeName(List<String> w, int von, boolean nurDort) {
        Treffer best = null;
        int bis = nurDort ? Math.min(von + 1, w.size()) : w.size();
        for (int s = von; s < bis; s++) {
            if (FUELL.contains(w.get(s))) continue;
            StringBuilder sb = new StringBuilder();
            for (int len = 1; len <= 4 && s + len <= w.size(); len++) {
                sb.append(w.get(s + len - 1));
                String stueck = sb.toString();
                for (String name : masse.keySet()) {
                    String n = ohneLeer(name);
                    int grenze = n.length() <= 5 ? 0 : (n.length() <= 9 ? 1 : 2);
                    int d = Weckwort.abstand(stueck, n);
                    if (d <= grenze && (best == null || d < best.abstand
                            || (d == best.abstand && len > best.laenge))) {
                        best = new Treffer(name, s, len, d);
                    }
                }
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- Rechnen

    static final class Ergebnis {
        final double wert;
        final int dim;
        final String fehler;

        Ergebnis(double wert, int dim, String fehler) {
            this.wert = wert;
            this.dim = dim;
            this.fehler = fehler;
        }
    }

    private static final class Teil {
        final boolean istOp;
        final char op;
        final double wert;
        final int dim;

        Teil(char op) {
            istOp = true;
            this.op = op;
            wert = 0;
            dim = 0;
        }

        Teil(double wert, int dim) {
            istOp = false;
            op = 0;
            this.wert = wert;
            this.dim = dim;
        }
    }

    private static char opVon(String x) {
        switch (x) {
            case "plus": case "+": case "addiert": case "dazu":
                return '+';
            case "minus": case "-": case "weniger": case "abzüglich": case "abzgl": case "abgezogen":
                return '-';
            case "mal": case "x": case "multipliziert": case "malgenommen":
                return '*';
            case "geteilt": case "durch": case "dividiert": case "/":
                return '/';
            default:
                return 0;
        }
    }

    /**
     * Rechnet die Wörter aus. null = keine Rechnung erkannt (wenn brauchtOp).
     */
    Ergebnis rechne(List<String> w, boolean brauchtOp) {
        List<Zahlen.Tok> t = Zahlen.zerlegen(w);
        List<Teil> teile = new ArrayList<>();
        boolean hatOp = false;
        boolean vonMal = false; // „Hälfte von …“, „10 Prozent von …“
        List<String> nurWoerter = new ArrayList<>();
        for (Zahlen.Tok k : t) nurWoerter.add(k.wort == null ? "#" : k.wort);

        for (int i = 0; i < t.size(); i++) {
            Zahlen.Tok k = t.get(i);
            if (k.zahl != null) {
                double v = k.zahl;
                int dim = 0;
                if (i + 1 < t.size() && t.get(i + 1).wort != null) {
                    String u = t.get(i + 1).wort;
                    switch (u) {
                        case "millimeter": case "millimetern": case "mm": case "milli":
                            dim = 1; i++; break;
                        case "zentimeter": case "zentimetern": case "cm": case "zenti":
                            v *= 10; dim = 1; i++; break;
                        case "meter": case "metern": case "m":
                            v *= 1000; dim = 1; i++; break;
                        case "prozent":
                            v /= 100; vonMal = true; i++; break;
                        default:
                            break;
                    }
                }
                teile.add(new Teil(v, dim));
                continue;
            }
            String x = k.wort;
            char op = opVon(x);
            if (op != 0) {
                Teil vorher = teile.isEmpty() ? null : teile.get(teile.size() - 1);
                if (vorher != null && vorher.istOp && vorher.op == op) continue; // „geteilt durch“
                teile.add(new Teil(op));
                hatOp = true;
                continue;
            }
            if (x.equals("von") && vonMal && !teile.isEmpty() && !teile.get(teile.size() - 1).istOp) {
                teile.add(new Teil('*'));
                hatOp = true;
                vonMal = false;
                continue;
            }
            if (x.equals("und") && !teile.isEmpty() && !teile.get(teile.size() - 1).istOp) {
                teile.add(new Teil('+'));
                continue;
            }
            if (x.equals("hälfte") || x.equals("halbe")) {
                teile.add(new Teil(0.5, 0));
                vonMal = true;
                continue;
            }
            if (x.equals("drittel")) {
                teile.add(new Teil(1.0 / 3, 0));
                vonMal = true;
                continue;
            }
            if (x.equals("viertel")) {
                teile.add(new Teil(0.25, 0));
                vonMal = true;
                continue;
            }
            if (x.equals("ergebnis") && letztes != null) {
                teile.add(new Teil(letztes, letzteDim));
                continue;
            }
            if (FUELL.contains(x)) continue;
            Treffer tr = findeName(nurWoerter, i, true);
            if (tr != null) {
                teile.add(new Teil(masse.get(tr.name), 1));
                i += tr.laenge - 1;
            }
        }

        // überflüssiges „und“ am Ende weg
        while (!teile.isEmpty() && teile.get(teile.size() - 1).istOp && teile.get(teile.size() - 1).op == '+'
                && !hatOp) teile.remove(teile.size() - 1);

        if (brauchtOp && !hatOp) return null;
        if (teile.isEmpty()) return brauchtOp ? null : new Ergebnis(0, 0, "Da fehlt die Zahl.");

        // Rechenzeichen am Anfang
        if (teile.get(0).istOp) {
            char op = teile.get(0).op;
            if (op == '*' && teile.size() > 2) {
                teile.remove(0); // „rechne mal …“
            } else if (letztes != null) {
                teile.add(0, new Teil(letztes, letzteDim)); // „minus 18“ → letztes Ergebnis minus 18
            } else {
                return new Ergebnis(0, 0, "Womit soll ich rechnen?");
            }
        }
        // Form prüfen: Zahl Op Zahl Op Zahl …
        for (int i = 0; i < teile.size(); i++) {
            boolean sollOp = i % 2 == 1;
            if (teile.get(i).istOp != sollOp) return new Ergebnis(0, 0, "Die Rechnung hab ich nicht verstanden.");
        }
        if (teile.size() % 2 == 0) return new Ergebnis(0, 0, "Da fehlt eine Zahl.");

        // Punkt vor Strich
        List<Double> werte = new ArrayList<>();
        List<Integer> dims = new ArrayList<>();
        List<Character> ops = new ArrayList<>();
        werte.add(teile.get(0).wert);
        dims.add(teile.get(0).dim);
        for (int i = 1; i < teile.size(); i += 2) {
            char op = teile.get(i).op;
            Teil b = teile.get(i + 1);
            if (op == '*' || op == '/') {
                int last = werte.size() - 1;
                if (op == '/' && b.wert == 0) return new Ergebnis(0, 0, "Durch null geht nicht.");
                werte.set(last, op == '*' ? werte.get(last) * b.wert : werte.get(last) / b.wert);
                dims.set(last, op == '*' ? dims.get(last) + b.dim : dims.get(last) - b.dim);
            } else {
                ops.add(op);
                werte.add(b.wert);
                dims.add(b.dim);
            }
        }
        double erg = werte.get(0);
        int dim = dims.get(0);
        for (int i = 0; i < ops.size(); i++) {
            erg = ops.get(i) == '+' ? erg + werte.get(i + 1) : erg - werte.get(i + 1);
            dim = Math.max(dim, dims.get(i + 1));
        }
        return new Ergebnis(erg, dim, null);
    }

    // ---------------------------------------------------------------- Ausgabe

    static String zahl(double v, int stellen) {
        double f = Math.pow(10, stellen);
        double r = Math.round(v * f) / f;
        if (r == Math.rint(r)) return String.valueOf((long) r);
        String s = String.format(Locale.GERMANY, "%." + stellen + "f", r);
        s = s.replaceAll("0+$", "");
        return s;
    }

    static String mitEinheit(double v, int dim) {
        if (dim == 1) return zahl(v, 1) + " Millimeter";
        if (dim == 2) return zahl(v / 1e6, 3) + " Quadratmeter";
        if (dim == 3) return zahl(v / 1e9, 4) + " Kubikmeter";
        return zahl(v, 2);
    }

    private static String gross(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ---------------------------------------------------------------- Befehle

    /**
     * Verarbeitet einen Befehl (Wörter nach dem Weckwort).
     * @return Satz zum Vorlesen, STILL = nur Sprechen stoppen, null = nichts tun
     */
    public String verarbeite(List<String> w, long jetzt, Calendar zeit) {
        if (w.isEmpty()) return null;
        String satz = String.join(" ", w);

        if (w.size() <= 3 && hat(w, "stopp", "stop", "ruhe", "still", "danke", "passt", "egal", "nichts", "schon")) {
            return STILL;
        }

        if (loeschenBis > jetzt) {
            loeschenBis = 0;
            if (hat(w, "ja", "jawohl", "genau", "sicher", "jep")) {
                masse.clear();
                return sag("Alle Maße gelöscht.");
            }
            if (hat(w, "nein", "abbrechen", "nö")) return sag("Okay, nichts gelöscht.");
        }

        if (anfang(w, "wiederhol") >= 0 || hat(w, "nochmal") || satz.contains("noch mal") || satz.contains("wie bitte")) {
            return letzteAntwort != null ? letzteAntwort : "Ich hab noch nichts gesagt.";
        }

        if (satz.contains("wie spät") || hat(w, "uhrzeit")) {
            return sag("Es ist " + zeit.get(Calendar.HOUR_OF_DAY) + " Uhr " + zeit.get(Calendar.MINUTE) + ".");
        }

        if (anfang(w, "vergiss", "vergess", "lösch", "entfern") >= 0) {
            if (hat(w, "alles", "alle")) {
                if (masse.isEmpty()) return sag("Da ist nichts gemerkt.");
                loeschenBis = jetzt + 15000;
                return sag("Wirklich alle Maße löschen? Sag: Thingol, ja.");
            }
            Treffer t = findeName(w, 0, false);
            if (t != null) {
                masse.remove(t.name);
                return sag(gross(t.name) + " gelöscht.");
            }
            return sag("Das Maß kenne ich nicht.");
        }

        int m = anfang(w, "merk", "speicher", "notier", "schreib");
        if (m >= 0) return merken(w.subList(m + 1, w.size()));

        if (hat(w, "liste", "aufzählen", "auflisten") || satz.contains("alle maße") || satz.contains("gemerkt")
                || satz.contains("was weißt du")) {
            if (masse.isEmpty()) return sag("Ich hab mir noch nichts gemerkt.");
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Double> e : masse.entrySet()) {
                sb.append(gross(e.getKey())).append(": ").append(mitEinheit(e.getValue(), 1)).append(". ");
            }
            return sag(sb.toString().trim());
        }

        if (anfang(w, "zusammenfass") >= 0 || satz.contains("was hab ich") || satz.contains("was habe ich")) {
            return sag("Zusammenfassen kann ich offline nicht. Der Mitschrieb liegt in der App.");
        }

        Ergebnis e = rechne(w, true);
        if (e != null) {
            if (e.fehler != null) return sag(e.fehler);
            letztes = e.wert;
            letzteDim = e.dim;
            return sag(mitEinheit(e.wert, e.dim) + ".");
        }

        Treffer t = findeName(w, 0, false);
        if (t != null) return sag(gross(t.name) + ": " + mitEinheit(masse.get(t.name), 1) + ".");

        if (hat(w, "ergebnis") && letztes != null) {
            return sag("Das letzte Ergebnis war " + mitEinheit(letztes, letzteDim) + ".");
        }

        return sag("Hab ich nicht verstanden.");
    }

    private String merken(List<String> r) {
        // Wo fängt die Zahl an?
        int k = -1;
        for (int i = 0; i < r.size(); i++) {
            String x = r.get(i);
            if ((x.equals("ein") || x.equals("eine") || x.equals("einen")) && i + 1 < r.size()
                    && Zahlen.wort(r.get(i + 1)) == null) continue; // Artikel, keine Zahl
            if (Zahlen.wort(x) != null) {
                k = i;
                break;
            }
        }
        double wert;
        List<String> namensTeil;
        if (k >= 0) {
            Ergebnis e = rechne(r.subList(k, r.size()), false);
            if (e == null || e.fehler != null) return sag("Die Zahl hab ich nicht verstanden.");
            if (e.dim > 1) return sag("Ich merke mir nur Längen.");
            wert = e.wert;
            namensTeil = r.subList(0, k);
        } else if (hat(r, "ergebnis", "das", "es") && letztes != null) {
            wert = letztes;
            namensTeil = r;
        } else {
            return sag("Sag zum Beispiel: Thingol, merk dir Seitenteil 742.");
        }

        List<String> name = new ArrayList<>();
        for (String x : namensTeil) if (!FUELL.contains(x)) name.add(x);
        if (name.isEmpty()) {
            for (String x : namensTeil) {
                if (!Arrays.asList("das", "die", "der", "den", "dem", "dir", "mir", "mal", "als", "ist", "bitte")
                        .contains(x)) name.add(x);
            }
        }
        if (name.isEmpty()) return sag("Wie heißt das Maß? Sag zum Beispiel: merk dir Seitenteil 742.");
        String n = String.join(" ", name);

        // gibt es den Namen schon (ähnlich geschrieben)? → überschreiben
        Treffer t = findeName(name, 0, true);
        boolean neu = true;
        if (t != null && t.laenge == name.size()) {
            n = t.name;
            neu = false;
        }
        masse.put(n, wert);
        return sag(gross(n) + (neu ? ": " : " geändert: ") + mitEinheit(wert, 1) + ".");
    }
}
