package io.github.gassanhirra.depthlauncher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Keeps the home screen's settings the same on every TV
 * in the house that runs this launcher.
 *
 * <p>Each TV finds the others with mDNS (service {@value #TYPE}) and remembers their addresses.
 * When a setting changes, the TV connects to each peer on port {@value #PORT}, sends its whole
 * state, and gets the peer's whole state back, so one connection syncs both ways. Every setting
 * carries the time it last changed, and the newer value wins. Messages are encrypted with
 * a key made from the household's code, so only TVs with the same code can take part, and only on
 * the local network.
 *
 * <p>Caches and things that belong to one TV (the wallpaper position, recently watched, sleep
 * timer, weather readings, downloaded lists) never sync.
 */
final class LanSync {
    private LanSync() { }

    static final int PORT = 47822;
    static final String TYPE = "_depthlauncher._tcp.";
    private static final long PERIOD_MS = 15 * 60_000L, DEBOUNCE_MS = 1500;

    private static Context app;
    private static Handler bg;
    private static SharedPreferences meta;
    private static ServerSocket server;
    private static NsdManager nsd;
    private static volatile boolean started;
    /** Keys just written from a peer, so the change listener doesn't stamp them as ours. */
    private static final Map<String, Long> fromPeer = new ConcurrentHashMap<>();

    static volatile String status = "Looking for other TVs…";
    static volatile long lastSync;
    /** Set by the home screen while it is visible, to redraw when a peer changed something. */
    static volatile Runnable onApplied;

    /** Not synced: caches, per-TV state and things that change by themselves. */
    static boolean localOnly(String k) {
        switch (k) {
            case "rev": case "wallIndex": case "watched": case "recent": case "sleepAt": case "bootSeen":
            case "wxTemp": case "wxCode": case "wxTime": case "wxTempUnit": case "wxDaily":
            case "artList": case "artSeen": case "artTime": case "artPage": case "artEnd":
            case "whList": case "whKey": case "whTime": case "syncOn":
            case "wpList": case "wpKey": case "wpTime":
                return true;
            default:
                return k.startsWith("sync");
        }
    }

    static boolean enabled(Context c) { return Prefs.bool(c, "syncOn", false); }

    static synchronized void start(Context c) {
        if (started) return;
        app = c.getApplicationContext();
        if (!enabled(app)) { status = "Off"; return; }
        started = true;
        status = "Looking for other TVs…";
        ScreenOff.applyPending(app);
        meta = app.getSharedPreferences("tvsync", Context.MODE_PRIVATE);
        if (meta.getString("dev", null) == null) {
            // First run: everything already set counts as "set long ago", so a TV that has
            // actually been customised wins over a brand-new one for every setting.
            SharedPreferences.Editor e = meta.edit().putString("dev", UUID.randomUUID().toString());
            for (String k : Prefs.sp(app).getAll().keySet()) if (!localOnly(k)) e.putLong("ts_" + k, 1);
            e.apply();
        }
        HandlerThread t = new HandlerThread("lansync");
        t.start();
        bg = new Handler(t.getLooper());
        Prefs.sp(app).registerOnSharedPreferenceChangeListener(prefListener);
        new Thread(LanSync::serve, "lansync-server").start();
        bg.post(LanSync::advertise);
        bg.postDelayed(periodic, 4000);
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { syncSoon(3000); }
        }, f);
    }

    /** Something changed here: tell the other TVs shortly. */
    static void syncSoon(long delay) {
        if (bg == null) return;
        bg.removeCallbacks(syncAll);
        bg.postDelayed(syncAll, delay);
    }

    private static final Runnable syncAll = LanSync::syncWithPeers;
    private static final Runnable periodic = new Runnable() {
        @Override public void run() { syncWithPeers(); bg.postDelayed(this, PERIOD_MS); }
    };

    private static final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (sp, key) -> {
        if (key == null || localOnly(key)) return;
        if (fromPeer.remove(key) != null) return;
        if (!enabled(app)) return;
        meta.edit().putLong("ts_" + key, System.currentTimeMillis()).apply();
        syncSoon(DEBOUNCE_MS);
    };

    // ---------------------------------------------------------------- state

    private static JSONObject state() throws Exception {
        JSONObject items = new JSONObject();
        Map<String, ?> all = Prefs.sp(app).getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            String k = e.getKey();
            if (localOnly(k)) continue;
            JSONObject o = encode(e.getValue());
            if (o == null) continue;
            items.put(k, o.put("ts", meta.getLong("ts_" + k, 0)));
        }
        // Settings removed here (back to default) travel as a removal.
        for (Map.Entry<String, ?> e : meta.getAll().entrySet()) {
            String k = e.getKey();
            if (!k.startsWith("ts_")) continue;
            String key = k.substring(3);
            if (!all.containsKey(key) && !localOnly(key))
                items.put(key, new JSONObject().put("t", "x").put("ts", (Long) e.getValue()));
        }
        JSONObject s = new JSONObject().put("dev", meta.getString("dev", "")).put("items", items);
        return s;
    }

    private static JSONObject encode(Object v) throws Exception {
        JSONObject o = new JSONObject();
        if (v instanceof String) return o.put("t", "s").put("v", v);
        if (v instanceof Boolean) return o.put("t", "b").put("v", v);
        if (v instanceof Integer) return o.put("t", "i").put("v", v);
        if (v instanceof Long) return o.put("t", "l").put("v", v);
        if (v instanceof Float) return o.put("t", "f").put("v", (double) (Float) v);
        if (v instanceof Set) return o.put("t", "set").put("v", new JSONArray((Set<?>) v));
        return null;
    }

    /** Applies the peer's newer settings. Returns how many changed. */
    private static int merge(JSONObject peer) throws Exception {
        JSONObject items = peer.optJSONObject("items");
        int changed = 0;
        if (items != null) {
            SharedPreferences.Editor ed = Prefs.sp(app).edit();
            SharedPreferences.Editor me = meta.edit();
            boolean weather = false, screenOff = false;
            for (Iterator<String> it = items.keys(); it.hasNext(); ) {
                String k = it.next();
                if (localOnly(k)) continue;
                JSONObject o = items.getJSONObject(k);
                long ts = o.optLong("ts", 0);
                if (ts <= meta.getLong("ts_" + k, 0)) continue;
                me.putLong("ts_" + k, ts);
                Object v = decode(o);
                if (v == BAD) continue;
                Object cur = Prefs.sp(app).getAll().get(k);
                if (v == null ? cur == null : v.equals(cur)) continue; // same value: only the time moves
                fromPeer.put(k, ts);
                write(ed, k, v);
                if (k.startsWith("wx")) weather = true;
                if (k.equals("screenOff")) screenOff = true;
                if (k.equals("wallSource") || k.equals("artCol") || k.startsWith("wh") || k.startsWith("wp")) ed.remove("wallIndex");
                changed++;
            }
            me.commit();
            if (changed > 0) {
                if (weather) ed.remove("wxTime");
                ed.commit();
                Prefs.bump(app);
                if (screenOff) ScreenOff.apply(app);
            }
        }
        if (changed > 0) {
            Runnable r = onApplied;
            if (r != null) new Handler(Looper.getMainLooper()).post(r);
        }
        return changed;
    }

    // ---------------------------------------------------------------- network

    private static final String ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // without I O 0 1
    private static String keyFor = "";
    private static SecretKeySpec key;

    /** This household's code: the same one has to be entered on every TV. Made up here the first time. */
    static String code(Context c) {
        String s = Prefs.str(c, "syncCode", "");
        if (s.isEmpty()) {
            SecureRandom r = new SecureRandom();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i++) b.append(ABC.charAt(r.nextInt(ABC.length())));
            Prefs.sp(c).edit().putString("syncCode", s = b.toString()).apply();
        }
        return s.substring(0, 4) + "-" + s.substring(4, 8) + "-" + s.substring(8);
    }

    /** False if it can't be a code. */
    static boolean setCode(Context c, String typed) {
        String s = typed.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (s.length() != 12) return false;
        Prefs.sp(c).edit().putString("syncCode", s).apply();
        forget(c);
        return true;
    }

    private static synchronized SecretKeySpec key() throws Exception {
        String s = code(app);
        if (!s.equals(keyFor)) {
            byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(s.toCharArray(),
                    "DepthLauncher sync".getBytes(StandardCharsets.UTF_8), 60_000, 256)).getEncoded();
            key = new SecretKeySpec(k, "AES");
            keyFor = s;
        }
        return key;
    }

    /** One line: the message, encrypted. Only a TV with the same code can read it or make one. */
    private static String frame(JSONObject o) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV(), body = c.doFinal(o.toString().getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(iv, Base64.NO_WRAP) + " " + Base64.encodeToString(body, Base64.NO_WRAP) + "\n";
    }

    /** Null if it wasn't made with our code. */
    private static JSONObject unframe(String line) throws Exception {
        String[] p = line == null ? new String[0] : line.split(" ");
        if (p.length != 2) return null;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
            return new JSONObject(new String(c.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean local(InetAddress a) {
        return a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isLoopbackAddress();
    }

    private static void serve() {
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(PORT));
            while (true) {
                Socket s = server.accept();
                new Thread(() -> handle(s), "lansync-peer").start();
            }
        } catch (Exception e) {
            status = "Sync can't listen: " + e.getMessage();
        }
    }

    private static void handle(Socket s) {
        try (Socket sock = s) {
            if (!local(sock.getInetAddress()) || !enabled(app)) return;
            sock.setSoTimeout(10_000);
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            JSONObject peer = unframe(in.readLine());
            if (peer == null || meta.getString("dev", "").equals(peer.optString("dev"))) return;
            int n;
            synchronized (LanSync.class) {
                n = merge(peer);
                OutputStream out = sock.getOutputStream();
                out.write(frame(state()).getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            remember(sock.getInetAddress().getHostAddress());
            done(n);
        } catch (Exception ignored) { }
    }

    private static void syncWithPeers() {
        if (!enabled(app)) { status = "Off"; return; }
        Set<String> peers = new HashSet<>(meta.getStringSet("peers", new HashSet<>()));
        if (peers.isEmpty()) { status = "Looking for other TVs…"; return; }
        int ok = 0, changed = 0;
        boolean wrong = false;
        for (String host : peers) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, PORT), 3000);
                s.setSoTimeout(10_000);
                OutputStream out = s.getOutputStream();
                synchronized (LanSync.class) { out.write(frame(state()).getBytes(StandardCharsets.UTF_8)); }
                out.flush();
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                JSONObject peer = unframe(in.readLine());
                if (peer == null) { status = "The other TV has a different sync code"; wrong = true; continue; }
                synchronized (LanSync.class) { changed += merge(peer); }
                ok++;
            } catch (Exception ignored) { }
        }
        if (ok > 0) done(changed);
        else if (!wrong) status = "Other TV not reachable (off or asleep)";
    }

    private static void done(int changed) {
        lastSync = System.currentTimeMillis();
        Set<String> peers = meta.getStringSet("peers", new HashSet<>());
        status = "In sync with " + TextUtils.join(", ", peers);
    }

    private static void remember(String host) {
        Set<String> peers = new HashSet<>(meta.getStringSet("peers", new HashSet<>()));
        if (peers.add(host)) meta.edit().putStringSet("peers", peers).apply();
    }

    private static void advertise() {
        try {
            nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            if (nsd == null) return;
            NsdServiceInfo me = new NsdServiceInfo();
            me.setServiceName("depthlauncher-" + meta.getString("dev", "x").substring(0, 8));
            me.setServiceType(TYPE);
            me.setPort(PORT);
            nsd.registerService(me, NsdManager.PROTOCOL_DNS_SD, new NsdManager.RegistrationListener() {
                @Override public void onRegistrationFailed(NsdServiceInfo s, int e) { }
                @Override public void onUnregistrationFailed(NsdServiceInfo s, int e) { }
                @Override public void onServiceRegistered(NsdServiceInfo s) { }
                @Override public void onServiceUnregistered(NsdServiceInfo s) { }
            });
            String mine = me.getServiceName();
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, new NsdManager.DiscoveryListener() {
                @Override public void onStartDiscoveryFailed(String t, int e) { }
                @Override public void onStopDiscoveryFailed(String t, int e) { }
                @Override public void onDiscoveryStarted(String t) { }
                @Override public void onDiscoveryStopped(String t) { }
                @Override public void onServiceLost(NsdServiceInfo s) { }
                @Override public void onServiceFound(NsdServiceInfo s) {
                    if (s.getServiceName() == null || s.getServiceName().startsWith(mine)) return;
                    resolve(s);
                }
            });
        } catch (Exception ignored) { }
    }

    private static void resolve(NsdServiceInfo s) {
        try {
            nsd.resolveService(s, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int e) {
                    // Only one resolve may run at a time; try again shortly.
                    if (e == NsdManager.FAILURE_ALREADY_ACTIVE) bg.postDelayed(() -> resolve(s), 1500);
                }
                @Override public void onServiceResolved(NsdServiceInfo i) {
                    InetAddress h = i.getHost();
                    if (h == null || !local(h) || h.getHostAddress().contains(":")) return;
                    remember(h.getHostAddress());
                    syncSoon(500);
                }
            });
        } catch (Exception ignored) { }
    }

    /** The other TVs this one knows about. */
    static Set<String> peers(Context c) {
        return c.getSharedPreferences("tvsync", Context.MODE_PRIVATE).getStringSet("peers", new HashSet<>());
    }

    static void forget(Context c) {
        c.getSharedPreferences("tvsync", Context.MODE_PRIVATE).edit().remove("peers").apply();
        status = "Looking for other TVs…";
    }

    private static final Object BAD = new Object();

    /** A synced value: String, Boolean, Integer, Long, Float, Set, null for "removed", or BAD. */
    private static Object decode(JSONObject o) throws Exception {
        switch (o.getString("t")) {
            case "s": return o.getString("v");
            case "b": return o.getBoolean("v");
            case "i": return o.getInt("v");
            case "l": return o.getLong("v");
            case "f": return (float) o.getDouble("v");
            case "set": {
                JSONArray a = o.getJSONArray("v");
                Set<String> s = new HashSet<>();
                for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
                return s;
            }
            case "x": return null;
            default: return BAD;
        }
    }

    @SuppressWarnings("unchecked")
    private static void write(SharedPreferences.Editor ed, String k, Object v) {
        if (v == null) ed.remove(k);
        else if (v instanceof String) ed.putString(k, (String) v);
        else if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
        else if (v instanceof Integer) ed.putInt(k, (Integer) v);
        else if (v instanceof Long) ed.putLong(k, (Long) v);
        else if (v instanceof Float) ed.putFloat(k, (Float) v);
        else if (v instanceof Set) ed.putStringSet(k, (Set<String>) v);
    }

}
