package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The names and pictures you gave to apps, in place of their own. */
final class Tiles {
    private Tiles() { }

    static final String ICON = "icon", TEXT = "text", PHOTO = "photo";
    private static final String NAMES = "appNames", ART = "tileArt";
    private static final int W = 480, H = 270;

    private static String get(Context c, String key, String pkg) {
        try { return new JSONObject(Prefs.str(c, key, "{}")).optString(pkg, ""); } catch (JSONException e) { return ""; }
    }

    private static void set(Context c, String key, String pkg, String v) {
        JSONObject o;
        try { o = new JSONObject(Prefs.str(c, key, "{}")); } catch (JSONException e) { o = new JSONObject(); }
        try { if (v == null || v.isEmpty()) o.remove(pkg); else o.put(pkg, v); } catch (JSONException ignored) { }
        Prefs.put(c, key, o.toString());
    }

    // ---- names

    static boolean renamed(Context c, String pkg) { return !get(c, NAMES, pkg).isEmpty(); }

    static String name(Context c, String pkg, CharSequence own) {
        String s = get(c, NAMES, pkg);
        return s.isEmpty() ? String.valueOf(own) : s;
    }

    /** The name of an installed app, or its ID if it is gone. */
    static String name(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try { return name(c, pkg, pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))); }
        catch (PackageManager.NameNotFoundException e) { return name(c, pkg, pkg); }
    }

    /** Null or empty: the app's own name again. */
    static void rename(Context c, String pkg, String s) { set(c, NAMES, pkg, s); }

    /** Every TV app that isn't hidden, by name: package, name. */
    static Map<String, String> apps(Context c) {
        PackageManager pm = c.getPackageManager();
        Map<String, String> found = new LinkedHashMap<>(), out = new LinkedHashMap<>();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)) {
            String p = r.activityInfo.packageName;
            if (!p.equals(c.getPackageName()) && !Prefs.userHidden(c).contains(p) && !found.containsKey(p)) found.put(p, name(c, p, r.loadLabel(pm)));
        }
        List<String> keys = new ArrayList<>(found.keySet());
        Collections.sort(keys, (x, y) -> found.get(x).compareToIgnoreCase(found.get(y)));
        for (String k : keys) out.put(k, found.get(k));
        return out;
    }

    // ---- pictures

    /** "" for the app's own picture, or ICON, TEXT or PHOTO. A photo that isn't on this TV (settings came from another) counts as "". */
    static String art(Context c, String pkg) {
        String k = get(c, ART, pkg);
        return PHOTO.equals(k) && !file(c, pkg).exists() ? "" : k;
    }

    static void setArt(Context c, String pkg, String kind) {
        if (!PHOTO.equals(kind)) file(c, pkg).delete();
        set(c, ART, pkg, kind);
    }

    /** Changes whenever the picture does; for caches. */
    static String version(Context c, String pkg) {
        String k = art(c, pkg);
        return pkg + "|" + k + (PHOTO.equals(k) ? file(c, pkg).lastModified() : TEXT.equals(k) ? name(c, pkg) : "");
    }

    private static File file(Context c, String pkg) {
        File d = new File(c.getFilesDir(), "tiles");
        d.mkdirs();
        return new File(d, pkg + ".png");
    }

    /** Keep a copy of a photo, cut to the tile's shape. Blocking. False if it can't be read. */
    static boolean savePhoto(Context c, String pkg, String src) {
        Bitmap b = MainActivity.decode(c, src, W);
        if (b == null) return false;
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        float s = Math.max(W / (float) b.getWidth(), H / (float) b.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((W - b.getWidth() * s) / 2, (H - b.getHeight() * s) / 2);
        new Canvas(out).drawBitmap(b, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        File f = file(c, pkg), tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { out.compress(Bitmap.CompressFormat.PNG, 100, o); }
        catch (IOException e) { tmp.delete(); return false; }
        return tmp.renameTo(f);
    }

    /** Your picture for an app, or null to use its own. {@code color}: the app's colour, for a tile with its name. */
    static Drawable picture(Context c, String pkg, String label, int color) {
        String k = art(c, pkg);
        Bitmap b = PHOTO.equals(k) ? BitmapFactory.decodeFile(file(c, pkg).getPath()) : TEXT.equals(k) ? named(label, color) : null;
        return b == null ? null : new BitmapDrawable(c.getResources(), b);
    }

    private static Bitmap named(String label, int color) {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.min(hsv[1], 0.7f);
        hsv[2] = 0.55f;
        int top = Color.HSVToColor(hsv);
        hsv[2] = 0.24f;
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, 0, W, H, top, Color.HSVToColor(hsv), Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, p);
        TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(Color.WHITE);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        StaticLayout l;
        float size = 64;
        do { // the largest size at which the name fits on two lines without splitting a word
            t.setTextSize(size);
            l = StaticLayout.Builder.obtain(label, 0, label.length(), t, W - 60).setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build();
            float widest = 0;
            for (String w : label.split(" ")) widest = Math.max(widest, t.measureText(w));
            if (widest <= W - 60 && l.getEllipsisCount(l.getLineCount() - 1) == 0) break;
            size -= 4;
        } while (size >= 32);
        c.translate(30, (H - l.getHeight()) / 2f);
        l.draw(c);
        return b;
    }

    /** Can you uninstall it? Apps that came with the TV can't be. */
    static boolean removable(Context c, String pkg) {
        try { return (c.getPackageManager().getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_SYSTEM) == 0; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }
}
