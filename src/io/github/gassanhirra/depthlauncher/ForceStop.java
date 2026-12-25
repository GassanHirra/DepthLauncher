package io.github.gassanhirra.depthlauncher;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.util.List;

/**
 * Force stop. Android only lets the TV's Settings app do this, so "Force stop" opens the app's
 * page there. If you turn this helper on (Settings › Accessibility), it presses Force stop and OK
 * on that page and returns home. It can only see the TV's Settings app (see res/xml/force_stop.xml)
 * and does nothing except in the few seconds after you pick Force stop in the menu.
 */
public class ForceStop extends AccessibilityService {
    private static final String TV_SETTINGS = "com.android.tv.settings";
    private static final long WINDOW_MS = 10_000, NOT_RUNNING_MS = 3000;

    private static String label;       // the app being stopped; null when idle
    private static String pkg;
    private static long armedAt;
    private static boolean pressed;    // Force stop pressed, waiting for the confirmation

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable check = this::step;

    static boolean enabled(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (s == null) return false;
        ComponentName me = new ComponentName(c, ForceStop.class);
        for (String p : s.split(":")) if (me.equals(ComponentName.unflattenFromString(p))) return true;
        return false;
    }

    /** The intent to launch for {@code target}; arms the helper if it's on. */
    static Intent request(Context c, String target, String appLabel) {
        if (enabled(c)) { label = appLabel; pkg = target; armedAt = SystemClock.uptimeMillis(); pressed = false; }
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + target))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (label == null) return;
        handler.removeCallbacks(check);
        handler.postDelayed(check, 250); // let the page settle
    }

    @Override public void onInterrupt() { label = null; }

    private void step() {
        if (label == null) return;
        long age = SystemClock.uptimeMillis() - armedAt;
        if (age > WINDOW_MS) {
            Toast.makeText(this, "Couldn't press Force stop. Choose it on this page", Toast.LENGTH_LONG).show();
            label = null;
            return;
        }
        handler.removeCallbacks(check);
        handler.postDelayed(check, 500);
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !TV_SETTINGS.contentEquals(String.valueOf(root.getPackageName()))) return;
        if (pressed) {
            // Only confirm the force stop question itself, never another dialog.
            if (find(root, string("device_apps_app_management_force_stop_desc", "If you force stop an app, it may misbehave.")) != null) {
                if (click(find(root, string("settings_ok", "OK")))) finish(label + " stopped");
                return;
            }
        }
        if (find(root, pkg) == null && find(root, label) == null) return; // not this app's page (yet)
        AccessibilityNodeInfo stop = find(root, string("device_apps_app_management_force_stop", "Force stop"));
        AccessibilityNodeInfo row = stop;
        while (row != null && !row.isClickable()) row = row.getParent();
        // Settings ignores a press on a row that isn't highlighted, so highlight it first and press on the next look.
        if (row != null && !row.isFocused()) row.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        else if (row != null) pressed = row.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        else if (stop != null || pressed) return; // the confirmation is on its way
        else if (age > NOT_RUNNING_MS) finish(label + " isn't running");
    }

    private void finish(String message) {
        label = null;
        handler.removeCallbacks(check);
        handler.postDelayed(() -> {
            performGlobalAction(GLOBAL_ACTION_HOME);
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }, 600);
    }

    /** The TV Settings app's own wording, in the TV's language. */
    private String string(String name, String fallback) {
        try {
            Resources r = getPackageManager().getResourcesForApplication(TV_SETTINGS);
            int id = r.getIdentifier(name, "string", TV_SETTINGS);
            return id == 0 ? fallback : r.getString(id);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String text) {
        List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByText(text);
        for (AccessibilityNodeInfo n : hits)
            if (n.getText() != null && n.isVisibleToUser() && text.trim().equalsIgnoreCase(n.getText().toString().trim())) return n;
        return null;
    }

    private static boolean click(AccessibilityNodeInfo n) {
        for (; n != null; n = n.getParent()) if (n.isClickable()) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        return false;
    }
}
