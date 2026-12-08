package de.schreiner.tresor;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaDataSource;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Verschlüsselter Speicher: Alben + Bilder (AES-256-GCM, Schlüssel im Android-Keystore). */
public class Vault {

    public static class Img {
        public String id, name, mime;
        public long added, taken;
        public int rot;
        /** Video: Dauer in ms, Anzeigegröße (schon gedreht) */
        public boolean video;
        public long dur;
        public int vw, vh;
        /** Speicherort der Bilddatei: "" = Handy, sonst UUID der Speicherkarte */
        public String loc = "";
    }

    public static class Album {
        public String id, name, cover;
        public long created, modified;
        /** eigene Sortierung des Albums, -1 = Standard aus Einstellungen */
        public int sort = -1;
        /** Speicherort für neue Dateien dieses Albums */
        public String loc = "";
        public final ArrayList<Img> images = new ArrayList<>();
    }

    private static Vault inst;

    public static synchronized Vault get(Context c) {
        if (inst == null) inst = new Vault(c.getApplicationContext());
        return inst;
    }

    private final SecureRandom rnd = new SecureRandom();
    private final File dir;
    private final Context ctx;
    private final Map<String, File> volDirs = new HashMap<>();
    private long volScan = 0;
    private final SecretKey dataKey;
    public final ArrayList<Album> albums = new ArrayList<>();

    private Vault(Context c) {
        ctx = c;
        dir = new File(c.getFilesDir(), "vault");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        try {
            dataKey = loadDataKey(c);
            load();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---------- Schlüssel ----------

    private SecretKey loadDataKey(Context c) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        String alias = "tresor_master";
        if (!ks.containsAlias(alias)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            kg.generateKey();
        }
        SecretKey master = (SecretKey) ks.getKey(alias, null);
        SharedPreferences p = c.getSharedPreferences("vault", Context.MODE_PRIVATE);
        String w = p.getString("dk", null);
        if (w == null) {
            byte[] raw = new byte[32];
            rnd.nextBytes(raw);
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.ENCRYPT_MODE, master);
            byte[] ct = ci.doFinal(raw);
            byte[] iv = ci.getIV();
            p.edit().putString("dk", b64(iv) + ":" + b64(ct)).commit();
            return new SecretKeySpec(raw, "AES");
        }
        String[] parts = w.split(":");
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.DECRYPT_MODE, master, new GCMParameterSpec(128, unb64(parts[0])));
        return new SecretKeySpec(ci.doFinal(unb64(parts[1])), "AES");
    }

    private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.NO_WRAP); }
    private static byte[] unb64(String s) { return Base64.decode(s, Base64.NO_WRAP); }

    public byte[] enc(byte[] plain) throws GeneralSecurityException {
        byte[] iv = new byte[12];
        rnd.nextBytes(iv);
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.ENCRYPT_MODE, dataKey, new GCMParameterSpec(128, iv));
        byte[] ct = ci.doFinal(plain);
        byte[] out = new byte[12 + ct.length];
        System.arraycopy(iv, 0, out, 0, 12);
        System.arraycopy(ct, 0, out, 12, ct.length);
        return out;
    }

    public byte[] dec(byte[] data) throws GeneralSecurityException {
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.DECRYPT_MODE, dataKey, new GCMParameterSpec(128, data, 0, 12));
        return ci.doFinal(data, 12, data.length - 12);
    }

    // ---------- Dateien ----------

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private static byte[] readFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) { return readAll(in); }
    }

    private static void writeFile(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            os.write(data);
            os.getFD().sync();
        }
        if (!tmp.renameTo(f)) throw new IOException("rename failed");
    }

    private File imgFile(Img i) { return new File(dirFor(i.loc), i.id + ".img"); }

    // ---------- Speicherorte (Handy / Speicherkarte) ----------

    public static class Vol {
        public String uuid, label;
        public File dir;
        public boolean removable;
    }

    /** Handy-Speicher + eingesteckte Speicherkarten (App-eigener Ordner, keine Berechtigung nötig). */
    public synchronized List<Vol> volumes() {
        ArrayList<Vol> l = new ArrayList<>();
        Vol in = new Vol();
        in.uuid = "";
        in.label = "Handy-Speicher";
        in.dir = dir;
        l.add(in);
        try {
            File[] ext = ctx.getExternalFilesDirs(null);
            StorageManager sm = ctx.getSystemService(StorageManager.class);
            for (File f : ext) {
                if (f == null || sm == null) continue;
                try {
                    if (!Environment.isExternalStorageRemovable(f)) continue;
                    if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(f))) continue;
                    StorageVolume v = sm.getStorageVolume(f);
                    if (v == null || v.getUuid() == null) continue;
                    Vol x = new Vol();
                    x.uuid = v.getUuid();
                    x.label = v.getDescription(ctx);
                    if (x.label == null || x.label.isEmpty()) x.label = "Speicherkarte";
                    x.dir = new File(f, "vault");
                    //noinspection ResultOfMethodCallIgnored
                    x.dir.mkdirs();
                    x.removable = true;
                    l.add(x);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        volDirs.clear();
        for (Vol v : l) if (!v.uuid.isEmpty()) volDirs.put(v.uuid, v.dir);
        volScan = System.currentTimeMillis();
        return l;
    }

    public static String norm(String loc) { return loc == null ? "" : loc; }

    /** Ordner für einen Speicherort. Fehlt die Karte, zeigt der Pfad ins Leere (Lesen schlägt dann fehl). */
    public synchronized File dirFor(String loc) {
        loc = norm(loc);
        if (loc.isEmpty()) return dir;
        File f = volDirs.get(loc);
        if (f == null && System.currentTimeMillis() - volScan > 3000) {
            volumes();
            f = volDirs.get(loc);
        }
        return f != null ? f : new File("/storage/" + loc + "/Android/data/fehlt");
    }

    public boolean locAvailable(String loc) {
        loc = norm(loc);
        if (loc.isEmpty()) return true;
        dirFor(loc);
        synchronized (this) { return volDirs.containsKey(loc); }
    }

    public long fileSize(Img i) { return imgFile(i).length(); }

    /**
     * Kopiert die Bilddatei an den neuen Ort und prüft sie. Die alte Datei bleibt bestehen –
     * erst nachdem die Metadaten gespeichert sind, darf sie gelöscht werden (Rückgabe).
     */
    public File copyTo(Img i, String loc) throws IOException {
        File src = imgFile(i);
        if (!src.exists()) throw new IOException("Quelle fehlt");
        File dstDir = dirFor(loc);
        //noinspection ResultOfMethodCallIgnored
        dstDir.mkdirs();
        File dst = new File(dstDir, i.id + ".img");
        File tmp = new File(dstDir, i.id + ".mvtmp");
        try (FileInputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(tmp)) {
            copyStream(in, out);
            out.getFD().sync();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (tmp.length() != src.length()) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Größe stimmt nicht");
        }
        if (!tmp.renameTo(dst)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("rename failed");
        }
        return src;
    }
    private File thumbFile(Img i) { return new File(dir, i.id + ".thm"); }

    public byte[] readImage(Img i) throws Exception { return dec(readFile(imgFile(i))); }
    public byte[] readThumb(Img i) throws Exception { return dec(readFile(thumbFile(i))); }

    public static String newId() {
        return Long.toHexString(System.currentTimeMillis()) + Long.toHexString(new SecureRandom().nextLong() & 0xffffffffffffL);
    }

    /** Schreibt Bild + Vorschau verschlüsselt. Fügt es noch nicht in ein Album ein. */
    public Img storeImage(byte[] data, byte[] thumb, String name, String mime, long taken, int rot, long added) throws Exception {
        return storeImage(data, thumb, name, mime, taken, rot, added, "");
    }

    public Img storeImage(byte[] data, byte[] thumb, String name, String mime, long taken, int rot, long added, String loc) throws Exception {
        Img i = new Img();
        i.loc = norm(loc);
        i.id = newId();
        i.name = name == null ? (i.id + ".jpg") : name;
        i.mime = mime == null ? "image/jpeg" : mime;
        i.taken = taken;
        i.rot = rot;
        i.added = added;
        //noinspection ResultOfMethodCallIgnored
        dirFor(i.loc).mkdirs();
        writeFile(imgFile(i), enc(data));
        writeFile(thumbFile(i), enc(thumb));
        return i;
    }

    // ---------- Metadaten ----------

    private void load() throws Exception {
        albums.clear();
        File f = new File(dir, "meta.bin");
        if (!f.exists()) return;
        JSONObject o = new JSONObject(new String(dec(readFile(f)), StandardCharsets.UTF_8));
        JSONArray a = o.getJSONArray("albums");
        for (int k = 0; k < a.length(); k++) {
            JSONObject j = a.getJSONObject(k);
            Album al = new Album();
            al.id = j.getString("id");
            al.name = j.getString("name");
            al.cover = j.has("cover") ? j.getString("cover") : null;
            al.created = j.optLong("created");
            al.modified = j.optLong("modified");
            al.sort = j.optInt("sort", -1);
            al.loc = j.optString("loc", "");
            JSONArray im = j.getJSONArray("images");
            for (int x = 0; x < im.length(); x++) {
                JSONObject q = im.getJSONObject(x);
                Img i = new Img();
                i.id = q.getString("id");
                i.name = q.optString("name", i.id + ".jpg");
                i.mime = q.optString("mime", "image/jpeg");
                i.added = q.optLong("added");
                i.taken = q.optLong("taken");
                i.rot = q.optInt("rot");
                i.video = q.optBoolean("video", false);
                i.dur = q.optLong("dur");
                i.vw = q.optInt("vw");
                i.vh = q.optInt("vh");
                i.loc = q.optString("loc", "");
                al.images.add(i);
            }
            // ältere Tresor-Version: eigene Reihenfolge = neueste oben
            if (!j.has("sort")) al.images.sort(Comparator.comparingLong((Img i) -> i.added)
                    .thenComparingLong(i -> i.taken).reversed());
            albums.add(al);
        }
    }

    public synchronized void save() {
        try {
            JSONArray a = new JSONArray();
            for (Album al : albums) {
                JSONObject j = new JSONObject();
                j.put("id", al.id);
                j.put("name", al.name);
                if (al.cover != null) j.put("cover", al.cover);
                j.put("created", al.created);
                j.put("modified", al.modified);
                j.put("sort", al.sort);
                if (!norm(al.loc).isEmpty()) j.put("loc", al.loc);
                JSONArray im = new JSONArray();
                for (Img i : al.images) {
                    JSONObject q = new JSONObject();
                    q.put("id", i.id);
                    q.put("name", i.name);
                    q.put("mime", i.mime);
                    q.put("added", i.added);
                    q.put("taken", i.taken);
                    q.put("rot", i.rot);
                    if (!norm(i.loc).isEmpty()) q.put("loc", i.loc);
                    if (i.video) {
                        q.put("video", true);
                        q.put("dur", i.dur);
                        q.put("vw", i.vw);
                        q.put("vh", i.vh);
                    }
                    im.put(q);
                }
                j.put("images", im);
                a.put(j);
            }
            JSONObject o = new JSONObject();
            o.put("albums", a);
            writeFile(new File(dir, "meta.bin"), enc(o.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---------- Alben ----------

    public Album createAlbum(String name) {
        Album a = new Album();
        a.id = newId();
        a.name = name;
        a.created = a.modified = System.currentTimeMillis();
        albums.add(a);
        save();
        return a;
    }

    public void deleteAlbum(Album a) {
        for (Img i : a.images) deleteFiles(i);
        albums.remove(a);
        save();
    }

    private void deleteFiles(Img i) {
        //noinspection ResultOfMethodCallIgnored
        imgFile(i).delete();
        //noinspection ResultOfMethodCallIgnored
        thumbFile(i).delete();
    }

    /** Neue Bilder kommen nach oben (in eigener Reihenfolge). */
    public void addImages(Album a, Collection<Img> imgs) {
        ArrayList<Img> l = new ArrayList<>(imgs);
        l.sort(Comparator.comparingLong((Img i) -> i.taken).reversed());
        a.images.addAll(0, l);
        a.modified = System.currentTimeMillis();
        save();
    }

    public void removeImages(Album a, Collection<Img> imgs) {
        for (Img i : imgs) {
            a.images.remove(i);
            if (i.id.equals(a.cover)) a.cover = null;
            deleteFiles(i);
        }
        a.modified = System.currentTimeMillis();
        save();
    }

    // ---------- Videos (AES-CTR, stückweise lesbar zum Vorspulen) ----------

    private static final byte[] VMAGIC = {'T', 'V', '1'};
    private static final int VHEAD = 3 + 16;

    private static byte[] ivFor(byte[] base, long block) {
        byte[] iv = Arrays.copyOf(base, 16);
        for (int k = 15; k >= 8; k--) {
            iv[k] = (byte) (block & 0xff);
            block >>>= 8;
        }
        return iv;
    }

    /** Video verschlüsselt speichern (Stream, kein Laden in den Speicher). */
    public Img storeVideo(InputStream in, byte[] thumb, String name, String mime, long taken, long dur,
                          int w, int h, long added) throws Exception {
        return storeVideo(in, thumb, name, mime, taken, dur, w, h, added, "");
    }

    public Img storeVideo(InputStream in, byte[] thumb, String name, String mime, long taken, long dur,
                          int w, int h, long added, String loc) throws Exception {
        Img i = new Img();
        i.loc = norm(loc);
        i.id = newId();
        i.name = name == null ? (i.id + ".mp4") : name;
        i.mime = mime == null ? "video/mp4" : mime;
        i.taken = taken;
        i.added = added;
        i.video = true;
        i.dur = dur;
        i.vw = w;
        i.vh = h;
        byte[] base = new byte[16];
        rnd.nextBytes(base);
        for (int k = 8; k < 16; k++) base[k] = 0;
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, dataKey, new IvParameterSpec(base));
        File vdir = dirFor(i.loc);
        //noinspection ResultOfMethodCallIgnored
        vdir.mkdirs();
        File tmp = new File(vdir, i.id + ".vtmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            fo.write(VMAGIC);
            fo.write(base);
            CipherOutputStream co = new CipherOutputStream(fo, c);
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) co.write(buf, 0, n);
            co.flush();
            co.close();
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(imgFile(i))) throw new IOException("rename failed");
        writeFile(thumbFile(i), enc(thumb));
        return i;
    }

    /** Entschlüsselter Stream des ganzen Videos (für Export). */
    public InputStream openVideoStream(Img i) throws Exception {
        FileInputStream fi = new FileInputStream(imgFile(i));
        byte[] h = new byte[VHEAD];
        int r = 0;
        while (r < VHEAD) {
            int n = fi.read(h, r, VHEAD - r);
            if (n < 0) throw new IOException("short");
            r += n;
        }
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(Cipher.DECRYPT_MODE, dataKey, new IvParameterSpec(Arrays.copyOfRange(h, 3, VHEAD)));
        return new CipherInputStream(fi, c);
    }

    public static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[256 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    public VideoSource openVideo(Img i) throws Exception { return new VideoSource(imgFile(i), dataKey); }

    /** Für MediaPlayer: entschlüsselt nur den gerade gebrauchten Teil. */
    public static class VideoSource extends MediaDataSource {
        private final RandomAccessFile raf;
        private final byte[] base;
        private final long size;
        private final SecretKey key;
        private final Cipher c;

        VideoSource(File f, SecretKey key) throws Exception {
            raf = new RandomAccessFile(f, "r");
            byte[] h = new byte[VHEAD];
            raf.readFully(h);
            base = Arrays.copyOfRange(h, 3, VHEAD);
            size = raf.length() - VHEAD;
            this.key = key;
            c = Cipher.getInstance("AES/CTR/NoPadding");
        }

        @Override
        public synchronized int readAt(long pos, byte[] buf, int off, int len) throws IOException {
            if (pos >= size) return -1;
            if (len <= 0) return 0;
            int n = (int) Math.min(len, size - pos);
            long block = pos / 16;
            int skip = (int) (pos % 16);
            byte[] ct = new byte[n + skip];
            raf.seek(VHEAD + block * 16);
            raf.readFully(ct);
            try {
                c.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(ivFor(base, block)));
                byte[] pt = c.doFinal(ct);
                System.arraycopy(pt, skip, buf, off, n);
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
            return n;
        }

        @Override
        public long getSize() { return size; }

        @Override
        public synchronized void close() throws IOException { raf.close(); }
    }

    /** Legt eine Kopie (neue Dateien) an. Noch in keinem Album. Läuft im Hintergrund. */
    public Img duplicate(Img i) throws IOException { return duplicate(i, i.loc); }

    public Img duplicate(Img i, String loc) throws IOException {
        Img c = new Img();
        c.loc = norm(loc);
        c.id = newId();
        c.name = i.name;
        c.mime = i.mime;
        c.taken = i.taken;
        c.rot = i.rot;
        c.added = System.currentTimeMillis();
        c.video = i.video;
        c.dur = i.dur;
        c.vw = i.vw;
        c.vh = i.vh;
        //noinspection ResultOfMethodCallIgnored
        dirFor(c.loc).mkdirs();
        Files.copy(imgFile(i).toPath(), imgFile(c).toPath());
        Files.copy(thumbFile(i).toPath(), thumbFile(c).toPath());
        return c;
    }

    public void moveImages(Album from, Album to, Collection<Img> imgs) {
        for (Img i : imgs) {
            from.images.remove(i);
            if (i.id.equals(from.cover)) from.cover = null;
            to.images.add(0, i);
        }
        from.modified = to.modified = System.currentTimeMillis();
        save();
    }

    // ---------- Sortierung ----------

    public static final String[] IMG_SORTS = {
            "Neueste zuerst (hinzugefügt)",
            "Älteste zuerst (hinzugefügt)",
            "Aufnahmedatum: neueste zuerst",
            "Aufnahmedatum: älteste zuerst",
            "Eigene Reihenfolge (verschiebbar)"};

    public static final String[] ALBUM_SORTS = {
            "Neueste zuerst",
            "Älteste zuerst",
            "Name A–Z",
            "Zuletzt geändert",
            "Eigene Reihenfolge (verschiebbar)"};

    public static List<Img> sorted(Album a, int mode) {
        ArrayList<Img> l = new ArrayList<>(a.images);
        Comparator<Img> byAdded = Comparator.comparingLong((Img i) -> i.added).thenComparingLong(i -> i.taken);
        Comparator<Img> byTaken = Comparator.comparingLong((Img i) -> i.taken).thenComparingLong(i -> i.added);
        switch (mode) {
            case 1: l.sort(byAdded); break;
            case 2: l.sort(byTaken.reversed()); break;
            case 3: l.sort(byTaken); break;
            case 4: break;
            default: l.sort(byAdded.reversed());
        }
        return l;
    }

    public List<Album> sortedAlbums(int mode) {
        ArrayList<Album> l = new ArrayList<>(albums);
        switch (mode) {
            case 1: l.sort(Comparator.comparingLong((Album x) -> x.created)); break;
            case 2: l.sort(Comparator.comparing((Album x) -> x.name.toLowerCase(Locale.ROOT))); break;
            case 3: l.sort(Comparator.comparingLong((Album x) -> x.modified).reversed()); break;
            case 4: break;
            default: l.sort(Comparator.comparingLong((Album x) -> x.created).reversed());
        }
        return l;
    }

    /** Eigenes Cover oder – falls keins gesetzt – das aktuell erste Bild. */
    public static Img coverOf(Album a, int imgSort) {
        if (a.cover != null) {
            for (Img i : a.images) if (i.id.equals(a.cover)) return i;
        }
        List<Img> l = sorted(a, imgSort);
        return l.isEmpty() ? null : l.get(0);
    }

    public static int sortOf(Album a, int global) { return a.sort >= 0 ? a.sort : global; }

    public void setImageOrder(Album a, List<Img> order) {
        a.images.clear();
        a.images.addAll(order);
        a.sort = 4;
        save();
    }

    public void setAlbumOrder(List<Album> order) {
        albums.clear();
        albums.addAll(order);
        save();
    }

    /** Dreht ein Bild um 90° im Uhrzeigersinn (Vorschau wird neu gespeichert). */
    public synchronized void rotateThumb(Img i) throws Exception {
        byte[] t = readThumb(i);
        Bitmap bm = BitmapFactory.decodeByteArray(t, 0, t.length);
        if (bm == null) return;
        Bitmap r = rotate(bm, 90);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        r.compress(Bitmap.CompressFormat.JPEG, 88, bo);
        r.recycle();
        writeFile(thumbFile(i), enc(bo.toByteArray()));
    }

    public void rotateImage(Img i) throws Exception {
        rotateThumb(i);
        i.rot = (i.rot + 90) % 360;
        save();
    }

    public static Bitmap rotateCopy(Bitmap bm, int deg) {
        if (bm == null) return null;
        Matrix m = new Matrix();
        m.postRotate(deg);
        return Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
    }

    // ---------- Bild-Helfer ----------

    public static Bitmap decodeSampled(byte[] b, int maxSide) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int s = 1;
        while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = s;
        return BitmapFactory.decodeByteArray(b, 0, b.length, o2);
    }

    public static Bitmap rotate(Bitmap bm, int deg) {
        if (bm == null || deg == 0) return bm;
        Matrix m = new Matrix();
        m.postRotate(deg);
        Bitmap r = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
        if (r != bm) bm.recycle();
        return r;
    }

    public static int exifRotation(byte[] b) {
        try {
            ExifInterface e = new ExifInterface(new ByteArrayInputStream(b));
            switch (e.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (Exception ignored) {
            return 0;
        }
    }
}
