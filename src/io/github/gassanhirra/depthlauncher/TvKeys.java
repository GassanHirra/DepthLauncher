package io.github.gassanhirra.depthlauncher;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Presses remote-control buttons for the phone remote. Android only lets an accessibility service
 * do that in other apps, and only after you turn it on in the TV's Accessibility settings.
 * It listens to nothing. It looks at the screen only to find the selected item when you hold OK
 * and the selected text field when you type (and, before Android 13, to move the selection).
 */
public final class TvKeys extends AccessibilityService {
    private static volatile TvKeys on;

    static boolean ready() { return on != null; }

    @Override protected void onServiceConnected() { on = this; }
    @Override public boolean onUnbind(android.content.Intent i) { on = null; return false; }
    @Override public void onDestroy() { on = null; super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }

    /** Press a button. Returns "" or what went wrong ("setup": the service is off). */
    static String press(Context c, int key) {
        AudioManager am = c.getSystemService(AudioManager.class);
        TvKeys s = on;
        if (s == null) return "setup";
        boolean ok;
        switch (key) {
            case KeyEvent.KEYCODE_VOLUME_UP: am.adjustSuggestedStreamVolume(AudioManager.ADJUST_RAISE, AudioManager.STREAM_MUSIC, AudioManager.FLAG_SHOW_UI); return "";
            case KeyEvent.KEYCODE_VOLUME_DOWN: am.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER, AudioManager.STREAM_MUSIC, AudioManager.FLAG_SHOW_UI); return "";
            case KeyEvent.KEYCODE_VOLUME_MUTE: am.adjustSuggestedStreamVolume(AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.STREAM_MUSIC, AudioManager.FLAG_SHOW_UI); return "";
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                long t = SystemClock.uptimeMillis();
                am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, key, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, key, 0));
                return "";
            case KeyEvent.KEYCODE_POWER: return power(c, s);
            case KeyEvent.KEYCODE_HOME: ok = s.performGlobalAction(GLOBAL_ACTION_HOME); break;
            case KeyEvent.KEYCODE_BACK: ok = s.performGlobalAction(GLOBAL_ACTION_BACK); break;
            case KeyEvent.KEYCODE_DPAD_UP: ok = s.move(GLOBAL_ACTION_DPAD_UP, View.FOCUS_UP); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: ok = s.move(GLOBAL_ACTION_DPAD_DOWN, View.FOCUS_DOWN); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: ok = s.move(GLOBAL_ACTION_DPAD_LEFT, View.FOCUS_LEFT); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: ok = s.move(GLOBAL_ACTION_DPAD_RIGHT, View.FOCUS_RIGHT); break;
            case KeyEvent.KEYCODE_DPAD_CENTER: ok = s.move(GLOBAL_ACTION_DPAD_CENTER, 0); break;
            default: return "Unknown button";
        }
        return ok ? "" : "That button doesn't work here";
    }

    private boolean move(int action, int direction) {
        if (Build.VERSION.SDK_INT >= 33) return performGlobalAction(action);
        // Older Android has no arrow buttons for services: move the selection itself, where the app allows it.
        AccessibilityNodeInfo n = selected();
        if (n == null) return false;
        if (direction == 0) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        AccessibilityNodeInfo to = n.focusSearch(direction);
        return to != null && to.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
    }

    private AccessibilityNodeInfo selected() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        return root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
    }

    /** Hold OK on the selected item. */
    static String hold() {
        TvKeys s = on;
        if (s == null) return "setup";
        Runnable w = MainActivity.wake;
        if (w != null) { w.run(); return ""; }
        for (AccessibilityNodeInfo n = s.selected(); n != null; n = n.getParent())
            if (n.isLongClickable()) return n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) ? "" : "Holding OK doesn't work here";
        return "Holding OK does nothing on this item";
    }

    /** Put text in the selected text field, replacing what is there. */
    static String type(String text) {
        TvKeys s = on;
        if (s == null) return "setup";
        AccessibilityNodeInfo n = s.selected();
        if (n == null || !n.isEditable()) return "Select a text field on the TV first";
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b) ? "" : "This app doesn't accept text from the phone";
    }

    static void wake(Context c) {
        c.getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "depthlauncher:phone-remote").acquire(3000);
    }

    private static String power(Context c, TvKeys s) {
        PowerManager pm = c.getSystemService(PowerManager.class);
        if (!pm.isInteractive()) {
            wake(c);
            return "";
        }
        if (SleepTimer.adminActive(c)) { SleepTimer.sleepNow(c); return ""; }
        return s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) ? "" : "This TV doesn't allow turning off from here";
    }
}
