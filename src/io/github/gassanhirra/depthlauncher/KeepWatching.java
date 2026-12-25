package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.tv.TvContract;
import android.net.Uri;
import android.util.LruCache;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The "Continue watching" row. Video apps share lists of shows with home screens through Android's
 * TV provider: the system-wide "Watch Next" list, and lists of their own ("channels"). Reading them
 * needs one permission, asked on the TV. Shows of hidden and PIN-locked apps are left out.
 */
final class KeepWatching {
    private KeepWatching() { }

    static final String PERMISSION = "android.permission.READ_TV_LISTINGS";
    private static final String NEXT = "watchnext", CHOICES = "cwLists";
    /** Lists that are on until you say otherwise: the ones that sound like things you started. */
    private static final Pattern STARTED = Pattern.compile("continue|resume|keep watching|watch next|in progress|next up", Pattern.CASE_INSENSITIVE);

    static final class Show {
        String pkg, title, detail, art;
        Intent open;
        float progress; // 0..1
        long when, weight; // when you last watched it, and how high its app ranks it; 0 if the app doesn't say
    }

    /** One list an app shares. */
    static final class Source {
        String key, pkg, name;
        long channel = -1;
        boolean on;
    }

    static boolean allowed(Context c) { return c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED; }

    static boolean enabled(Context c) { return Prefs.bool(c, "cwRow", true); }

    // ---- which lists

    /** Every list shared by the apps on this TV. Blocking. */
    static List<Source> sources(Context c) {
        List<Source> out = new ArrayList<>();
        if (!allowed(c)) return out;
        JSONObject chosen = choices(c);
        Source next = new Source();
        next.key = NEXT;
        next.name = "Watch Next";
        next.on = chosen.optBoolean(NEXT, true);
        out.add(next);
        try (Cursor q = c.getContentResolver().query(TvContract.Channels.CONTENT_URI, null, null, null, null)) {
            while (q != null && q.moveToNext()) {
                if (!TvContract.Channels.TYPE_PREVIEW.equals(text(q, TvContract.Channels.COLUMN_TYPE))) continue;
                Source s = new Source();
                s.pkg = text(q, TvContract.Channels.COLUMN_PACKAGE_NAME);
                s.name = text(q, TvContract.Channels.COLUMN_DISPLAY_NAME);
                s.channel = number(q, "_id");
                if (s.pkg.isEmpty() || s.pkg.equals(c.getPackageName())) continue;
                s.key = s.pkg + "/" + s.name;
                s.on = chosen.optBoolean(s.key, STARTED.matcher(s.name).find());
                out.add(s);
            }
        } catch (RuntimeException ignored) { } // no TV provider, or it won't say
        return out;
    }

    private static JSONObject choices(Context c) {
        try { return new JSONObject(Prefs.str(c, CHOICES, "{}")); } catch (JSONException e) { return new JSONObject(); }
    }

    static void choose(Context c, String key, boolean on) {
        JSONObject o = choices(c);
        try { o.put(key, on); } catch (JSONException ignored) { }
        Prefs.put(c, CHOICES, o.toString());
    }

    /** Leave an app out of the row: its lists, and its shows in Watch Next. */
    static void leaveOut(Context c, String pkg, boolean out) { choose(c, "-" + pkg, out); }

    static List<String> leftOut(Context c) {
        List<String> out = new ArrayList<>();
        JSONObject o = choices(c);
        for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) { String k = i.next(); if (k.startsWith("-") && o.optBoolean(k)) out.add(k.substring(1)); }
        return out;
    }

    // ---- the shows

    /** What to show, newest or most used app first. Blocking. */
    static List<Show> load(Context c, int max) {
        if (!enabled(c) || !allowed(c)) return new ArrayList<>();
        Set<String> skip = new HashSet<>(Prefs.userHidden(c));
        skip.addAll(leftOut(c));
        if (!Prefs.str(c, "pin", "").isEmpty()) skip.addAll(Prefs.sp(c).getStringSet("locked", Collections.<String>emptySet()));
        Map<String, List<Show>> byApp = new LinkedHashMap<>();
        for (String p : Prefs.sp(c).getString("recent", "").split(",")) byApp.put(p, new ArrayList<>()); // the app you used last comes first
        Set<String> seen = new HashSet<>();
        for (Source s : sources(c)) {
            if (!s.on) continue;
            Uri from = s.channel < 0 ? TvContract.WatchNextPrograms.CONTENT_URI : TvContract.buildPreviewProgramsUriForChannel(s.channel);
            try (Cursor q = c.getContentResolver().query(from, null, null, null, null)) {
                while (q != null && q.moveToNext()) {
                    Show w = show(q);
                    if (w == null || skip.contains(w.pkg) || !seen.add(w.pkg + "|" + w.title)) continue;
                    byApp.computeIfAbsent(w.pkg, k -> new ArrayList<>()).add(w);
                }
            } catch (RuntimeException ignored) { }
        }
        // Take turns, so one app with a long list doesn't push out the others.
        List<Show> out = new ArrayList<>();
        for (List<Show> l : byApp.values()) Collections.sort(l, (x, y) -> x.when != y.when ? Long.compare(y.when, x.when) : Long.compare(y.weight, x.weight)); // otherwise as listed
        for (int i = 0, had = -1; out.size() < max && had != out.size(); i++) {
            had = out.size();
            for (List<Show> l : byApp.values()) if (i < l.size() && out.size() < max) out.add(l.get(i));
        }
        return out;
    }

    private static Show show(Cursor q) {
        if (q.getColumnIndex(TvContract.PreviewPrograms.COLUMN_BROWSABLE) >= 0 && number(q, TvContract.PreviewPrograms.COLUMN_BROWSABLE) == 0) return null;
        Show w = new Show();
        w.pkg = text(q, TvContract.PreviewPrograms.COLUMN_PACKAGE_NAME);
        w.title = text(q, TvContract.PreviewPrograms.COLUMN_TITLE);
        w.open = intent(text(q, TvContract.PreviewPrograms.COLUMN_INTENT_URI), w.pkg);
        if (w.pkg.isEmpty() || w.title.isEmpty() || w.open == null) return null;
        String s = text(q, TvContract.PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER), e = text(q, TvContract.PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER);
        w.detail = (s.isEmpty() ? "" : "S" + s) + (e.isEmpty() ? "" : (s.isEmpty() ? "E" : " E") + e);
        w.art = text(q, TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI);
        if (w.art.isEmpty()) w.art = text(q, TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI);
        long at = number(q, TvContract.PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS), all = number(q, TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS);
        w.progress = all > 0 ? Math.max(0f, Math.min(1f, at / (float) all)) : 0f;
        w.when = number(q, TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS);
        w.weight = number(q, TvContract.PreviewPrograms.COLUMN_WEIGHT);
        return w;
    }

    /** The app's link to a show. Written by another app, so it may only open that app, and carries no permissions of ours. */
    private static Intent intent(String uri, String pkg) {
        if (uri.isEmpty()) return null;
        try {
            Intent i = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME);
            if (i.getComponent() != null && !pkg.equals(i.getComponent().getPackageName())) return null;
            i.setSelector(null);
            i.setClipData(null);
            i.setPackage(pkg);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        } catch (URISyntaxException e) { return null; }
    }

    private static String text(Cursor q, String col) {
        int i = q.getColumnIndex(col);
        String s = i < 0 ? null : q.getString(i);
        return s == null ? "" : s.trim();
    }

    private static long number(Cursor q, String col) {
        int i = q.getColumnIndex(col);
        return i < 0 ? 0 : q.getLong(i);
    }

    // ---- pictures

    private static final int MOST = 6 << 20, WIDE = 480;
    private static final LruCache<String, Bitmap> PICS = new LruCache<>(12);

    static Bitmap ready(String art) { return PICS.get(art); }

    /** A show's picture, from the app or the web (then kept for next time), or null. Blocking. */
    static Bitmap picture(Context c, String art) {
        if (art.isEmpty()) return null;
        Bitmap b = PICS.get(art);
        if (b != null) return b;
        try {
            byte[] d;
            Uri u = Uri.parse(art);
            if ("https".equalsIgnoreCase(u.getScheme())) {
                File dir = new File(c.getCacheDir(), "shows");
                dir.mkdirs();
                File f = new File(dir, String.format("%032x", new BigInteger(1, MessageDigest.getInstance("MD5").digest(art.getBytes(StandardCharsets.UTF_8)))));
                if (f.exists()) { d = Files.readAllBytes(f.toPath()); f.setLastModified(System.currentTimeMillis()); }
                else {
                    d = fetch(art);
                    File tmp = File.createTempFile("get", null, dir);
                    Files.write(tmp.toPath(), d);
                    tmp.renameTo(f);
                    tidy(dir);
                }
            } else if ("content".equals(u.getScheme()) || "android.resource".equals(u.getScheme())) {
                try (InputStream in = c.getContentResolver().openInputStream(u)) { d = read(in); }
            } else return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(d, 0, d.length, o);
            int n = 1;
            while (o.outWidth / (n * 2) >= WIDE) n *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = n;
            b = BitmapFactory.decodeByteArray(d, 0, d.length, o);
            if (b == null) return null;
            if (b.getWidth() <= b.getHeight() * 1.2f) b = widen(b);
            PICS.put(art, b);
            return b;
        } catch (Exception | OutOfMemoryError e) { return null; }
    }

    /** A tall poster, whole, on a tile-shaped picture whose sides are a dim, blurred copy of it. */
    private static Bitmap widen(Bitmap b) {
        int w = WIDE, h = WIDE * 9 / 16;
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        // Blur by shrinking it to a few pixels in steps, then enlarging it in steps.
        Bitmap s = Bitmap.createBitmap(w / 2, h / 2, Bitmap.Config.ARGB_8888);
        float k = Math.max(s.getWidth() / (float) b.getWidth(), s.getHeight() / (float) b.getHeight());
        Matrix m = new Matrix();
        m.setScale(k, k);
        m.postTranslate((s.getWidth() - b.getWidth() * k) / 2, (s.getHeight() - b.getHeight() * k) / 2);
        new Canvas(s).drawBitmap(b, m, p);
        for (int x : new int[]{120, 60, 30, 16, 32, 64, 128}) s = Bitmap.createScaledBitmap(s, x, x * 9 / 16, true);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawBitmap(s, null, new Rect(0, 0, w, h), p);
        c.drawColor(0x66000000);
        float pw = b.getWidth() * h / (float) b.getHeight();
        c.drawBitmap(b, null, new RectF((w - pw) / 2, 0, (w + pw) / 2, h), p);
        return out;
    }

    private static byte[] fetch(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(8000);
        h.setReadTimeout(10000);
        try (InputStream in = h.getInputStream()) { return read(in); } finally { h.disconnect(); }
    }

    private static byte[] read(InputStream in) throws IOException {
        if (in == null) throw new IOException("nothing there");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) { o.write(buf, 0, n); if (o.size() > MOST) throw new IOException("too big"); }
        return o.toByteArray();
    }

    private static void tidy(File dir) {
        File[] f = dir.listFiles();
        if (f == null || f.length < 60) return;
        Arrays.sort(f, (x, y) -> Long.compare(x.lastModified(), y.lastModified()));
        for (int i = 0; i < f.length - 30; i++) f[i].delete();
    }
}
