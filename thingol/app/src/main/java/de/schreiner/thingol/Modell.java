package de.schreiner.thingol;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Kopiert das deutsche Vosk-Sprachmodell aus der App in den App-Speicher (einmal pro Update). */
final class Modell {
    private Modell() {}

    static File bereitstellen(Context c) throws Exception {
        File ziel = new File(c.getFilesDir(), "model-de");
        File marke = new File(ziel, ".fertig");
        String version = String.valueOf(
                c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime);
        if (marke.exists()) {
            String alt = new String(Files.readAllBytes(marke.toPath()), StandardCharsets.UTF_8);
            if (alt.equals(version)) return ziel;
        }
        AssetManager am = c.getAssets();
        String[] inhalt = am.list("model-de");
        if (inhalt == null || inhalt.length == 0) throw new IOException("Sprachmodell fehlt in der App");
        loeschen(ziel);
        kopieren(am, "model-de", ziel);
        try (OutputStream o = new FileOutputStream(marke)) {
            o.write(version.getBytes(StandardCharsets.UTF_8));
        }
        return ziel;
    }

    private static void kopieren(AssetManager am, String pfad, File ziel) throws IOException {
        String[] kinder = am.list(pfad);
        if (kinder != null && kinder.length > 0) {
            ziel.mkdirs();
            for (String k : kinder) kopieren(am, pfad + "/" + k, new File(ziel, k));
            return;
        }
        ziel.getParentFile().mkdirs();
        try (InputStream in = am.open(pfad); OutputStream out = new FileOutputStream(ziel)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void loeschen(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File x : k) loeschen(x);
        f.delete();
    }
}
