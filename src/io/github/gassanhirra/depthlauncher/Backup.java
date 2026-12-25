package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Settings backup to /sdcard/Android/data/io.github.gassanhirra.depthlauncher/files/depthlauncher-settings.json.
 * That folder is removed if the launcher is uninstalled, so copy the file to a computer
 * (adb pull) and put it back (adb push) before "Restore".
 */
final class Backup {
    private Backup() { }

    static final String NAME = "depthlauncher-settings.json";

    /** Caches and per-session state that shouldn't travel with a backup. */
    private static boolean skip(String key) {
        return key.equals("rev") || key.equals("wallIndex") || key.equals("watched") || key.equals("recent") || key.equals("bootSeen")
                || key.equals("sleepAt") || key.equals("wxTemp") || key.equals("wxCode")
                || key.equals("wxTime") || key.equals("wxTempUnit") || key.equals("wxDaily");
    }

    static File file(Context c) {
        File dir = c.getExternalFilesDir(null);
        return new File(dir == null ? c.getFilesDir() : dir, NAME);
    }

    static File save(Context c) throws Exception {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> e : Prefs.sp(c).getAll().entrySet()) {
            if (skip(e.getKey())) continue;
            Object v = e.getValue();
            JSONObject o = new JSONObject();
            if (v instanceof String) o.put("t", "s").put("v", v);
            else if (v instanceof Boolean) o.put("t", "b").put("v", v);
            else if (v instanceof Integer) o.put("t", "i").put("v", v);
            else if (v instanceof Long) o.put("t", "l").put("v", v);
            else if (v instanceof Float) o.put("t", "f").put("v", (double) (Float) v);
            else if (v instanceof Set) o.put("t", "set").put("v", new JSONArray((Set<?>) v));
            else continue;
            out.put(e.getKey(), o);
        }
        File f = file(c);
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(out.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    /** Returns false if there's no backup file. */
    static boolean restore(Context c) throws Exception {
        File f = file(c);
        if (!f.exists()) return false;
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
        }
        JSONObject j = new JSONObject(new String(b, StandardCharsets.UTF_8));
        SharedPreferences.Editor ed = Prefs.sp(c).edit();
        for (Iterator<String> it = j.keys(); it.hasNext(); ) {
            String k = it.next();
            if (skip(k)) continue;
            JSONObject o = j.getJSONObject(k);
            switch (o.getString("t")) {
                case "s": ed.putString(k, o.getString("v")); break;
                case "b": ed.putBoolean(k, o.getBoolean("v")); break;
                case "i": ed.putInt(k, o.getInt("v")); break;
                case "l": ed.putLong(k, o.getLong("v")); break;
                case "f": ed.putFloat(k, (float) o.getDouble("v")); break;
                case "set": {
                    JSONArray a = o.getJSONArray("v");
                    Set<String> s = new HashSet<>();
                    for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
                    ed.putStringSet(k, s);
                    break;
                }
                default: break;
            }
        }
        ed.remove("wxTime").apply();
        Prefs.bump(c);
        return true;
    }
}
