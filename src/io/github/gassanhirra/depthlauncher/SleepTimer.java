package io.github.gassanhirra.depthlauncher;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * Sleep timer. Apps can't put the TV to sleep on their own; the one public way is a device admin
 * with only the "lock screen" policy (lockNow), which on a TV means standby. You approve that once
 * on the TV. Nothing else of device admin is used.
 */
final class SleepTimer {
    private SleepTimer() { }

    static ComponentName admin(Context c) { return new ComponentName(c, Admin.class); }

    static boolean adminActive(Context c) {
        DevicePolicyManager dpm = (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isAdminActive(admin(c));
    }

    static Intent requestAdmin(Context c) {
        return new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(c))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "Lets the DepthLauncher sleep timer turn the TV off when the time is up. It can't do anything else.");
    }

    private static PendingIntent pending(Context c) {
        return PendingIntent.getBroadcast(c, 0, new Intent(c, Fire.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** minutes <= 0 cancels. */
    static void set(Context c, int minutes) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = pending(c);
        if (am != null) am.cancel(pi);
        if (minutes <= 0) {
            Prefs.sp(c).edit().remove("sleepAt").apply();
            return;
        }
        long at = System.currentTimeMillis() + minutes * 60_000L;
        Prefs.sp(c).edit().putLong("sleepAt", at).apply();
        if (am == null) return;
        if (android.os.Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
    }

    /** Milliseconds left, or 0 if no timer. */
    static long remaining(Context c) {
        long at = Prefs.sp(c).getLong("sleepAt", 0);
        long left = at - System.currentTimeMillis();
        return left > 0 ? left : 0;
    }

    static void sleepNow(Context c) {
        Prefs.sp(c).edit().remove("sleepAt").apply();
        DevicePolicyManager dpm = (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm != null && dpm.isAdminActive(admin(c))) dpm.lockNow();
    }

    /** Alarm target. */
    public static class Fire extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) { sleepNow(c); }
    }

    /** Device admin with only the force-lock policy (see res/xml/device_admin.xml). */
    public static class Admin extends DeviceAdminReceiver { }
}
