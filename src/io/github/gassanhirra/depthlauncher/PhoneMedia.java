package io.github.gassanhirra.depthlauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What the phone remote's page can do beyond buttons: open apps, show and seek what's playing, open links. */
final class PhoneMedia {
    private PhoneMedia() { }

    // ---------------------------------------------------------------- apps

    /** TV apps shown on the home screen: dock first, then by name. */
    private static Map<String, ResolveInfo> apps(Context c) {
        PackageManager pm = c.getPackageManager();
        Set<String> hidden = new HashSet<>(Prefs.userHidden(c));
        hidden.add(c.getPackageName());
        List<ResolveInfo> found = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0);
        Collections.sort(found, (x, y) -> Tiles.name(c, x.activityInfo.packageName, x.loadLabel(pm)).compareToIgnoreCase(Tiles.name(c, y.activityInfo.packageName, y.loadLabel(pm))));
        Map<String, ResolveInfo> byPkg = new LinkedHashMap<>(), out = new LinkedHashMap<>();
        for (ResolveInfo r : found) if (!hidden.contains(r.activityInfo.packageName)) byPkg.putIfAbsent(r.activityInfo.packageName, r);
        for (String p : Prefs.dock(c)) if (byPkg.containsKey(p)) out.put(p, byPkg.remove(p));
        out.putAll(byPkg);
        return out;
    }

    static JSONArray list(Context c) throws JSONException {
        JSONArray a = new JSONArray();
        for (Map.Entry<String, ResolveInfo> e : apps(c).entrySet())
            a.put(new JSONObject().put("id", e.getKey()).put("name", Tiles.name(c, e.getKey(), e.getValue().loadLabel(c.getPackageManager())))
                    .put("locked", locked(c, e.getKey())));
        return a;
    }

    private static final Map<String, byte[]> PICS = new ConcurrentHashMap<>();

    /** An app's banner (or its icon, centred) as a small PNG; null if it isn't on the list. */
    static byte[] picture(Context c, String pkg) {
        ResolveInfo r = apps(c).get(pkg);
        if (r == null) return null;
        String version = Tiles.version(c, pkg);
        byte[] had = PICS.get(version);
        if (had != null) return had;
        PackageManager pm = c.getPackageManager();
        ActivityInfo ai = r.activityInfo;
        Drawable d = ai.loadBanner(pm);
        if (d == null) d = ai.applicationInfo.loadBanner(pm);
        if (Tiles.ICON.equals(Tiles.art(c, pkg))) d = null;
        Drawable mine = Tiles.picture(c, pkg, Tiles.name(c, pkg), 0xFF4A5568);
        if (mine != null) d = mine;
        boolean banner = d != null;
        if (!banner) d = r.loadIcon(pm);
        Bitmap b = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888);
        if (banner) d.setBounds(0, 0, 320, 180); else d.setBounds(110, 40, 210, 140);
        d.draw(new Canvas(b));
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        b.recycle();
        PICS.put(version, o.toByteArray());
        return o.toByteArray();
    }

    private static boolean locked(Context c, String pkg) {
        return !Prefs.str(c, "pin", "").isEmpty() && Prefs.sp(c).getStringSet("locked", Collections.<String>emptySet()).contains(pkg);
    }

    /** Open an app. A PIN-locked one has to be opened on the TV, where it asks for the PIN. */
    static String open(Context c, String pkg) {
        ResolveInfo r = apps(c).get(pkg);
        if (r == null) return "That app isn't on the TV any more";
        String name = Tiles.name(c, pkg, r.loadLabel(c.getPackageManager()));
        if (locked(c, pkg)) return name + " is locked. Open it on the TV with your PIN.";
        return start(c, new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(new ComponentName(pkg, r.activityInfo.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), pkg, name);
    }

    private static String start(Context c, Intent i, String pkg, String name) {
        PowerManager pm = c.getSystemService(PowerManager.class);
        if (!pm.isInteractive()) TvKeys.wake(c);
        try { c.startActivity(i); } catch (RuntimeException e) { return "The TV couldn't open " + name; }
        MainActivity.recordLaunch(c, pkg);
        return "";
    }

    // ---------------------------------------------------------------- links

    private static final Pattern LINK = Pattern.compile("https?://[^\\s\"<>]+", Pattern.CASE_INSENSITIVE);

    /** Open a link, or shared text with one in it, in an app that handles it: one from the home screen if there is one. */
    static String link(Context c, String text) {
        Matcher m = LINK.matcher(text);
        if (!m.find()) return "That isn't a link";
        PackageManager pm = c.getPackageManager();
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(m.group())).addCategory(Intent.CATEGORY_BROWSABLE);
        Map<String, ResolveInfo> can = new LinkedHashMap<>();
        for (ResolveInfo r : pm.queryIntentActivities(view, PackageManager.MATCH_ALL))
            if (r.activityInfo.exported) can.putIfAbsent(r.activityInfo.packageName, r);
        List<String> order = new ArrayList<>(apps(c).keySet());
        order.retainAll(can.keySet());
        for (String p : can.keySet()) if (!order.contains(p)) order.add(p);
        if (order.isEmpty()) return "No app on the TV opens that link";
        for (String p : order) {
            if (locked(c, p)) continue;
            ActivityInfo a = can.get(p).activityInfo;
            return start(c, new Intent(view).setComponent(new ComponentName(p, a.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), p,
                    String.valueOf(a.applicationInfo.loadLabel(pm)));
        }
        return "The app for that link is locked. Open it on the TV with your PIN.";
    }

    // ---------------------------------------------------------------- now playing

    private static MediaController current(Context c) {
        MediaController best = null;
        try {
            for (MediaController m : c.getSystemService(MediaSessionManager.class).getActiveSessions(new ComponentName(c, MediaListener.class))) {
                PlaybackState s = m.getPlaybackState();
                if (s == null || m.getMetadata() == null || c.getPackageName().equals(m.getPackageName())) continue;
                if (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING) return m;
                if (best == null && s.getState() == PlaybackState.STATE_PAUSED) best = m;
            }
        } catch (RuntimeException ignored) { } // no notification access
        return best;
    }

    private static long position(PlaybackState s) {
        long p = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0)
            p += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        return Math.max(0, p);
    }

    /** What's playing, or an empty object. */
    static JSONObject now(Context c) throws JSONException {
        JSONObject o = new JSONObject();
        MediaController m = current(c);
        if (m == null) return o;
        MediaMetadata d = m.getMetadata();
        PlaybackState s = m.getPlaybackState();
        if (d == null || s == null) return o;
        PackageManager pm = c.getPackageManager();
        String app = m.getPackageName();
        try { app = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(app, 0))); } catch (PackageManager.NameNotFoundException ignored) { }
        String title = first(d, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
        long length = Math.max(0, d.getLong(MediaMetadata.METADATA_KEY_DURATION));
        return o.put("app", app).put("title", title.isEmpty() ? app : title)
                .put("sub", first(d, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM))
                .put("playing", s.getState() != PlaybackState.STATE_PAUSED).put("pos", position(s)).put("length", length)
                .put("seek", (s.getActions() & PlaybackState.ACTION_SEEK_TO) != 0);
    }

    private static String first(MediaMetadata d, String... keys) {
        for (String k : keys) { CharSequence v = d.getText(k); if (!TextUtils.isEmpty(v)) return v.toString(); }
        return "";
    }

    /** "+30000" and "-10000" move from here; a plain number is a position. In milliseconds. */
    static String seek(Context c, String to) {
        MediaController m = current(c);
        PlaybackState s = m == null ? null : m.getPlaybackState();
        if (s == null) return "Nothing is playing";
        long at;
        try { at = Long.parseLong(to); } catch (NumberFormatException e) { return "Unknown position"; }
        if (to.startsWith("+") || to.startsWith("-")) at += position(s);
        MediaMetadata d = m.getMetadata();
        long length = d == null ? 0 : d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        at = Math.max(0, length > 0 ? Math.min(at, Math.max(0, length - 1000)) : at);
        m.getTransportControls().seekTo(at);
        return "";
    }
}
