package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The centred clock's depth effect. DepthService finds each picture's subject once and keeps the
 * outcome here: a small verdict file and, if the effect suits the picture, a mask of the subject.
 * Lengths are in 1080p screen pixels, the mask is half that size.
 */
final class Depth {
    private Depth() { }

    static final int W = 960, H = 540;              // mask size
    static final int CY = 330, SIZE = 330;          // the clock's usual centre and text size
    /** How much the photo is enlarged on average while it drifts (see MainActivity.startKenBurns). */
    static final float ZOOM = 1.04f;
    private static final String DIR = "depth7";      // new name = analyse everything again

    /**
     * Where the clock usually is: its vertical centre, text size, extra room between hours and minutes,
     * how far the middle of that room is off the screen's, and the centre of the date.
     */
    static final int[] PLAIN = {CY, SIZE, 0, 0, 960};

    /** What to draw for one picture: where the clock goes and the outline of what stands in front of it. */
    static final class Look {
        String src;
        private int[] place;                        // see PLAIN; for times like 9:41, then for times like 10:41

        int[] at(String time) { return Arrays.copyOfRange(place, time.length() > 4 ? 5 : 0, time.length() > 4 ? 10 : 5); }
        Bitmap mask;
    }

    static volatile Look shown;                              // for the Customize preview
    private static Typeface font;

    static synchronized Typeface font(Context c) {
        if (font == null) font = Typeface.createFromAsset(c.getAssets(), "fonts/Lato-Black.ttf");
        return font;
    }

    static boolean centred(Context c) {
        return "center".equals(Prefs.str(c, "clockPlace", "center")) && !"list".equals(Prefs.str(c, "layout", "hero")) && !"hidden".equals(Prefs.str(c, "clockStyle", "standard"));
    }

    /** "Only saved ones that suit it". */
    static boolean only(Context c) { return enabled(c) && Prefs.bool(c, "depthOnly", false); }

    static boolean enabled(Context c) { return centred(c) && Prefs.bool(c, "depth", true); }

    // ---------------------------------------------------------------- stored results

    private static File base(Context c, String src) {
        if (isSaved(c, src)) return new File(src.substring(5, src.length() - 4)); // beside the photo
        File d = new File(c.getCacheDir(), DIR);
        d.mkdirs();
        String k = src;
        if (src.startsWith("file:")) { File f = new File(src.substring(5)); k += "|" + f.length() + "|" + f.lastModified(); }
        try { k = String.format("%032x", new BigInteger(1, MessageDigest.getInstance("MD5").digest(k.getBytes(StandardCharsets.UTF_8)))); }
        catch (Exception e) { k = Integer.toHexString(k.hashCode()); }
        return new File(d, k);
    }

    private static File verdict(Context c, String src) { return new File(base(c, src) + ".txt"); }
    private static File mask(Context c, String src) { return new File(base(c, src) + ".png"); }

    /** Has this picture been analysed? */
    static boolean known(Context c, String src) { long n = verdict(c, src).length(); return n > 0 && n != 3; } // 3: "try"

    /** Has it been analysed, and does the effect suit it? */
    static boolean suits(Context c, String src) { return mask(c, src).exists() && known(c, src) && !note(c, src, ".gone").exists(); }

    /** Does the effect suit it, and have you not excluded it? */
    static boolean usable(Context c, String src) { return suits(c, src) && !excluded(c, src); }

    static void write(Context c, String src, String text) throws java.io.IOException {
        Files.write(verdict(c, src).toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    /** Note each try beforehand, so a picture that crashes the analysis twice is left alone. */
    static void begin(Context c, String src) throws java.io.IOException {
        write(c, src, verdict(c, src).length() == 3 ? "no" : "try");
        File[] all = verdict(c, src).getParentFile().listFiles();
        if (all == null || all.length < 1200) return; // tiny files; drop the oldest half now and then
        Arrays.sort(all, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < all.length / 2; i++) all[i].delete();
    }

    static void save(Context c, String src, byte[] m, int[] place) throws java.io.IOException {
        int[] px = new int[W * H];
        for (int i = 0; i < px.length; i++) px[i] = (m[i] & 255) << 24;
        Bitmap b = Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888);
        try (FileOutputStream f = new FileOutputStream(mask(c, src))) { b.compress(Bitmap.CompressFormat.PNG, 100, f); }
        StringBuilder v = new StringBuilder();
        for (int n : place) v.append(v.length() == 0 ? "" : " ").append(n);
        write(c, src, v.toString());
    }

    /** The look for a picture the effect suits, or null. Not for the main thread. */
    static Look load(Context c, String src) {
        try {
            if (!suits(c, src)) return null;
            String[] v = new String(Files.readAllBytes(verdict(c, src).toPath()), StandardCharsets.UTF_8).trim().split(" ");
            if (v.length != 2 && v.length != 4 && v.length != 10) return null;
            Bitmap m = BitmapFactory.decodeFile(mask(c, src).getPath());
            if (m == null) return null;
            Look l = new Look();
            l.src = src;
            l.place = new int[10];
            for (int i = 0; i < 10; i++) {
                if (v.length == 10) l.place[i] = Integer.parseInt(v[i]);
                else l.place[i] = i % 5 < 2 ? Integer.parseInt(v[(i / 5 * 2 + i % 5) % v.length]) : PLAIN[i % 5]; // saved before 3.26
            }
            l.mask = m;
            return l;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** "Centre crop", as the wallpaper is shown. */
    static Matrix crop(Bitmap b, int w, int h) {
        float s = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((w - b.getWidth() * s) / 2, (h - b.getHeight() * s) / 2);
        return m;
    }

    // ---------------------------------------------------------------- photos saved because they suit it

    /** "wallSource" while only these are used; never stored as a setting. */
    static final String SAVED = "depth";
    private static final int KEEP = 150;

    private static File keepDir(Context c) {
        File d = new File(c.getFilesDir(), "depth");
        d.mkdirs();
        return d;
    }

    static boolean isSaved(Context c, String src) { return src.endsWith(".img") && src.startsWith("file:" + keepDir(c).getPath() + "/"); }

    private static File[] savedFiles(Context c) {
        File[] f = keepDir(c).listFiles((d, n) -> n.endsWith(".img"));
        if (f == null) return new File[0];
        Arrays.sort(f, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        return f;
    }

    /** What you decided about a photo; a download and its saved copy share it. */
    private static File note(Context c, String src, String what) {
        String name;
        if (isSaved(c, src)) name = new File(src).getName().replace(".img", "");
        else if (src.startsWith("file:")) name = keptName(new File(src.substring(5)));
        else name = Integer.toHexString(src.hashCode()) + "_" + src.replaceAll("[^A-Za-z0-9]+", "_");
        return new File(keepDir(c), name + what);
    }

    private static String keptName(File download) { return download.getParentFile().getName() + "_" + download.getName().replace(".img", ""); }

    /** Did you leave this photo out? It stays among the saved ones. */
    static boolean excluded(Context c, String src) { return note(c, src, ".skip").exists(); }

    static boolean exclude(Context c, String src, boolean out) {
        File f = note(c, src, ".skip");
        try { return out ? f.createNewFile() || f.exists() : f.delete() || !f.exists(); }
        catch (java.io.IOException e) { return false; }
    }

    /** The photos to use: all of them but the excluded ones. */
    static List<String> saved(Context c, String feed) {
        List<String> out = all(c, feed);
        out.removeIf(s -> excluded(c, s));
        return out;
    }

    /** Every photo the effect suits: built-in ones, your own (if {@code feed} uses them) and the saved downloads. */
    static List<String> all(Context c, String feed) {
        List<String> out = new ArrayList<>();
        for (String s : MainActivity.wallpaperList(c, "builtin")) if (suits(c, s)) out.add(s);
        if ("mine".equals(feed) || "both".equals(feed))
            for (String s : MainActivity.wallpaperList(c, "mine")) if (s.startsWith("uri:") && suits(c, s)) out.add(s);
        for (File f : savedFiles(c)) out.add("file:" + f.getPath());
        return out;
    }

    /**
     * Keep a copy of a downloaded photo that suits the effect: downloads are replaced all the time.
     * True if it wasn't kept before. A photo you removed is not kept again.
     */
    static synchronized boolean keep(Context c, String src, String caption) {
        if (!src.startsWith("file:") || isSaved(c, src) || !suits(c, src)) return false;
        File from = new File(src.substring(5));
        String name = keptName(from);
        File d = keepDir(c), to = new File(d, name + ".img"), tmp = new File(d, name + ".tmp");
        if (to.exists() || new File(d, name + ".gone").exists()) return false;
        StandardCopyOption over = StandardCopyOption.REPLACE_EXISTING;
        try {
            Files.copy(mask(c, src).toPath(), new File(d, name + ".png").toPath(), over);
            Files.copy(verdict(c, src).toPath(), new File(d, name + ".txt").toPath(), over);
            if (!caption.isEmpty()) Files.write(new File(d, name + ".cap").toPath(), caption.getBytes(StandardCharsets.UTF_8));
            Files.copy(from.toPath(), tmp.toPath(), over);
            if (!tmp.renameTo(to)) return false;
        } catch (java.io.IOException e) {
            tmp.delete();
            return false;
        }
        File[] all = savedFiles(c);
        for (int i = 0; i < all.length - KEEP; i++) erase(all[i]);
        return true;
    }

    private static void erase(File img) {
        String b = img.getPath().substring(0, img.getPath().length() - 4);
        for (String e : new String[]{".img", ".png", ".txt", ".cap"}) new File(b + e).delete();
    }

    /** Remove a photo from the ones that suit the effect, for good. */
    static void drop(Context c, String src) {
        try {
            note(c, src, ".gone").createNewFile();
            note(c, src, ".skip").delete();
            if (isSaved(c, src)) erase(new File(src.substring(5)));
            else {
                mask(c, src).delete();
                write(c, src, "no");
            }
        } catch (java.io.IOException ignored) { }
    }

    /** Title and year of a saved painting, or empty. */
    static String caption(Context c, String src) {
        try { return isSaved(c, src) ? new String(Files.readAllBytes(new File(base(c, src) + ".cap").toPath()), StandardCharsets.UTF_8) : ""; }
        catch (java.io.IOException e) { return ""; }
    }

    // ---------------------------------------------------------------- where the clock goes

    /** Keep only the main parts of the subject; small stray bits would float over the clock. */
    static void clean(byte[] m) {
        int w = W / 4, h = H / 4;
        int[] lab = new int[w * h], stack = new int[w * h], area = new int[w * h + 1];
        int n = 0, big = 0;
        for (int i = 0; i < lab.length; i++) {
            if (lab[i] != 0 || at(m, i % w, i / w) < 77) continue;
            int sp = 0;
            lab[i] = ++n;
            stack[sp++] = i;
            while (sp > 0) {
                int q = stack[--sp], x = q % w, y = q / w;
                area[n]++;
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? 1 : k == 1 ? -1 : 0), ny = y + (k == 2 ? 1 : k == 3 ? -1 : 0);
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h || lab[ny * w + nx] != 0 || at(m, nx, ny) < 77) continue;
                    lab[ny * w + nx] = n;
                    stack[sp++] = ny * w + nx;
                }
            }
            big = Math.max(big, area[n]);
        }
        boolean[] keep = new boolean[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int l = lab[y * w + x];
            if (l == 0 || area[l] <= big / 4) continue;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) // and its soft edge
                if (x + dx >= 0 && x + dx < w && y + dy >= 0 && y + dy < h) keep[(y + dy) * w + x + dx] = true;
        }
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) if (!keep[Math.min(h - 1, y / 4) * w + x / 4]) m[y * W + x] = 0;
    }

    private static int at(byte[] m, int x, int y) { return m[(y * 4 + 2) * W + x * 4 + 2] & 255; }

    static String why = "";                          // the last place(), for the log

    /**
     * What a closer look should be at, {left, top, side}: a square around the little that was found; or
     * null if that's nothing, or large enough already.
     */
    static int[] around(byte[] m) {
        int l = W, t = H, r = 0, b = 0, solid = 0;
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) if ((m[y * W + x] & 255) > 127) {
            solid++;
            l = Math.min(l, x); r = Math.max(r, x); t = Math.min(t, y); b = Math.max(b, y);
        }
        if (solid < 0.002f * m.length || solid > 0.08f * m.length) return null;
        int s = (int) Math.min(480, Math.max(420, 1.6f * Math.max(r - l, b - t)));
        return new int[]{Math.max(0, Math.min(W - s, (l + r - s) / 2)), Math.max(0, Math.min(H - s, (t + b - s) / 2)), s};
    }

    /** The clock from l,t to r,b meets an edge of that part of the picture, with the subject cut off there. */
    private static boolean cutOff(float[] sum, int[] part, float l, int t, float r, int b) {
        int x0 = Math.round((part[0] - W / 2f) * ZOOM + W / 2f), x1 = Math.round((part[0] + part[2] - W / 2f) * ZOOM + W / 2f);
        int y0 = Math.round((part[1] - H / 2f) * ZOOM + H / 2f), y1 = Math.round((part[1] + part[2] - H / 2f) * ZOOM + H / 2f);
        return part[0] > 0 && l < x0 + 5 && r > x0 && mean(sum, x0, t, x0 + 6, b) > 0.03f
                || part[0] + part[2] < W && r > x1 - 5 && l < x1 && mean(sum, x1 - 6, t, x1, b) > 0.03f
                || part[1] > 0 && t < y0 + 5 && b > y0 && mean(sum, l, y0, r, y0 + 6) > 0.03f
                || part[1] + part[2] < H && b > y1 - 5 && t < y1 && mean(sum, l, y1 - 6, r, y1) > 0.03f;
    }

    /**
     * Where the clock goes (as in PLAIN) with one hour digit and again with two, so that the subject
     * covers part of it but any time stays readable; or null. {@code part} is the square
     * {left, top, side} the mask is limited to, or null for all of it; with a part, only the usual size and not low down.
     */
    static int[] place(Context c, byte[] m, int[] part) {
        int solid = 0, soft = 0;
        for (byte b : m) { int v = b & 255; if (v > 127) solid++; if (v > 38 && v < 217) soft++; }
        float area = solid / (float) m.length;
        // Small subjects have more edge for their size.
        float vague = (float) Math.min(0.45, Math.max(0.34, 0.34 * Math.sqrt(0.05 / Math.max(area, 0.001f))));
        why = String.format(java.util.Locale.ROOT, "area %.3f soft %.2f", area, soft / Math.max(1f, solid));
        if (area < 0.02f || area > 0.75f || soft > solid * vague) return null; // no clear subject, or a vague outline
        // Running sums over the mask as it looks on screen, slightly enlarged.
        float[] sum = new float[(W + 1) * (H + 1)];
        for (int y = 0; y < H; y++) {
            float row = 0;
            int sy = Math.round((y - H / 2f) / ZOOM + H / 2f);
            for (int x = 0; x < W; x++) {
                row += (m[sy * W + Math.round((x - W / 2f) / ZOOM + W / 2f)] & 255) / 255f;
                sum[(y + 1) * (W + 1) + x + 1] = sum[y * (W + 1) + x + 1] + row;
            }
        }
        Paint p = new Paint();
        p.setTypeface(font(c));
        int[] one = best(sum, p, 1, part), two = one == null ? null : best(sum, p, 2, part);
        if (two == null) { why += one == null ? ", no room for 0:00" : ", no room for 00:00"; return null; }
        int[] all = Arrays.copyOf(one, 10);
        System.arraycopy(two, 0, all, 5, 5);
        return all;
    }

    private static int[] best(float[] sum, Paint p, int hours, int[] part) {
        int[] best = null;
        float bestScore = -99;
        float[] x = new float[hours + 2]; // left edge of each digit
        for (int size : part != null ? new int[]{SIZE} : new int[]{SIZE, 280, 240}) {
            p.setTextSize(size / 2f);
            Rect r = new Rect();
            p.getTextBounds("0", 0, 1, r);
            int hh = r.height() / 2;
            float dw = p.measureText("0"), colon = p.measureText(":"), k = size / (float) SIZE;
            // Hours and minutes may also stand apart, with the subject between them.
            for (int gap = 0; gap <= 240; gap += 20) for (int off = gap == 0 ? 0 : -60; off <= (gap == 0 ? 0 : 60); off += 15) {
                float left = gap == 0 ? W / 2f - ((hours + 2) * dw + colon) / 2 : W / 2f + off - (colon + gap) / 2 - hours * dw;
                for (int i = 0; i < x.length; i++) x[i] = left + i * dw + (i >= hours ? colon + gap : 0);
                float right = x[hours + 1] + dw;
                if (left < 150 || right > 810) continue;
                for (int cy = hh + (size > 280 || gap > 0 ? 75 : 48); cy <= (part != null ? 230 : 260); cy += 5) {
                    int t = cy - hh, b = cy + hh;
                    if (t < 80 && (left < 230 || right > 735) || b > 290 && left < 225) continue; // the buttons, the app's name
                    if (part != null && cutOff(sum, part, left, t, right, b)) continue;
                    float hid = 0;
                    for (float l : x) hid += mean(sum, l, t, l + dw, b) / x.length;
                    if (hid < 0.035f || hid > 0.30f || !readable(sum, t, b, dw, x)) continue;
                    if (gap > 0 && mean(sum, x[hours - 1] + dw, t, x[hours], b) < 0.6f) continue; // apart for no reason
                    float date = -1;
                    for (float d : new float[]{W / 2f, x[hours] + dw, left + hours * dw / 2})
                        if (date < 0 && (t >= 80 || d + 70 * k <= 735) && mean(sum, d - 70 * k, Math.round(t - 30 * k), d + 70 * k, Math.round(t - 14 * k)) <= 0.1f) date = d;
                    if (date < 0) continue;
                    float score = -Math.abs(hid - 0.17f) * 4 - Math.abs(2 * cy - CY) / 900f - (SIZE - size) / 400f
                            - gap / 500f - Math.abs(off) / 600f - (gap > 0 ? 0.1f : 0) - (date != W / 2f ? 0.08f : 0);
                    if (score > bestScore) { bestScore = score; best = new int[]{2 * cy, size, 2 * gap, 2 * off, Math.round(2 * date)}; }
                }
            }
        }
        return best;
    }

    /**
     * Whatever they are, no digit may be nearly half covered, nor much of its top half, nor all of
     * one side, even with the photo a little to either side.
     */
    private static boolean readable(float[] sum, int t, int b, float dw, float[] x) {
        for (float at : x) {
            if (mean(sum, at, t, at + dw, b) > 0.42f) return false;
            for (int dx = -7; dx <= 7; dx += 7) {
                float l = at + dx;
                if (mean(sum, l, t, l + dw, b) > 0.46f || mean(sum, l, t, l + dw, (t + b) / 2) > 0.3f) return false;
                for (int i = 0; i < 3; i++) if (mean(sum, l + dw * i / 3, t, l + dw * (i + 1) / 3, b) > 0.7f) return false;
            }
        }
        return true;
    }

    private static float mean(float[] s, float left, int t, float right, int b) {
        int w = W + 1, l = Math.max(0, Math.round(left)), r = Math.min(W, Math.round(right));
        return (s[b * w + r] - s[t * w + r] - s[b * w + l] + s[t * w + l]) / ((r - l) * (b - t));
    }
}
