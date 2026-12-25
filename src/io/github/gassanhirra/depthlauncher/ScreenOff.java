package io.github.gassanhirra.depthlauncher;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * "Turn the TV off after": the TV's own inactivity timer (Settings › Energy saver › When inactive).
 * It counts from the last button press, and a playing video (or any app keeping the screen on)
 * holds it off. Changing it needs WRITE_SECURE_SETTINGS, which only you can grant, over ADB.
 */
final class ScreenOff {
    private ScreenOff() { }

    static final int NEVER = -1;
    static final String[] KEYS = {"10", "30", "60", "120", "-1"};
    static final String[] NAMES = {"10 minutes", "30 minutes", "1 hour", "2 hours", "Never"};
    static final String GRANT = "pm grant io.github.gassanhirra.depthlauncher android.permission.WRITE_SECURE_SETTINGS";
    private static final String SETTING = "sleep_timeout", WATCHING = "attentive_timeout";

    static boolean allowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    private static int millis(int minutes) { return minutes == NEVER ? -1 : minutes * 60_000; }

    private static int read(Context c, String name) {
        try { return Settings.Secure.getInt(c.getContentResolver(), name, 0); } catch (RuntimeException e) { return 0; }
    }

    /** What the TV is really set to, in minutes; NEVER; or 0 if unknown. */
    static int current(Context c) {
        int ms = read(c, SETTING);
        if (ms <= 0) return ms < 0 ? NEVER : 0;
        return ms % 60_000 == 0 ? ms / 60_000 : (ms + 61_000) / 60_000; // some TVs set it a minute short, to warn first
    }

    static String describe(int minutes) {
        if (minutes == NEVER) return "Never";
        if (minutes == 0) return "TV default";
        if (minutes % 60 == 0) return minutes / 60 + (minutes == 60 ? " hour" : " hours");
        return minutes + " minutes";
    }

    /** The TV's separate "When watching" limit is on, so even "Never" can end in standby. */
    static boolean watchingLimit(Context c) { return read(c, WATCHING) > 0; }

    /** Applies the saved choice. If the permission is missing, it is applied once it has been granted. */
    static boolean apply(Context c) {
        int m = Prefs.integer(c, "screenOff", 0);
        if (m == 0) return false;
        boolean ok = false;
        try {
            ok = allowed(c) && Settings.Secure.putInt(c.getContentResolver(), SETTING, millis(m));
        } catch (RuntimeException ignored) { }
        Prefs.sp(c).edit().putBoolean("syncOffPending", !ok).apply(); // "sync…" keys stay on this TV
        return ok;
    }

    static void applyPending(Context c) { if (Prefs.bool(c, "syncOffPending", false)) apply(c); }
}
