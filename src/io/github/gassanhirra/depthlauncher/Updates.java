package io.github.gassanhirra.depthlauncher;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * "Check for updates": asks GitHub for the newest release of {@code R.string.github_repo}, and
 * installs its APK if you want it. Only when you press the button; nothing about you or the TV is
 * sent. Android itself refuses an APK that isn't signed with the same key as this one.
 */
final class Updates {
    private Updates() { }

    static final class Release { String version, url, sha256, notes; long size; }

    /** The newer version found, or null. */
    static volatile Release found;
    static volatile String status = "";
    static volatile boolean busy;
    private static Runnable changed;

    static String current(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException e) { return "?"; }
    }

    static boolean allowed(Context c) { return c.getPackageManager().canRequestPackageInstalls(); }

    private static void say(String s) {
        status = s;
        Runnable r = changed;
        if (r != null) new Handler(Looper.getMainLooper()).post(r);
    }

    static synchronized void check(Context c, Runnable onChange) {
        changed = onChange;
        if (busy) return;
        busy = true;
        found = null;
        say("checking…");
        Context app = c.getApplicationContext();
        new Thread(() -> {
            String result;
            try { result = look(app); }
            catch (Exception e) { result = "couldn't reach GitHub. Check the connection and try again"; }
            busy = false;
            say(result);
        }, "update-check").start();
    }

    private static String look(Context c) throws Exception {
        HttpURLConnection h = open(c.getString(R.string.github_api) + "/repos/" + c.getString(R.string.github_repo) + "/releases/latest");
        h.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = h.getResponseCode();
            if (code == 404) return "no public release found on GitHub yet";
            if (code == 403 || code == 429) return "GitHub is busy. Try again in an hour";
            if (code != 200) return "GitHub answered with error " + code;
            JSONObject o;
            try (InputStream in = h.getInputStream()) { o = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8)); }
            Release r = new Release();
            r.version = o.getString("tag_name").replaceFirst("^[vV]", "");
            if (!newer(r.version, current(c))) return "this is the newest version";
            JSONArray files = o.getJSONArray("assets");
            for (int i = 0; i < files.length() && r.url == null; i++) {
                JSONObject a = files.getJSONObject(i);
                if (!a.getString("name").endsWith(".apk")) continue;
                r.url = a.getString("browser_download_url");
                r.size = a.getLong("size");
                String d = a.optString("digest");
                r.sha256 = d.startsWith("sha256:") ? d.substring(7) : "";
            }
            if (r.url == null) return "version " + r.version + " is out, but has no app file to install";
            String notes = o.isNull("body") ? "" : o.optString("body").replaceAll("[#*`]", "").trim();
            r.notes = notes.length() > 600 ? notes.substring(0, 600) + "…" : notes;
            found = r;
            return "version " + r.version + " is available";
        } finally { h.disconnect(); }
    }

    /** 1.10 is newer than 1.9. */
    static boolean newer(String a, String b) {
        String[] x = a.split("[^0-9]+"), y = b.split("[^0-9]+");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0, q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15_000);
        h.setReadTimeout(30_000);
        h.setRequestProperty("User-Agent", "DepthLauncher");
        return h;
    }

    static synchronized void install(Context c, Runnable onChange) {
        changed = onChange;
        Release r = found;
        if (busy || r == null) return;
        busy = true;
        say("downloading " + r.version + "…");
        Context app = c.getApplicationContext();
        new Thread(() -> {
            File f = new File(app.getCacheDir(), "update.apk");
            String result;
            try {
                download(r, f);
                PackageInfo p = app.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
                if (p == null || !app.getPackageName().equals(p.packageName)) throw new IOException("that file isn't DepthLauncher");
                hand(app, f);
                result = "ready to install " + r.version;
            } catch (Exception e) { result = "update failed: " + e.getMessage(); }
            f.delete();
            busy = false;
            say(result);
        }, "update-install").start();
    }

    private static void download(Release r, File f) throws Exception {
        HttpURLConnection h = open(r.url);
        try {
            if (h.getResponseCode() != 200) throw new IOException("GitHub answered with error " + h.getResponseCode());
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long got = 0;
            try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(f)) {
                byte[] b = new byte[65536];
                for (int n; (n = in.read(b)) > 0; got += n) { out.write(b, 0, n); sha.update(b, 0, n); }
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : sha.digest()) hex.append(String.format("%02x", b));
            if (got != r.size || !r.sha256.isEmpty() && !r.sha256.equalsIgnoreCase(hex.toString())) throw new IOException("the download was damaged. Try again");
        } finally { h.disconnect(); }
    }

    /** To Android's installer, which asks you first. */
    private static void hand(Context c, File f) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(c.getPackageName());
        p.setSize(f.length());
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("app", 0, f.length())) {
                byte[] b = new byte[65536];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                s.fsync(out);
            }
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, Result.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE).getIntentSender());
        }
    }

    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
                try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException e) { say("the TV couldn't open its installer"); }
            } else if (s == PackageInstaller.STATUS_FAILURE_ABORTED) say("not installed");
            else if (s != PackageInstaller.STATUS_SUCCESS) say("the TV refused the update: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        }
    }
}
