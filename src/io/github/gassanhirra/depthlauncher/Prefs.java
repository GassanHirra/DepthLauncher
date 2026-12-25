package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Launcher settings, stored on the TV. Anything the home screen must redraw for bumps "rev";
 * the home screen compares it on resume and rebuilds itself when it changed.
 */
final class Prefs {
    private Prefs() { }

    static final String[] ACCENT_NAMES = {"White", "Blue", "Purple", "Green", "Orange", "Pink", "Gradient (app colours)",
            "Wallpaper colours"};
    static final int[] ACCENT_COLORS = {0xFFFFFFFF, 0xFF4DA3FF, 0xFFB388FF, 0xFF5BE49B, 0xFFFFB347, 0xFFFF7EB6, 0xFFFFFFFF, 0xFFFFFFFF};
    static final int GRADIENT_INDEX = 6, WALLPAPER_INDEX = 7;

    /** Both gradient modes (app colours and wallpaper colours) draw gradients. */
    static boolean gradientFocus(Context c) { int i = integer(c, "accent", 0); return i == GRADIENT_INDEX || i == WALLPAPER_INDEX; }

    static boolean wallpaperColours(Context c) { return integer(c, "accent", 0) == WALLPAPER_INDEX; }

    /** A 3-stop gradient from two palette colours (for "Wallpaper colours"). */
    static int[] gradientFor(int a, int b) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(a, hsv);
        hsv[2] *= 0.72f;
        return new int[]{a, b, android.graphics.Color.HSVToColor(hsv)};
    }

    /**
     * Three colours for a gradient built from one app colour: the colour itself, a brighter one
     * shifted ~40° round the colour wheel, and a deeper one shifted the other way. Grey apps get a
     * cool silver gradient instead.
     */
    static int[] gradientFor(int color) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.15f) return new int[]{0xFF8E9AAF, 0xFFDDE3EC, 0xFF5C6678};
        float[] a = {hsv[0], Math.min(1f, Math.max(hsv[1], 0.7f)), Math.max(hsv[2], 0.8f)};
        float[] b = {(hsv[0] + 40f) % 360f, a[1] * 0.85f, 1f};
        float[] d = {(hsv[0] + 320f) % 360f, Math.min(1f, a[1] * 1.05f), a[2] * 0.75f};
        return new int[]{android.graphics.Color.HSVToColor(a), android.graphics.Color.HSVToColor(b),
                android.graphics.Color.HSVToColor(d)};
    }

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static int rev(Context c) { return sp(c).getInt("rev", 0); }

    static void bump(Context c) { sp(c).edit().putInt("rev", rev(c) + 1).apply(); }

    // ---- dock

    static List<String> dock(Context c) {
        String s = sp(c).getString("dock", null);
        if (s == null) {
            List<String> first = starterDock(c);
            if (!first.isEmpty()) sp(c).edit().putString("dock", TextUtils.join(",", first)).apply(); // so it stays as it is
            return first;
        }
        List<String> out = new ArrayList<>();
        for (String p : s.split(",")) if (!p.trim().isEmpty()) out.add(p.trim());
        return out;
    }

    /** The dock before you change it: up to five of the TV's own apps, video apps first, then others you installed. */
    private static List<String> starterDock(Context c) {
        PackageManager pm = c.getPackageManager();
        Set<String> hidden = userHidden(c), seen = new HashSet<>();
        List<ResolveInfo> apps = new ArrayList<>();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)) {
            String p = r.activityInfo.packageName;
            if (!p.equals(c.getPackageName()) && !hidden.contains(p) && seen.add(p)) apps.add(r);
        }
        java.util.Map<ResolveInfo, String> names = new java.util.HashMap<>();
        for (ResolveInfo r : apps) names.put(r, String.valueOf(r.loadLabel(pm)));
        Collections.sort(apps, (x, y) -> rank(x) != rank(y) ? rank(x) - rank(y) : names.get(x).compareToIgnoreCase(names.get(y)));
        List<String> out = new ArrayList<>();
        for (ResolveInfo r : apps) if (out.size() < 5) out.add(r.activityInfo.packageName);
        return out;
    }

    private static int rank(ResolveInfo r) {
        ApplicationInfo a = r.activityInfo.applicationInfo;
        return (a.category == ApplicationInfo.CATEGORY_VIDEO ? 0 : 2) + ((a.flags & ApplicationInfo.FLAG_SYSTEM) != 0 ? 1 : 0);
    }

    static void setDock(Context c, List<String> dock) {
        sp(c).edit().putString("dock", TextUtils.join(",", dock)).apply();
        bump(c);
    }

    static void resetDock(Context c) {
        sp(c).edit().remove("dock").apply();
        bump(c);
    }

    // ---- apps hidden by the user 

    static Set<String> userHidden(Context c) {
        return new HashSet<>(sp(c).getStringSet("hidden", Collections.<String>emptySet()));
    }

    static void setHidden(Context c, String pkg, boolean hide) {
        Set<String> h = userHidden(c);
        if (hide) h.add(pkg); else h.remove(pkg);
        sp(c).edit().putStringSet("hidden", h).apply();
        if (hide) {
            List<String> d = dock(c);
            if (d.remove(pkg)) sp(c).edit().putString("dock", TextUtils.join(",", d)).apply();
        }
        bump(c);
    }

    // ---- simple values

    static String str(Context c, String key, String def) { return sp(c).getString(key, def); }

    /** Minutes before an idle home screen shows only its wallpaper, unless chosen otherwise. */
    static final int SHOWCASE = 3;

    /** Home screen buttons, in order: preference id and name. "qr" is the phone remote. */
    static final String[][] BUTTONS = {{"qr", "Phone remote (QR code)"}, {"inputs", "Inputs"}, {"wifi", "Wi-Fi"}, {"wallpaper", "Next wallpaper"},
            {"saver", "Screensaver"}, {"sleep", "Sleep timer"}, {"settings", "Settings"}, {"customize", "Customize"}};

    /** Is this home button shown? Customize comes back if Settings, the other way to it, is hidden too. */
    static boolean button(Context c, String id) {
        boolean first = !(id.equals("wifi") || id.equals("sleep") || id.equals("customize")); // few enough to leave room for the date
        return bool(c, "btn_" + id, first) || (id.equals("customize") && !bool(c, "btn_settings", true));
    }

    static boolean bool(Context c, String key, boolean def) { return sp(c).getBoolean(key, def); }

    static int integer(Context c, String key, int def) { return sp(c).getInt(key, def); }

    static void put(Context c, String key, String v) { sp(c).edit().putString(key, v).apply(); bump(c); }

    static void put(Context c, String key, boolean v) { sp(c).edit().putBoolean(key, v).apply(); bump(c); }

    static void put(Context c, String key, int v) { sp(c).edit().putInt(key, v).apply(); bump(c); }

    static int accent(Context c) {
        int i = integer(c, "accent", 0);
        return ACCENT_COLORS[Math.max(0, Math.min(ACCENT_COLORS.length - 1, i))];
    }
}
