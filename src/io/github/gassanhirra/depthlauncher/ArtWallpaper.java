package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.SharedPreferences;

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
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * "Classical art" wallpapers: public-domain paintings from the Art Institute of Chicago (CC0, no
 * account). Only wide paintings are kept so they fill the screen
 * without heavy cropping. The candidate list grows page by page from the museum's search, up to 40
 * are kept on the TV at a time, and a history of what has been on screen makes sure unseen paintings
 * always come first: a painting only comes back once the whole collection has been shown.
 */
final class ArtWallpaper {
    private ArtWallpaper() { }

    static final int CACHE = 40;          // paintings kept downloaded at once
    private static final int AHEAD = 15;  // unseen paintings to keep ready
    private static final int FIRST_PAGES = 3;
    private static final int MAX_LIST = 1500;
    private static final long REFRESH_MS = 7L * 24 * 60 * 60 * 1000;
    private static volatile boolean running;
    private static volatile long lastFail;
    /** What the last download attempt did, for Customize. */
    static volatile String lastResult = "";

    static final String[] KEYS = {"all", "masterpieces", "landscapes", "impressionism", "dutch", "romanticism", "japanese"};
    static final String[] NAMES = {"All collections", "Masterpieces", "Landscapes", "Impressionism", "Dutch Golden Age", "Romanticism",
            "Japanese prints"};

    /** "Hide nudity" (on unless turned off in Customize). */
    static boolean hideNudes(Context c) { return Prefs.bool(c, "artNoNudes", true); }

    private static boolean allowed(JSONObject o, boolean modest) {
        return !(modest && o.optBoolean("nude", false)) && !hiddenIds.contains(String.valueOf(o.opt("id")));
    }

    // ---------------------------------------------------------------- don't show again

    private static volatile Set<String> hiddenIds = new HashSet<>();

    static void loadHidden(Context c) { hiddenIds = new HashSet<>(Prefs.sp(c).getStringSet("artHidden", new HashSet<>())); }

    static void hide(Context c, File f) {
        Set<String> h = new HashSet<>(Prefs.sp(c).getStringSet("artHidden", new HashSet<>()));
        h.add(idOf(f));
        Prefs.sp(c).edit().putStringSet("artHidden", h).apply();
        hiddenIds = h;
        f.delete();
    }

    /** The list entry for a downloaded painting, or null. */
    static JSONObject entry(Context c, File f) {
        String id = idOf(f);
        try {
            JSONArray list = new JSONArray(Prefs.sp(c).getString("artList", "[]"));
            for (int i = 0; i < list.length(); i++) if (id.equals(String.valueOf(list.getJSONObject(i).opt("id")))) return list.getJSONObject(i);
        } catch (Exception ignored) { }
        return null;
    }

    static String collection(Context c) { return Prefs.str(c, "artCol", "masterpieces"); }

    static File dir(Context c) {
        File d = new File(c.getCacheDir(), "artwall");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String idOf(File f) { return f.getName().replace(".img", ""); }

    // ---------------------------------------------------------------- shown history

    static synchronized JSONObject seen(Context c) {
        try { return new JSONObject(Prefs.sp(c).getString("artSeen", "{}")); } catch (Exception e) { return new JSONObject(); }
    }

    /** Called when a painting goes on screen. */
    static synchronized void markShown(Context c, File f) {
        try {
            JSONObject s = seen(c);
            s.put(idOf(f), System.currentTimeMillis());
            if (s.length() > 4000) { // forget the oldest
                List<String> keys = new ArrayList<>();
                for (Iterator<String> it = s.keys(); it.hasNext(); ) keys.add(it.next());
                Collections.sort(keys, (x, y) -> Long.compare(s.optLong(x), s.optLong(y)));
                for (int i = 0; i < keys.size() - 4000; i++) s.remove(keys.get(i));
            }
            Prefs.sp(c).edit().putString("artSeen", s.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Downloaded paintings: never-shown first (in list order), then shown ones, longest ago first. */
    static List<File> cached(Context c) {
        loadHidden(c);
        List<File> fresh = new ArrayList<>(), old = new ArrayList<>();
        JSONObject s = seen(c);
        boolean modest = hideNudes(c);
        try {
            JSONArray list = new JSONArray(Prefs.sp(c).getString("artList", "[]"));
            for (int i = 0; i < list.length(); i++) {
                if (!allowed(list.getJSONObject(i), modest)) continue;
                File f = new File(dir(c), list.getJSONObject(i).getString("id") + ".img");
                if (f.exists() && f.length() > 0) (s.has(idOf(f)) ? old : fresh).add(f);
            }
        } catch (Exception ignored) { }
        Collections.sort(old, (x, y) -> Long.compare(s.optLong(idOf(x)), s.optLong(idOf(y))));
        fresh.addAll(old);
        return fresh;
    }

    static long lastUpdate(Context c) { return Prefs.sp(c).getLong("artTime", 0); }

    /** "Title, 1884" for a cached painting file, or "" if unknown. */
    static String caption(Context c, File f) {
        String id = idOf(f);
        try {
            JSONArray list = new JSONArray(Prefs.sp(c).getString("artList", "[]"));
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                if (!id.equals(String.valueOf(o.opt("id")))) continue;
                String t = o.optString("title").trim(), y = o.optString("year").trim();
                if (t.isEmpty()) return "";
                return y.isEmpty() || "0".equals(y) || t.contains(y) ? t : t + ", " + y; // some titles already end in the year
            }
        } catch (Exception ignored) { }
        return "";
    }

    static void invalidate(Context c) { Prefs.sp(c).edit().remove("artTime").apply(); lastFail = 0; }

    /**
     * Keep the candidate list long enough, keep about {@link #AHEAD} unseen paintings downloaded and
     * clear out shown ones beyond {@link #CACHE}. Blocking. True if the set of files changed.
     */
    static boolean sync(Context c) {
        if (running || System.currentTimeMillis() - lastFail < 5 * 60 * 1000L) return false;
        running = true;
        try {
            SharedPreferences sp = Prefs.sp(c);
            String key = collection(c);
            JSONArray list = new JSONArray(sp.getString("artList", "[]"));
            boolean newKey = !key.equals(sp.getString("artKey", ""))
                    || (list.length() > 0 && !list.getJSONObject(0).has("nude")); // saved before the nudity check: start over
            boolean stale = newKey || System.currentTimeMillis() - sp.getLong("artTime", 0) > REFRESH_MS
                    || (list.length() > 0 && !list.getJSONObject(0).has("year")) // saved before titles+years were kept
                    || sp.getInt("artPage", 0) == 0;                             // saved before paging (16 paintings)
            boolean changed = false;
            if (stale || list.length() == 0) {
                JSONArray fresh = new JSONArray();
                Set<String> have = new HashSet<>();
                for (int p = 1; p <= FIRST_PAGES; p++) if (append(fresh, have, search(key, p)) < 0) break;
                if (!newKey) for (int i = 0; i < list.length() && fresh.length() < MAX_LIST; i++) { // keep later pages' finds
                    JSONObject o = list.getJSONObject(i);
                    if (have.add(String.valueOf(o.opt("id")))) fresh.put(o);
                }
                list = fresh;
                sp.edit().putString("artList", list.toString()).putString("artKey", key).putLong("artTime", System.currentTimeMillis())
                        .putInt("artPage", newKey ? FIRST_PAGES : Math.max(FIRST_PAGES, sp.getInt("artPage", 0)))
                        .putBoolean("artEnd", false).apply();
                Set<String> keep = new HashSet<>();
                for (int i = 0; i < list.length(); i++) keep.add(list.getJSONObject(i).getString("id") + ".img");
                File[] files = dir(c).listFiles();
                if (files != null) for (File f : files) if (!keep.contains(f.getName())) { f.delete(); changed = true; }
            }
            JSONObject seen = seen(c);
            boolean modest = hideNudes(c);
            loadHidden(c);
            // Running low on paintings that have never been shown: ask the museum for its next page.
            int unseen = 0;
            for (int i = 0; i < list.length(); i++)
                if (allowed(list.getJSONObject(i), modest) && !seen.has(String.valueOf(list.getJSONObject(i).opt("id")))) unseen++;
            if (unseen < AHEAD && !sp.getBoolean("artEnd", false) && list.length() < MAX_LIST) {
                int page = sp.getInt("artPage", FIRST_PAGES) + 1;
                Set<String> have = new HashSet<>();
                for (int i = 0; i < list.length(); i++) have.add(String.valueOf(list.getJSONObject(i).opt("id")));
                int r = append(list, have, search(key, page));
                sp.edit().putString("artList", list.toString()).putInt("artPage", page).putBoolean("artEnd", r < 0).apply();
            }
            // Download unseen paintings (4 per round) until AHEAD are ready.
            int ready = 0, n = 0;
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                File f = new File(dir(c), o.getString("id") + ".img");
                if (allowed(o, modest) && !seen.has(o.getString("id")) && f.exists() && f.length() > 0) ready++;
            }
            for (int i = 0; i < list.length() && n < 4 && ready < AHEAD; i++) {
                JSONObject o = list.getJSONObject(i);
                File f = new File(dir(c), o.getString("id") + ".img");
                if (!allowed(o, modest) || seen.has(o.getString("id")) || (f.exists() && f.length() > 0)) continue;
                download(o.getString("url"), f);
                n++;
                ready++;
                changed = true;
            }
            // Every painting in the collection has been on screen and the museum has no more pages:
            // start the round again, longest-ago shown first, instead of leaving the TV with nothing.
            int unseenLeft = 0, present = 0;
            List<JSONObject> again = new ArrayList<>();
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                if (!allowed(o, modest)) continue;
                File f = new File(dir(c), o.getString("id") + ".img");
                boolean have = f.exists() && f.length() > 0;
                if (have) present++;
                if (!seen.has(o.getString("id"))) unseenLeft++;
                else if (!have) again.add(o);
            }
            if (unseenLeft == 0 && !again.isEmpty()) {
                Collections.sort(again, (x, y) -> Long.compare(seen.optLong(x.optString("id")), seen.optLong(y.optString("id"))));
                for (int i = 0; i < again.size() && n < 4 && present < AHEAD; i++) {
                    JSONObject o = again.get(i);
                    download(o.getString("url"), new File(dir(c), o.getString("id") + ".img"));
                    n++;
                    present++;
                    changed = true;
                }
            }
            // Too many on the TV: remove shown ones, longest ago first (never the one on screen now).
            List<File> all = cached(c);
            long newest = 0;
            for (File f : all) newest = Math.max(newest, seen.optLong(idOf(f)));
            List<File> shown = new ArrayList<>();
            for (File f : all) if (seen.has(idOf(f)) && seen.optLong(idOf(f)) != newest) shown.add(f);
            for (int i = 0; i < shown.size() && all.size() - i > CACHE; i++) { shown.get(i).delete(); changed = true; }
            lastResult = list.length() == 0 ? "The museum returned no paintings for this collection" : "";
            android.util.Log.i("depthlauncher", "Classical art sync: list=" + list.length() + " ready=" + ready + " downloaded=" + n);
            return changed;
        } catch (Exception e) {
            lastFail = System.currentTimeMillis();
            lastResult = "Couldn't download: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage());
            android.util.Log.w("depthlauncher", "Classical art sync failed", e);
            return false;
        } finally {
            running = false;
        }
    }

    /** Add the new entries of {@code page} to {@code list}. Returns how many were added, or -1 past the last page. */
    private static int append(JSONArray list, Set<String> have, JSONArray page) throws Exception {
        if (page == null) return -1;
        int added = 0;
        for (int i = 0; i < page.length() && list.length() < MAX_LIST; i++) {
            JSONObject o = page.getJSONObject(i);
            if (have.add(String.valueOf(o.opt("id")))) { list.put(o); added++; }
        }
        return added;
    }

    /**
     * One page of a collection. "all" takes the same page of every other collection and deals them
     * out in turn, so the rotation mixes collections instead of running through one at a time; it is
     * past its last page only when every collection is.
     */
    private static JSONArray search(String key, int page) throws Exception {
        if (!"all".equals(key)) return searchOne(key, page);
        List<JSONArray> pages = new ArrayList<>();
        Exception failed = null;
        for (int i = 1; i < KEYS.length; i++) {
            try {
                JSONArray a = searchOne(KEYS[i], page);
                if (a != null) pages.add(a);
            } catch (Exception e) {
                failed = e; // one collection failing shouldn't stop the others
            }
        }
        if (pages.isEmpty()) {
            if (failed != null) throw failed;
            return null;
        }
        JSONArray out = new JSONArray();
        for (int i = 0; ; i++) {
            boolean any = false;
            for (JSONArray a : pages) if (i < a.length()) { out.put(a.get(i)); any = true; }
            if (!any) break;
        }
        return out;
    }

    private static JSONArray searchOne(String key, int page) throws Exception {
        StringBuilder u = new StringBuilder("https://api.artic.edu/api/v1/artworks/search?limit=100&page=" + page + "&fields=id,title,artist_title,image_id,thumbnail,date_start,date_display,subject_titles,term_titles,description");
        int k = 0;
        u.append("&").append(enc("query[bool][must][" + k++ + "][term][is_public_domain]")).append("=true");
        String cls = "japanese".equals(key) ? "print" : "painting";
        u.append("&").append(enc("query[bool][must][" + k++ + "][match][classification_titles]")).append("=").append(cls);
        switch (key) {
            case "masterpieces": u.append("&").append(enc("query[bool][must][" + k + "][term][is_boosted]")).append("=true"); break;
            case "landscapes": u.append("&q=landscape"); break;
            case "impressionism": u.append("&q=impressionism"); break;
            case "dutch": u.append("&q=Dutch"); range(u, k, 1600, 1700); break;
            case "romanticism": range(u, k, 1780, 1850); break;
            case "japanese": u.append("&q=").append(enc("Japanese woodblock landscape")); break;
            default: break;
        }
        HttpURLConnection c = (HttpURLConnection) new URL(u.toString()).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("AIC-User-Agent", "DepthLauncher");
        String body;
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            body = out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
        JSONArray data = new JSONObject(body).getJSONArray("data");
        JSONArray out = new JSONArray();
        if (data.length() == 0) return null; // past the last page
        for (int i = 0; i < data.length(); i++) {
            JSONObject d = data.getJSONObject(i);
            String img = d.optString("image_id", "");
            JSONObject th = d.optJSONObject("thumbnail");
            if (img.isEmpty() || "null".equals(img) || th == null) continue;
            double w = th.optDouble("width", 0), h = th.optDouble("height", 0);
            if (h <= 0 || w / h < 1.3) continue; // wide paintings only
            out.put(new JSONObject().put("id", d.getLong("id")).put("title", d.optString("title"))
                    .put("artist", d.isNull("artist_title") ? "" : d.optString("artist_title"))
                    .put("year", d.isNull("date_start") ? "" : String.valueOf(d.optInt("date_start")))
                    .put("url", "https://www.artic.edu/iiif/2/" + img + "/full/1686,/0/default.jpg")
                    .put("nude", Modesty.likely(d.optString("title"), String.valueOf(d.optJSONArray("subject_titles")),
                            String.valueOf(d.optJSONArray("term_titles")), d.isNull("description") ? "" : d.optString("description"))));
        }
        return out;
    }

    private static void range(StringBuilder u, int k, int from, int to) {
        u.append("&").append(enc("query[bool][must][" + k + "][range][date_start][gte]")).append("=").append(from);
        u.append("&").append(enc("query[bool][must][" + (k + 1) + "][range][date_end][lte]")).append("=").append(to);
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static void download(String url, File dest) throws IOException {
        File tmp = new File(dest.getPath() + ".part");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("AIC-User-Agent", "DepthLauncher");
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        } finally {
            c.disconnect();
        }
        if (!tmp.renameTo(dest)) { tmp.delete(); throw new IOException("rename failed"); }
    }
}
