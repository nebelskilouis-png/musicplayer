package de.schreiner.thingol;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Erkennt „Thingol“ im erkannten Text.
 * Das deutsche Sprachmodell kennt das Wort nicht und schreibt das englische TH
 * meist als s, t, d, z oder f („Singol“, „Ding Goal“, „Sing all“, „Tingel“ …).
 * Dazu kommen die Varianten, die beim Einlernen gesammelt wurden.
 */
public final class Weckwort {
    private Weckwort() {}

    private static final Pattern MUSTER = Pattern.compile(
            "^(th|t|d|s|z|ts|tz|f)h?(i|ie|ih|ü|y|e)n+(g|k|ck|n)*e?(o|oa|oh|oo|u|uh|a|ou|au|e)h?(l|ll|ld|lt)$");

    /** Abstand (0 = perfekt) oder -1, wenn das Stück nicht passt. */
    static int passt(String stueck, List<String> varianten) {
        int best = -1;
        if (stueck.equals("thingol")) return 0;
        if (MUSTER.matcher(stueck).matches()) best = 1;
        if (varianten != null) {
            for (String v : varianten) {
                int grenze = v.length() <= 4 ? 0 : (v.length() < 8 ? 1 : 2);
                int d = abstand(stueck, v);
                if (d <= grenze && (best < 0 || d < best)) best = d;
            }
        }
        return best;
    }

    /**
     * Sucht das Weckwort. Gibt den Index des ersten Wortes NACH dem Weckwort zurück,
     * oder -1, wenn es nicht vorkommt.
     */
    public static int finde(List<String> w, List<String> varianten) {
        for (int s = 0; s < w.size(); s++) {
            int ende = -1;
            int bester = Integer.MAX_VALUE;
            StringBuilder sb = new StringBuilder();
            for (int len = 1; len <= 3 && s + len <= w.size(); len++) {
                sb.append(w.get(s + len - 1));
                int d = passt(sb.toString(), varianten);
                if (d >= 0 && d <= bester) {
                    bester = d;
                    ende = s + len;
                }
            }
            if (ende >= 0) return ende;
        }
        return -1;
    }

    static int abstand(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int k = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + k);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
