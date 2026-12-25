package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** App folders on the home screen. Kept as one JSON setting, so they sync and back up like the rest. */
final class Folders {
    private Folders() { }

    static final String PREFIX = "folder:";

    static final class Folder {
        String id, name;
        final List<String> apps = new ArrayList<>();
        String key() { return PREFIX + id; }
    }

    static List<Folder> all(Context c) {
        List<Folder> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Prefs.str(c, "folders", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Folder f = new Folder();
                f.id = o.getString("id");
                f.name = o.getString("name");
                JSONArray p = o.getJSONArray("apps");
                for (int k = 0; k < p.length(); k++) f.apps.add(p.getString(k));
                out.add(f);
            }
        } catch (JSONException ignored) { }
        return out;
    }

    private static void save(Context c, List<Folder> list) {
        JSONArray a = new JSONArray();
        List<String> dock = Prefs.dock(c);
        boolean dockChanged = false;
        try {
            for (Folder f : list) {
                if (f.apps.isEmpty()) { dockChanged |= dock.remove(f.key()); continue; } // the last app left: the folder goes too
                a.put(new JSONObject().put("id", f.id).put("name", f.name).put("apps", new JSONArray(f.apps)));
            }
        } catch (JSONException e) { return; }
        if (dockChanged) Prefs.setDock(c, dock);
        Prefs.put(c, "folders", a.toString());
    }

    /** Put an app in a folder (id null: a new one called name); it leaves the dock and any other folder. Returns the folder's key. */
    static String add(Context c, String pkg, String id, String name) {
        List<Folder> list = all(c);
        Folder to = null;
        for (Folder f : list) { f.apps.remove(pkg); if (f.id.equals(id)) to = f; }
        if (to == null) {
            to = new Folder();
            to.id = Long.toString(System.currentTimeMillis(), 36);
            to.name = name;
            list.add(to);
        }
        to.apps.add(pkg);
        List<String> dock = Prefs.dock(c);
        if (dock.remove(pkg)) Prefs.setDock(c, dock);
        save(c, list);
        return to.key();
    }

    /** Take an app out of whichever folder has it. */
    static void takeOut(Context c, String pkg) {
        List<Folder> list = all(c);
        boolean found = false;
        for (Folder f : list) found |= f.apps.remove(pkg);
        if (found) save(c, list);
    }

    static void rename(Context c, String key, String name) {
        List<Folder> list = all(c);
        for (Folder f : list) if (f.key().equals(key)) f.name = name;
        save(c, list);
    }

    /** Remove a folder; its apps go back to All apps. */
    static void remove(Context c, String key) {
        List<Folder> list = all(c);
        for (Folder f : list) if (f.key().equals(key)) f.apps.clear();
        save(c, list);
    }

    /** The folder's picture: its first four apps, small. */
    static Bitmap art(List<Drawable> pics, boolean square) {
        int w = square ? 240 : 480, h = square ? 240 : 270, gap = 18, padX = square ? 30 : 48, padY = square ? 30 : 27;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        if (!square) c.drawColor(0xFF2B2D34);
        Paint empty = new Paint(Paint.ANTI_ALIAS_FLAG);
        empty.setColor(0x14FFFFFF);
        float cw = (w - 2 * padX - gap) / 2f, ch = (h - 2 * padY - gap) / 2f;
        for (int i = 0; i < 4; i++) {
            float x = padX + (i % 2) * (cw + gap), y = padY + (i / 2) * (ch + gap);
            RectF r = new RectF(x, y, x + cw, y + ch);
            if (i >= pics.size()) { c.drawRoundRect(r, 12, 12, empty); continue; }
            Drawable d = pics.get(i).getConstantState() == null ? pics.get(i) : pics.get(i).getConstantState().newDrawable().mutate();
            int save = c.save();
            Path clip = new Path();
            clip.addRoundRect(r, 12, 12, Path.Direction.CW);
            c.clipPath(clip);
            c.drawRoundRect(r, 12, 12, empty);
            float iw = Math.max(1, d.getIntrinsicWidth()), ih = Math.max(1, d.getIntrinsicHeight());
            boolean wide = iw > ih * 1.2f;
            float s = wide ? Math.max(cw / iw, ch / ih) : Math.min(cw / iw, ch / ih); // banners fill, icons fit
            float dw = iw * s, dh = ih * s, cx = r.centerX(), cy = r.centerY();
            d.setBounds(Math.round(cx - dw / 2), Math.round(cy - dh / 2), Math.round(cx + dw / 2), Math.round(cy + dh / 2));
            d.draw(c);
            c.restoreToCount(save);
        }
        return b;
    }
}
