package io.github.gassanhirra.depthlauncher;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * "Paused videos keep the TV awake": while a streaming app has its
 * player open with the video paused, the screensaver doesn't start. In the app's menus it starts
 * as normal.
 *
 * How, two signals:
 * <ul>
 * <li>Audio players. A streaming app creates a video player when you open a stream, keeps it
 *     (paused) while the video is paused, and releases it when you go back to its menus. Each new
 *     player is credited to the app in front when it appeared; while that app is in front and its
 *     player still exists, the TV stays awake.</li>
 * <li>Media sessions, for apps that publish one: a paused session counts while the screen that
 *     was in front during playback (the player screen) is still in front.</li>
 * </ul>
 * Leave for the menus, another app or the home screen and the hold is let go straight away (checked
 * on every change, and every 20 s), so the usual screensaver timeout applies again. Never held
 * while the screensaver itself is running or the TV is in standby.
 *
 * Runs inside the notification listener, which the system keeps connected while other apps are in
 * front. Needs: notification access (media sessions) and, to tell the player from the menus,
 * usage access. Without usage access it still works, using the media session alone.
 */
final class PausedGuard {
    private PausedGuard() { }

    private static final long CHECK_MS = 20_000;
    private static Context app;
    private static Handler handler;
    private static MediaSessionManager msm;
    private static PowerManager.WakeLock lock;
    private static final List<MediaController> watched = new ArrayList<>();
    /** Per app: the screen (activity class) that was in front while its video played. */
    private static final Map<String, String> playerScreen = new HashMap<>();
    /** Per app: when its video was paused (for the optional time limit). */
    private static final Map<String, Long> pausedSince = new HashMap<>();
    private static String fgPkg, fgCls;
    private static AudioManager audio;
    /** Video/music players that exist right now, with the app that was in front when each appeared. */
    private static final List<AudioPlaybackConfiguration> players = new ArrayList<>();
    private static final List<String> playerOwners = new ArrayList<>();
    private static boolean dreaming;
    private static long eventsFrom;
    /** True while the home screen itself is in front (set by MainActivity). */
    static volatile boolean homeVisible;
    /** For the Customize screen: what the guard is doing right now. */
    static volatile String status = "Waiting for a video";

    private static final MediaSessionManager.OnActiveSessionsChangedListener sessionsCb = list -> rewatch(list);

    private static final MediaController.Callback stateCb = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) { evaluate(); }
        @Override public void onSessionDestroyed() { handler.post(() -> rewatch(null)); }
    };

    private static final Runnable tick = new Runnable() {
        @Override public void run() { evaluate(); }
    };

    private static final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_DREAMING_STARTED.equals(i.getAction())) dreaming = true;
            else if (Intent.ACTION_DREAMING_STOPPED.equals(i.getAction()) || Intent.ACTION_SCREEN_ON.equals(i.getAction())) dreaming = false;
            evaluate();
        }
    };

    private static final AudioManager.AudioPlaybackCallback audioCb = new AudioManager.AudioPlaybackCallback() {
        @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) { trackPlayers(configs); evaluate(); }
    };

    /** Credit players that just appeared to the app in front; forget released ones. */
    private static void trackPlayers(List<AudioPlaybackConfiguration> configs) {
        updateForeground();
        List<AudioPlaybackConfiguration> keep = new ArrayList<>();
        List<String> owners = new ArrayList<>();
        for (AudioPlaybackConfiguration c : configs) {
            int usage = c.getAudioAttributes().getUsage();
            if (usage != AudioAttributes.USAGE_MEDIA && usage != AudioAttributes.USAGE_UNKNOWN) continue;
            int at = players.indexOf(c);
            keep.add(c);
            owners.add(at >= 0 ? playerOwners.get(at) : fgPkg == null ? "" : fgPkg);
        }
        players.clear(); players.addAll(keep);
        playerOwners.clear(); playerOwners.addAll(owners);
    }

    static synchronized void start(Context c, ComponentName listener) {
        if (app != null) return;
        app = c.getApplicationContext();
        handler = new Handler(Looper.getMainLooper());
        try {
            msm = (MediaSessionManager) app.getSystemService(Context.MEDIA_SESSION_SERVICE);
            msm.addOnActiveSessionsChangedListener(sessionsCb, listener, handler);
            rewatch(msm.getActiveSessions(listener));
        } catch (RuntimeException e) {
            msm = null;
        }
        try {
            audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            audio.registerAudioPlaybackCallback(audioCb, handler);
            trackPlayers(audio.getActivePlaybackConfigurations());
        } catch (RuntimeException e) {
            audio = null;
        }
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_DREAMING_STARTED);
        f.addAction(Intent.ACTION_DREAMING_STOPPED);
        app.registerReceiver(screen, f);
        listenerCn = listener;
    }

    private static ComponentName listenerCn;

    static synchronized void stop() {
        if (app == null) return;
        handler.removeCallbacks(tick);
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(sessionsCb); } catch (RuntimeException ignored) { }
        for (MediaController m : watched) m.unregisterCallback(stateCb);
        watched.clear();
        try { app.unregisterReceiver(screen); } catch (RuntimeException ignored) { }
        try { if (audio != null) audio.unregisterAudioPlaybackCallback(audioCb); } catch (RuntimeException ignored) { }
        players.clear(); playerOwners.clear();
        release();
        app = null;
        msm = null;
    }

    /** Settings changed or the home screen came and went: look again now. */
    static void poke() { if (handler != null) handler.post(PausedGuard::evaluate); }

    private static void rewatch(List<MediaController> list) {
        if (app == null) return;
        for (MediaController m : watched) m.unregisterCallback(stateCb);
        watched.clear();
        try {
            if (list == null && msm != null && listenerCn != null) list = msm.getActiveSessions(listenerCn);
        } catch (RuntimeException e) { list = null; }
        if (list != null) for (MediaController m : list) {
            if (app.getPackageName().equals(m.getPackageName())) continue;
            m.registerCallback(stateCb, handler);
            watched.add(m);
        }
        evaluate();
    }

    private static void evaluate() {
        if (app == null) return;
        handler.removeCallbacks(tick);
        if (!Prefs.bool(app, "pauseAwake", true)) { release(); status = "Off"; return; }
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        if (pm == null || !pm.isInteractive() || dreaming) { release(); return; }   // standby, or the screensaver is on
        boolean usage = updateForeground();
        long limit = Prefs.integer(app, "pauseAwakeMax", 0) * 60_000L;
        long now = SystemClock.elapsedRealtime();
        boolean keep = false, any = false;
        String why = "Waiting for a video";
        for (MediaController m : watched) {
            PlaybackState s;
            try { s = m.getPlaybackState(); } catch (RuntimeException e) { continue; }
            int st = s == null ? PlaybackState.STATE_NONE : s.getState();
            String pkg = m.getPackageName();
            boolean playing = st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING;
            boolean paused = st == PlaybackState.STATE_PAUSED;
            if (!playing) {
                if (!paused) { pausedSince.remove(pkg); continue; }
            } else pausedSince.remove(pkg);
            any = true;
            if (usage) {
                if (!pkg.equals(fgPkg)) continue;                          // the app isn't in front
                if (playing && fgCls != null) playerScreen.put(pkg, fgCls); // this is its player screen
                String player = playerScreen.get(pkg);
                if (player != null && fgCls != null && !player.equals(fgCls)) { why = "In the app's menus"; continue; }
            } else if (homeVisible) continue;
            if (paused) {
                Long since = pausedSince.get(pkg);
                if (since == null) pausedSince.put(pkg, since = now);
                if (limit > 0 && now - since > limit) { why = "Paused longer than the time limit"; continue; }
            }
            keep = true;
            why = (paused ? "Keeping the TV awake: a video is paused in " : "A video is playing in ") + label(pkg);
            break;
        }
        // The audio-player signal: the app in front still has the video player it opened.
        String frontPlayer = null;
        if (!keep && !players.isEmpty()) {
            any = true;
            for (int i = 0; i < players.size(); i++) {
                String owner = playerOwners.get(i);
                boolean ours = usage ? owner.equals(fgPkg) && !owner.isEmpty() && !owner.equals(app.getPackageName())
                        : !homeVisible;
                if (ours) { frontPlayer = usage ? owner : ""; break; }
            }
        }
        if (frontPlayer == null) {
            for (String k : new ArrayList<>(pausedSince.keySet())) if (k.startsWith("player:")) pausedSince.remove(k);
        } else {
            // The time limit counts only while the sound is stopped (paused), not while it plays.
            boolean sounding = audio != null && audio.isMusicActive();
            Long since = pausedSince.get("player:" + frontPlayer);
            if (since == null || sounding) pausedSince.put("player:" + frontPlayer, since = now);
            if (limit > 0 && now - since > limit) why = "Paused longer than the time limit";
            else {
                keep = true;
                why = (sounding ? "A video is playing" : "Keeping the TV awake: a video is paused")
                        + (frontPlayer.isEmpty() ? "" : " in " + label(frontPlayer));
            }
        }
        status = why;
        if (keep) acquire(); else release();
        if (any) handler.postDelayed(tick, CHECK_MS);
    }

    private static String label(String pkg) {
        try { return String.valueOf(app.getPackageManager().getApplicationLabel(app.getPackageManager().getApplicationInfo(pkg, 0))); }
        catch (Exception e) { return pkg; }
    }

    /** Which app and screen are in front, from usage events. False without usage access. */
    private static boolean updateForeground() {
        try {
            UsageStatsManager um = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            long from = eventsFrom == 0 ? now - 6 * 60 * 60 * 1000L : eventsFrom;
            UsageEvents ev = um.queryEvents(from, now);
            if (ev == null) return false;
            UsageEvents.Event e = new UsageEvents.Event();
            boolean seen = false;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                    fgPkg = e.getPackageName();
                    fgCls = e.getClassName();
                    seen = true;
                }
            }
            if (eventsFrom == 0 && !seen) return false;   // no access (the query returns nothing)
            eventsFrom = now - 2000;
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static void acquire() {
        if (lock == null) {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            // A screen wake lock is what keeps the TV from starting its screensaver.
            lock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, "depthlauncher:paused-video");
            lock.setReferenceCounted(false);
        }
        if (!lock.isHeld()) lock.acquire();
    }

    private static void release() {
        if (lock != null && lock.isHeld()) lock.release();
    }

    static boolean holding() { return lock != null && lock.isHeld(); }

    /** False until the system has connected the media listener (some TVs block that). */
    static boolean running() { return app != null; }

    /** Usage access lets it tell a streaming app's player from its menus. */
    static boolean usageAccess(Context c) {
        android.app.AppOpsManager ao = (android.app.AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
        return ao != null && ao.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), c.getPackageName()) == android.app.AppOpsManager.MODE_ALLOWED;
    }
}
