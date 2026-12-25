package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Wallpapers from 4kwallpapers.com through the API at wp.luc.wtf (no account). A new random set of
 * up to 16 is picked twice a day or when you change the kind; the previous ones stay up until
 * the new ones have arrived. Only the kind or the search words are sent.
 *
 * The site refuses clients that download quickly, so pictures are fetched one by one with a pause,
 * and after a refusal nothing is asked for a while.
 */
final class OnlinePhotos {
    private OnlinePhotos() { }

    /** The "wallSource" value. It is the old Wallhaven one, so saved and synced settings keep working. */
    static final String SOURCE = "wallhaven";
    static final int MAX = 16;
    private static final String API = "https://wp.luc.wtf/v1";
    private static final long REFRESH_MS = 12 * 60 * 60 * 1000L;
    private static final long DEPTH_REFRESH_MS = 3 * 60 * 60 * 1000L; // few suit the depth clock: look at more
    private static final long RETRY_MS = 5 * 60 * 1000L, REFUSED_MS = 20 * 60 * 1000L;
    private static final long PAUSE_MS = 4000;
    private static final long MAX_BYTES = 15L * 1024 * 1024;
    private static volatile long waitUntil;
    /** Why the last attempt failed, for Customize; empty when all is well. */
    static volatile String lastError = "";

    // Feeds start with "feed:", the rest are the site's categories.
    static final String[] KIND_KEYS = {"all", "nature", "world", "space", "animals", "flowers", "architecture", "photography",
            "feed:popular", "feed:recent", "feed:featured", "feed:random",
            "minimal", "abstract", "gradients", "black-dark", "graphics-cgi", "fantasy", "sci-fi",
            "cars", "bikes", "games", "movies", "anime", "music", "sports", "technology", "food", "cute", "celebrations", "military", "quotes"};
    static final String[] KIND_NAMES = {"All categories", "Nature", "World (cities and places)", "Space", "Animals", "Flowers", "Architecture", "Photography",
            "Everything: most popular", "Everything: newest", "Everything: featured", "Everything: random",
            "Minimal", "Abstract", "Gradients", "Dark", "Computer graphics", "Fantasy", "Sci-fi",
            "Cars", "Bikes", "Games", "Movies", "Anime", "Music", "Sports", "Technology", "Food", "Cute", "Celebrations", "Military", "Quotes"};

    private static final Pattern SKIP = Pattern.compile("\\b(bikinis?|lingerie|swimsuits?|swimwear|underwear|nudes?|naked|topless|sexy"
            + "|girls?|wom[ae]n|supermodels?|fashion models?)\\b", Pattern.CASE_INSENSITIVE);

    static String kind(Context c) { return Prefs.str(c, "wpKind", "nature"); }
    static String query(Context c) { return Prefs.str(c, "wpQuery", ""); }
    static long lastUpdate(Context c) { return Prefs.sp(c).getLong("wpTime", 0); }

    private static File dir(Context c) {
        File d = new File(c.getCacheDir(), "online");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File file(Context c, JSONObject o) { return new File(dir(c), o.optInt("id") + ".img"); }

    private static JSONArray list(Context c) {
        try { return new JSONArray(Prefs.sp(c).getString("wpList", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    /** Downloaded pictures: the current set first, then what is left of the previous one. */
    static List<File> cached(Context c) {
        List<File> out = new ArrayList<>();
        JSONArray l = list(c);
        for (int i = 0; i < l.length() && out.size() < MAX; i++) {
            File f = file(c, l.optJSONObject(i));
            if (f.length() > 0) out.add(f);
        }
        return out;
    }

    /** Pick a new set at the next sync. A wait the site asked for still counts. */
    static void invalidate(Context c) { Prefs.sp(c).edit().remove("wpTime").apply(); }

    /** Pick a set if needed, then download one picture. Blocking. Returns true if one arrived. */
    static synchronized boolean sync(Context c) { // one at a time, also between Home and Customize
        if (System.currentTimeMillis() < waitUntil) return false;
        try {
            SharedPreferences sp = Prefs.sp(c);
            String key = kind(c) + "|" + query(c);
            boolean changed = !key.equals(sp.getString("wpKey", ""));
            JSONArray l = list(c);
            if (changed || l.length() == 0 || Math.abs(System.currentTimeMillis() - lastUpdate(c)) > (Depth.only(c) ? DEPTH_REFRESH_MS : REFRESH_MS)) {
                JSONArray fresh = pick(c);
                Set<Integer> have = new HashSet<>();
                for (int i = 0; i < fresh.length(); i++) have.add(fresh.getJSONObject(i).getInt("id"));
                // Keep showing the old set meanwhile, unless you asked for another kind.
                for (int i = 0; i < l.length() && !changed; i++) {
                    JSONObject o = l.getJSONObject(i);
                    if (file(c, o).length() > 0 && have.add(o.getInt("id"))) fresh.put(o.put("old", true));
                }
                l = fresh;
                sp.edit().putString("wpList", l.toString()).putString("wpKey", key).putLong("wpTime", System.currentTimeMillis()).apply();
                tidy(c);
                Thread.sleep(PAUSE_MS);
            }
            for (int i = 0; i < l.length(); i++) {
                JSONObject o = l.getJSONObject(i);
                File f = file(c, o);
                if (o.optBoolean("old") || o.optBoolean("bad") || f.length() > 0) continue;
                if (download(API + "/download/" + o.getString("path") + "?resolution=1920x1080", f)) {
                    tidy(c);
                    lastError = "";
                    Thread.sleep(PAUSE_MS); // the caller asks for the next one straight away
                    return true;
                }
                o.put("bad", true); // no 1080p version, or not a wide picture: don't ask again
                sp.edit().putString("wpList", l.toString()).apply();
                Thread.sleep(PAUSE_MS);
            }
            lastError = "";
            return false;
        } catch (Refused e) {
            waitUntil = System.currentTimeMillis() + REFUSED_MS;
            lastError = "The site asked for a pause. Trying again in about 20 minutes";
        } catch (Exception e) {
            waitUntil = System.currentTimeMillis() + RETRY_MS;
            lastError = e instanceof NoResults ? "Nothing found for that search" : "Couldn't reach the site. Trying again in a few minutes";
            Log.w("depthlauncher", "online photos: " + e);
        }
        return false;
    }

    /** Settings were changed by hand: don't sit out an ordinary retry delay (a refusal still counts). */
    static void retryNow() { if (!lastError.startsWith("The site asked")) waitUntil = 0; }

    /** Delete every file that cached() no longer shows. */
    private static void tidy(Context c) {
        Set<File> keep = new HashSet<>(cached(c));
        File[] files = dir(c).listFiles();
        if (files != null) for (File f : files) if (!keep.contains(f)) f.delete();
        File old = new File(c.getCacheDir(), "wallhaven"); // photos from the source used before 3.12
        File[] of = old.listFiles();
        if (of != null) { for (File f : of) f.delete(); old.delete(); }
    }

    private static JSONArray pick(Context c) throws Exception {
        String q = query(c), kind = kind(c);
        List<JSONObject> ok = new ArrayList<>();
        if (!q.isEmpty()) ok = fetch(API + "/search?q=" + URLEncoder.encode(q, "UTF-8"), false);
        else if (kind.startsWith("feed:")) ok = fetch(API + "/wallpapers?feed=" + kind.substring(5), kind.equals("feed:popular"));
        else if (!kind.equals("all")) ok = fetch(API + "/categories/" + kind + "?", true);
        else {
            // A few from each of five categories, drawn anew every time so that all get their turn.
            List<String> cats = new ArrayList<>();
            for (String k : KIND_KEYS) if (!k.equals("all") && !k.startsWith("feed:")) cats.add(k);
            Collections.shuffle(cats);
            for (int i = 0; i < 5; i++) {
                if (i > 0) Thread.sleep(PAUSE_MS / 2);
                try {
                    List<JSONObject> l = fetch(API + "/categories/" + cats.get(i) + "?", true);
                    Collections.shuffle(l);
                    ok.addAll(l.subList(0, Math.min(4, l.size())));
                } catch (IOException e) {
                    if (e instanceof Missing) continue;
                    if (ok.isEmpty()) throw e;
                    break; // make do with what we have
                }
            }
        }
        if (ok.isEmpty()) throw new NoResults();
        Collections.shuffle(ok);
        JSONArray out = new JSONArray();
        Set<Integer> ids = new HashSet<>();
        for (JSONObject o : ok) if (out.length() < MAX && ids.add(o.getInt("id"))) out.put(o);
        return out;
    }

    /** The usable pictures on one page of a list; a random page if the list has more than one. */
    private static List<JSONObject> fetch(String url, boolean paged) throws Exception {
        JSONArray items = null;
        if (paged) {
            try { items = new JSONObject(get(url + "&page=" + (1 + new Random().nextInt(12)))).optJSONArray("items"); }
            catch (Missing e) { Thread.sleep(PAUSE_MS / 2); } // a small category: use its first page
        }
        if (items == null || items.length() == 0) {
            try { items = new JSONObject(get(url)).optJSONArray("items"); }
            catch (Missing e) { return new ArrayList<>(); }
        }
        List<JSONObject> ok = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject d = items.getJSONObject(i);
            String cat = d.optString("category"), slug = d.optString("slug");
            int id = d.optInt("id");
            if (id <= 0 || !cat.matches("[a-z0-9-]+") || !slug.matches("[A-Za-z0-9_-]+")) continue;
            if (cat.equals("people") || cat.equals("love") || cat.equals("lifestyle")) continue;
            if (SKIP.matcher(d.optString("title") + " " + d.optString("tags") + " " + slug.replace('-', ' ')).find()) continue;
            ok.add(new JSONObject().put("id", id).put("path", cat + "/" + slug + "-" + id));
        }
        return ok;
    }

    private static final class Refused extends IOException { }
    private static final class Missing extends IOException { }
    private static final class NoResults extends IOException { }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(20000);
        h.setRequestProperty("User-Agent", "DepthLauncher");
        int code = h.getResponseCode();
        if (code == 200) return h;
        h.disconnect();
        if (code == 429 || code == 403) throw new Refused();
        if (code == 404) throw new Missing();
        throw new IOException("HTTP " + code);
    }

    /** False if this picture can't be used; throws if the site can't be reached. */
    private static boolean download(String url, File dest) throws IOException {
        HttpURLConnection h;
        try { h = open(url); } catch (Missing e) { return false; }
        File tmp = new File(dest.getPath() + ".part");
        try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            long total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > MAX_BYTES) { tmp.delete(); return false; }
                out.write(buf, 0, n);
            }
        } catch (IOException e) {
            tmp.delete();
            throw e;
        } finally {
            h.disconnect();
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(tmp.getPath(), o);
        if (o.outWidth < 1280 || o.outWidth < o.outHeight * 1.3f || !tmp.renameTo(dest)) { tmp.delete(); return false; }
        return true;
    }

    private static String get(String url) throws IOException {
        HttpURLConnection h = open(url);
        try (InputStream in = h.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }
}
