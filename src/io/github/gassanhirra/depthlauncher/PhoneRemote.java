package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.Semaphore;

/**
 * The web page behind the QR code on the home screen: a remote control for the phone. Served by the
 * TV itself, to the home network only, and only under the secret path that is in the QR code.
 */
final class PhoneRemote {
    private PhoneRemote() { }

    static final int PORT = 8766;
    private static final String ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // 32, without I O 0 1
    private static final Semaphore SLOTS = new Semaphore(16);
    private static Context app;
    private static volatile String token = "";
    private static boolean started;

    static boolean enabled(Context c) { return Prefs.bool(c, "phoneRemote", true); }

    static synchronized void start(Context c) {
        if (started) return;
        started = true;
        app = c.getApplicationContext();
        SharedPreferences sp = app.getSharedPreferences("phoneremote", Context.MODE_PRIVATE);
        token = sp.getString("token", "");
        if (token.isEmpty()) newToken(app);
        new Thread(PhoneRemote::serve, "phone-remote").start();
    }

    /** A new link; phones that have the old one can't use it any more. */
    static void newToken(Context c) {
        SecureRandom r = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(ABC.charAt(r.nextInt(32)));
        token = b.toString();
        c.getSharedPreferences("phoneremote", Context.MODE_PRIVATE).edit().putString("token", token).apply();
    }

    /** The address for the QR code, or "" without a network. In capitals: that makes a simpler code. */
    static String url(Context c) {
        String ip = address(c);
        return ip.isEmpty() || token.isEmpty() ? "" : "HTTP://" + ip + ":" + PORT + "/" + token;
    }

    /** This TV's address on the home network, or "". */
    static String address(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
        if (lp != null) for (LinkAddress a : lp.getLinkAddresses())
            if (a.getAddress() instanceof Inet4Address) return a.getAddress().getHostAddress();
        return "";
    }

    private static void serve() {
        while (true) {
            try (ServerSocket server = new ServerSocket()) {
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(PORT));
                while (true) {
                    Socket s = server.accept();
                    if (!SLOTS.tryAcquire()) { s.close(); continue; }
                    new Thread(() -> {
                        try { talk(s); } finally { SLOTS.release(); }
                    }, "phone-remote-client").start();
                }
            } catch (IOException e) {
                Log.w("depthlauncher", "phone remote: " + e);
                try { Thread.sleep(30_000); } catch (InterruptedException x) { return; }
            }
        }
    }

    private static void talk(Socket s) {
        try (Socket sock = s) {
            InetAddress from = sock.getInetAddress();
            if (!from.isSiteLocalAddress() && !from.isLinkLocalAddress() && !from.isLoopbackAddress()) return;
            sock.setSoTimeout(30_000);
            sock.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            while (true) { // the page keeps its connection open, so presses arrive without delay
                String first = line(in);
                if (first == null) return;
                int length = 0;
                for (String h = line(in); ; h = line(in)) {
                    if (h == null) return;
                    if (h.isEmpty()) break;
                    if (h.toLowerCase(Locale.ROOT).startsWith("content-length:")) length = Integer.parseInt(h.substring(15).trim());
                }
                if (length < 0 || length > 2000) return;
                byte[] body = new byte[length];
                for (int at = 0; at < length; ) {
                    int n = in.read(body, at, length - at);
                    if (n < 0) return;
                    at += n;
                }
                String[] r = first.split(" ");
                if (r.length < 2 || !enabled(app)) return;
                answer(out, r[0], r[1], new String(body, StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException ignored) { }
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0 || b.size() > 8000) return null;
            if (c != '\r') b.write(c);
        }
        return b.toString("UTF-8");
    }

    private static void answer(OutputStream out, String method, String path, String body) throws IOException {
        String[] p = path.split("/"); // "", token, action
        boolean ok = p.length >= 2 && MessageDigest.isEqual(p[1].toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
        if (!ok) { send(out, 404, "text/plain", "Scan the QR code on the TV again.".getBytes(StandardCharsets.UTF_8)); return; }
        if (p.length == 2 && "GET".equals(method)) { send(out, 200, "text/html", page()); return; }
        if (p.length == 4 && "icon".equals(p[2]) && "GET".equals(method)) {
            byte[] png = PhoneMedia.picture(app, p[3]);
            send(out, png == null ? 404 : 200, "image/png", png == null ? new byte[0] : png);
            return;
        }
        if (p.length != 3 || !"POST".equals(method)) { send(out, 404, "text/plain", new byte[0]); return; }
        String error = "";
        JSONObject more = new JSONObject();
        try {
        switch (p[2]) {
            case "hello": error = TvKeys.ready() ? "" : "setup"; break;
            case "key": error = key(body.trim()); break;
            case "type": error = TvKeys.type(body); break;
            case "setup": error = openSetting(); break;
            case "apps": more.put("apps", PhoneMedia.list(app)); break;
            case "open": error = PhoneMedia.open(app, body.trim()); break;
            case "now": more = PhoneMedia.now(app); break;
            case "seek": error = PhoneMedia.seek(app, body.trim()); break;
            case "link": error = PhoneMedia.link(app, body); break;
            default: send(out, 404, "text/plain", new byte[0]); return;
        }
        more.put("error", error);
        } catch (org.json.JSONException ignored) { }
        String json = more.toString();
        send(out, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
    }

    /** A key code, or "hold" for holding OK. */
    private static String key(String body) {
        if (body.equals("hold")) return TvKeys.hold();
        try { return TvKeys.press(app, Integer.parseInt(body)); }
        catch (NumberFormatException e) { return "Unknown button"; }
    }

    /** Show the Accessibility settings on the TV, where you turn the remote on. */
    private static String openSetting() {
        try {
            app.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return "";
        } catch (RuntimeException e) { return "Open Settings, then Accessibility, on the TV"; }
    }

    private static byte[] page() throws IOException {
        try (InputStream in = app.getAssets().open("remote.html")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        String h = "HTTP/1.1 " + code + (code == 200 ? " OK" : " Not Found") + "\r\nContent-Type: " + type + "; charset=utf-8\r\nContent-Length: " + body.length
                + "\r\nCache-Control: " + (type.startsWith("image") && code == 200 ? "private, max-age=86400" : "no-store") + "\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\n\r\n";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(h.getBytes(StandardCharsets.UTF_8));
        b.write(body);
        out.write(b.toByteArray());
        out.flush();
    }
}
