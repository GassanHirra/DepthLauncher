package io.github.gassanhirra.depthlauncher;

import android.Manifest;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Apple TV style home screen: clock top-left, icon pills top-right, the focused dock app's name over
 * an ambient glow, a dock of pinned apps and inputs, a "Recent" row, and every other app in a grid.
 * Plain framework views only (no AndroidX). The network is used only for weather.
 */
public class MainActivity extends Activity {

    // ---------------------------------------------------------------- state

    private List<String> dockApps;
    private final Set<String> hidden = new HashSet<>();
    private int rev, accent, cols;
    private String wallMode, wallSource, clockStyle;
    private boolean dockNames, clockSeconds, recentRow, tickRegistered, focusSettled, firstShow = true;
    private String focusPkg;               // app to focus after a rebuild (move left/right, return)
    // Animations: "full" (default), "reduced" (shorter, no drift/cascade) or "off".
    private boolean animFull, animOff;
    private boolean userMoved;
    private TextView artCaption;
    private String shownSrc;                // wallpaper currently on screen (for the art caption)              // a key was pressed since this screen was created
    // Layout style: "dock" (classic), "hero" (big title, small tiles) or "list" (apps down the left).
    private String layout;
    private boolean light;
    private boolean gradientFocus;          // focus colour "Gradient (app colours)" or "Wallpaper colours"
    private boolean wallColours;            // focus colour "Wallpaper colours"
    private boolean frostOn, parallaxOn;
    private String fxPref, clockFace, tileStyle;
    private FrameLayout wallLayer;          // holds the two wallpaper layers; moves for parallax
    private WeatherFx fx;
    // Centred clock: with the photo's subject cut out of it (see DepthClock).
    private boolean depthOn, depthPick, depthOnly;
    private String feed;                    // where pictures come from; wallSource differs while only saved ones are shown
    private DepthClock.Face face;           // null: the clock is in the corner
    private View shade;
    private boolean cutLive;                // its cut-out part belongs to the photo in front, so it drifts with it
    private String depthAsked;
    private long depthAskedAt;
    private final Runnable depthNext = this::findDepth;
    private ClockFaces.Flip flipClock;
    private ClockFaces.Analog analogClock;
    private final List<GradientRing> rings = new ArrayList<>();
    /**
     * The slow wallpaper drift ("Ken Burns") moves well under a pixel a second, so it is stepped 4
     * times a second instead of animated at 60 fps; the frosted panels follow in the same step.
     */
    /**
     * One timer for everything that moves on its own (the drift, and the weather effect's frames),
     * so they change in the same frame instead of each causing its own full-screen repaint.
     */
    private final Runnable driftTick = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis(), next = Long.MAX_VALUE;
            if (driftOn && driftPausedAt < 0 && now - lastDriftAt >= 240) {
                applyDrift(now - driftStart);
                invalidateFrost();
                lastDriftAt = now;
            }
            if (driftOn && driftPausedAt < 0) next = 250;
            if (fx != null && fx.isRunning()) { fx.invalidate(); next = Math.min(next, fx.frameMs()); }
            if (next != Long.MAX_VALUE) handler.postDelayed(this, next);
        }
    };
    private long lastDriftAt;

    /** (Re)start the shared motion timer. */
    private void kickMotion() {
        handler.removeCallbacks(driftTick);
        handler.post(driftTick);
    }
    private boolean driftOn;
    private long driftStart, driftSpan, driftPausedAt = -1;
    private boolean driftLoop;
    private final float[] driftFrom = new float[3], driftTo = new float[3];
    private boolean rowsShown;             // rows below the dock are revealed while browsing them
    private String lastClockText;
    private int lastFocusedId = View.NO_ID;
    private int packageSeq;
    private PopupWindow popup;

    static final class App {
        String pkg, label, inputId, caption;
        KeepWatching.Show show; // set on a "Continue watching" tile
        Folders.Folder folder; // set on a folder's own tile
        ComponentName component;
        Drawable art, icon;
        boolean isBanner, own; // own: a picture you chose
        int color;
    }

    private final Map<String, Integer> colorCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<View> dockCards = new ArrayList<>();
    private final List<View> recentCards = new ArrayList<>();
    private final List<View> gridCards = new ArrayList<>();
    private final List<TextView> pills = new ArrayList<>();
    private final Map<TextView, String> pillLabels = new HashMap<>();
    private final Map<TextView, String> pillBadges = new HashMap<>();

    private HomeScrollView scroll;
    private LinearLayout content, dockRow, grid, watchBox, watchRow, recentBox, recentRowView, clockRow;
    private final List<View> watchCards = new ArrayList<>();
    private final List<GradientRing> watchRings = new ArrayList<>();
    private String watchSig = "";
    private FrameLayout hero;
    private View glow, gridShade;
    private ImageView wallBack, wallFront;
    private TextView greeting, clock, ampm, date, title, appsLabel, weather;
    private TextView wifiPill, sleepPill;
    private int glowColor = 0xFF3A3A3A;
    private ValueAnimator glowAnim;

    private final List<String> wallpapers = new ArrayList<>(); // "asset:<name>" or "uri:<content uri>"
    private int wallIndex = -1;
    private long wallChangedAt;
    private boolean firstWallpaper = true;
    static final long WALLPAPER_INTERVAL_MS = 10 * 60 * 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable rotateWallpaper = this::nextWallpaper;
    private final Runnable secondsTick = new Runnable() {
        @Override public void run() { updateClock(); handler.postDelayed(this, 1000 - System.currentTimeMillis() % 1000); }
    };
    private FrameLayout overlay;
    private int wakeKey;
    /** Set while only the wallpaper shows: brings the screen back (the phone's "hold OK" is not a key press). */
    static volatile Runnable wake;
    private boolean showcase; // only the wallpaper is showing
    private final Runnable idleShowcase = () -> { if (popup == null && hasWindowFocus()) showcase(true); };
    private final Runnable idleSaver = () -> { if (popup == null && hasWindowFocus()) startScreensaver(); };

    private boolean wxFetching;
    private LinearLayout nowCard;
    private ImageView nowIcon;
    private TextView nowState, nowTitle, nowSub;
    private MediaSessionManager msm;
    private MediaController nowCtl;
    private final MediaController.Callback nowCb = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) { renderNow(); }
        @Override public void onMetadataChanged(MediaMetadata m) { renderNow(); }
        @Override public void onSessionDestroyed() { refreshSessions(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsCb = l -> refreshSessions();

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            updateClock(); updateWifi(); updateWeather(true); updateSleepPill(); findDepth();
        }
    };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { buildApps(); }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LanSync.start(this);
        PhoneRemote.start(this);
        rev = Prefs.rev(this);
        dockApps = Prefs.dock(this);
        accent = Prefs.accent(this);
        wallMode = Prefs.str(this, "wall", "rotate10");
        feed = wallSource = Prefs.str(this, "wallSource", "builtin");
        dockNames = Prefs.bool(this, "dockNames", false);
        clockStyle = Prefs.str(this, "clockStyle", "standard");
        clockSeconds = Prefs.bool(this, "clockSeconds", false);
        recentRow = Prefs.bool(this, "recentRow", true);
        String anim = Prefs.str(this, "anim", "full");
        animFull = "full".equals(anim);
        animOff = "off".equals(anim);
        layout = Prefs.str(this, "layout", "hero");
        light = "light".equals(Prefs.str(this, "theme", "dark"));
        gradientFocus = Prefs.gradientFocus(this);
        wallColours = Prefs.wallpaperColours(this);
        frostOn = Prefs.bool(this, "frost", true);
        parallaxOn = Prefs.bool(this, "parallax", true) && !animOff;
        fxPref = animOff ? "off" : Prefs.str(this, "fx", "off");
        clockFace = Prefs.str(this, "clockFace", "digital");
        tileStyle = Prefs.str(this, "tileStyle", "rounded");
        depthOn = Depth.enabled(this);
        depthOnly = Depth.only(this);
        depthPick = depthOnly || depthOn && Prefs.bool(this, "depthPick", false);
        Frost.enabled = frostOn;
        loadHidden();
        // Start loading app banners now, while the rest of the screen is built.
        appsFuture = BG.submit(this::loadAppInfos);
        cols = getResources().getInteger(R.integer.columns);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        setContentView(buildUi());
        loadWallpaperList();
        buildApps();

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(packages, pf);
        registerReceiver(screenOn, new IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    @Override
    protected void onResume() {
        super.onResume();
        PausedGuard.homeVisible = true;
        PausedGuard.poke();
        // A setting changed (Customize screen or a long-press action): rebuild everything.
        if (Prefs.rev(this) != rev) { recreate(); return; }
        // Another TV changed a setting while this screen is showing: redraw now.
        LanSync.onApplied = () -> { if (!isFinishing() && Prefs.rev(this) != rev) recreate(); };
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        tf.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        registerReceiver(tick, tf);
        tickRegistered = true;
        updateClock();
        if (clockSeconds) handler.post(secondsTick);
        updateWifi();
        updateWeather(true);
        updateSleepPill();
        attachMedia();
        // Installs/removals while another app was in front, and the Recent row's new entries.
        if (getPackageManager().getChangedPackages(packageSeq) != null) buildApps();
        else { buildRecent(true); loadShows(); }
        View last = lastFocusedId == View.NO_ID ? null : findViewById(lastFocusedId);
        if (last == null && !dockCards.isEmpty()) last = dockCards.get(0);
        if (last != null) last.requestFocus();
        if (firstShow) { firstShow = false; playEntrance(); }
        if (driftOn && driftPausedAt >= 0) {
            driftStart = SystemClock.uptimeMillis() - driftPausedAt;
            driftPausedAt = -1;
        }
        updateFx();
        fx.setRunning(true);
        kickMotion();
        wakeSweep();
        startWallpaper();
        resetIdle();
        resumedAt = SystemClock.uptimeMillis();
        startSoon();
    }

    /** Right after boot Android focuses the first focusable view (a pill); start on the dock instead. */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) resetIdle();
        if (!hasFocus || focusSettled) return;
        focusSettled = true;
        if (userMoved) return; // you've already moved the selection yourself: leave it where it is
        View cur = getCurrentFocus();
        if ((cur == null || pills.contains(cur) || cur == weather || cur == qrCode) && !dockCards.isEmpty()) dockCards.get(0).requestFocus();
    }

    @Override
    protected void onPause() {
        super.onPause();
        PausedGuard.homeVisible = false;
        PausedGuard.poke();
        LanSync.onApplied = null;
        handler.removeCallbacks(rotateWallpaper);
        handler.removeCallbacks(secondsTick);
        handler.removeCallbacks(idleSaver);
        handler.removeCallbacks(idleShowcase);
        handler.removeCallbacks(startNow);
        wakeKey = 0;
        showcase = false;
        wake = null;
        overlay.animate().cancel();
        overlay.setAlpha(1f);
        handler.removeCallbacks(depthNext);
        fadeFace();
        if (driftOn && driftPausedAt < 0) driftPausedAt = SystemClock.uptimeMillis() - driftStart;
        handler.removeCallbacks(driftTick);
        if (fx != null) fx.setRunning(false);
        handler.removeCallbacks(sweepTick);
        if (tickRegistered) { unregisterReceiver(tick); tickRegistered = false; }
        if (face != null) face.shimmer.stop(0);
        if (popup != null) popup.dismiss();
        detachMedia();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        unregisterReceiver(screenOn);
        handler.removeCallbacks(startNow);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (showcase) { showcase(false); return; }
        // Home pressed while already home: jump back to the first dock app.
        if (popup != null) popup.dismiss();
        if (!dockCards.isEmpty()) dockCards.get(0).requestFocus();
        scroll.smoothScrollTo(0, 0);
    }

    @Override
    public void onBackPressed() {
        // Home has nowhere to go back to; Back from the rows below returns to the dock.
        if (scroll.getScrollY() > 0 && !dockCards.isEmpty()) { dockCards.get(0).requestFocus(); return; }
        // Twice on the dock: the screensaver. Not right after coming home, when you may still be leaving an app.
        long now = SystemClock.uptimeMillis(), before = backAt;
        backAt = now;
        if (now - before > 600 || before - resumedAt < 1500 || !Prefs.bool(this, "backTwice", true)) return;
        backAt = 0;
        startScreensaver();
    }

    private long backAt, resumedAt;

    // "Open an app when the TV starts": after a restart, or when the TV wakes up on the home screen.
    private static long startUntil;
    private final Runnable startNow = this::startNow;

    private void startNow() {
        startUntil = 0;
        App a = allApps == null ? null : allApps.get(Prefs.str(this, "startApp", ""));
        if (a != null && popup == null) openApp(a);
    }

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!Prefs.bool(MainActivity.this, "startWake", false)) return;
            startUntil = SystemClock.elapsedRealtime() + 4000;
            if (tickRegistered) startSoon();
        }
    };

    private void startSoon() {
        handler.removeCallbacks(startNow);
        if (Prefs.str(this, "startApp", "").isEmpty()) return;
        int boots = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 0);
        if (boots != Prefs.integer(this, "bootSeen", 0)) {
            Prefs.sp(this).edit().putInt("bootSeen", boots).apply();
            if (SystemClock.elapsedRealtime() < 5 * 60_000) startUntil = SystemClock.elapsedRealtime() + 30_000;
        }
        if (SystemClock.elapsedRealtime() < startUntil) handler.postDelayed(startNow, 1200); // any button press cancels it
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (face != null) face.shimmer.rest();
        resetIdle();
        startUntil = 0;
        handler.removeCallbacks(startNow);
        // The press that brings the screen back does nothing else, and neither does letting go of it.
        if (showcase && e.getAction() == KeyEvent.ACTION_DOWN) { showcase(false); wakeKey = e.getKeyCode(); }
        if (wakeKey == e.getKeyCode()) {
            if (e.getAction() == KeyEvent.ACTION_UP) wakeKey = 0;
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) { wakeKey = 0; userMoved = true; wakeSweep(); }
        int k = e.getKeyCode();
        // Menu key on the remote opens the Inputs dropdown.
        if (k == KeyEvent.KEYCODE_MENU && popup == null) {
            if (e.getAction() == KeyEvent.ACTION_UP && !pills.isEmpty()) showInputs(pills.get(0));
            return true;
        }
        // Number keys 1-9 open dock apps 1-9.
        if (k >= KeyEvent.KEYCODE_1 && k <= KeyEvent.KEYCODE_9 && popup == null) {
            int i = k - KeyEvent.KEYCODE_1;
            if (i < dockCards.size()) {
                if (e.getAction() == KeyEvent.ACTION_UP) dockCards.get(i).performClick();
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------------------------------------------------------------- layout

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Wallpaper: two stacked layers so a new photo can crossfade in over the old one.
        wallBack = wallpaperLayer();
        wallFront = wallpaperLayer();
        wallLayer = new FrameLayout(this);
        wallLayer.addView(wallBack, new FrameLayout.LayoutParams(-1, -1));
        wallLayer.addView(wallFront, new FrameLayout.LayoutParams(-1, -1));
        if (face != null) face.shimmer.stop(0);
        face = null;
        if (Depth.centred(this)) {
            face = new DepthClock.Face(this);
            float k = getResources().getDisplayMetrics().widthPixels / 1920f;
            wallLayer.addView(face, lp(Math.round(DepthClock.Face.WIDTH * k), Math.round(DepthClock.Face.HEIGHT * k), Gravity.TOP | Gravity.START,
                    Math.round(DepthClock.Face.LEFT * k), Math.round(DepthClock.Face.TOP * k), 0, 0));
        }
        // Parallax needs a little spare photo round the edges.
        if (parallaxOn) { wallLayer.setScaleX(1.06f); wallLayer.setScaleY(1.06f); }
        root.addView(wallLayer, new FrameLayout.LayoutParams(-1, -1));
        Frost.wallLayer = wallLayer;
        Frost.wallView = wallFront;
        // Everything but the photo, so it can fade away together when the TV is left alone.
        overlay = new FrameLayout(this);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        // Scrim: darker at the top (clock, pills) and bottom (dock) so text stays readable.
        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                DepthClock.SHADE));
        shade = scrim;
        // A centred clock stays bright: the shade goes under it.
        if (face != null) wallLayer.addView(scrim, 2, new FrameLayout.LayoutParams(-1, -1));
        else overlay.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        fx = new WeatherFx(this);
        fx.driven = true;
        fx.setReduced(!animFull);
        fx.setVisibility(View.GONE);
        overlay.addView(fx, new FrameLayout.LayoutParams(-1, -1));
        gridShade = new View(this);
        gridShade.setBackgroundColor(light ? 0xC7ECECF0 : 0xB3000000);
        gridShade.setAlpha(0f);
        overlay.addView(gridShade, new FrameLayout.LayoutParams(-1, -1));

        glow = new View(this);
        overlay.addView(glow, new FrameLayout.LayoutParams(-1, -1));
        setGlow(glowColor);

        scroll = new HomeScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        overlay.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (parallaxOn) wallLayer.setTranslationY(-y * 0.05f);
            fadeFace();
            invalidateFrost();
        });

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2));

        // Hero: exactly one screen tall, header on top, title + dock at the bottom.
        hero = new FrameLayout(this);
        hero.setClipChildren(false);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        content.addView(hero, new LinearLayout.LayoutParams(-1, screenH));

        hero.addView(buildHeader(), lp(-1, -2, Gravity.TOP, dp(48), dp(36), dp(48), 0));

        int screenW = getResources().getDisplayMetrics().widthPixels;
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setClipChildren(false);
        bottom.setClipToPadding(false);
        boolean heroLayout = "hero".equals(layout), listLayout = "list".equals(layout);
        // The dock in the middle with the app's name over it, and how large that name is ("large", "small", "hidden").
        boolean mid = !listLayout && Prefs.bool(this, "dockMid", true);
        String nameSize = Prefs.str(this, "appTitle", "small");
        boolean bigName = heroLayout && "large".equals(nameSize), smallName = "small".equals(nameSize);
        if (heroLayout) {
            // Hero: a big title over the photo and a slim strip of small tiles on the left.
            hero.addView(bottom, lp((int) (screenW * 0.62f), -2, Gravity.BOTTOM | (mid ? Gravity.CENTER_HORIZONTAL : Gravity.START), mid ? 0 : dp(48), 0, 0, dp(34)));
        } else if (listLayout) {
            // List: apps stacked down the left side, the photo fills the rest.
            hero.addView(bottom, lp(dp(300), -2, Gravity.BOTTOM | Gravity.START, dp(40), 0, 0, dp(30)));
        } else {
            hero.addView(bottom, lp(-1, -2, Gravity.BOTTOM, dp(48), 0, dp(48), dp(30)));
        }

        title = text(bigName ? 64 : smallName ? (heroLayout ? 28 : 22) : 34, bigName ? "sans-serif-thin" : "sans-serif-light", Color.WHITE);
        title.setShadowLayer(dp(18), 0, 0, 0x66000000);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        bottom.addView(title, llp(-2, -2, mid ? 0 : dp(8), 0, 0, heroLayout ? dp(2) : dp(14)));
        if (bigName) {
            TextView hint = text(10, "sans-serif-medium", 0xB3FFFFFF);
            hint.setText("PRESS OK TO OPEN  ·  HOLD OK FOR OPTIONS");
            hint.setLetterSpacing(0.22f);
            hint.setShadowLayer(dp(8), 0, dp(1), 0xB3000000);
            bottom.addView(hint, llp(-2, -2, mid ? 0 : dp(10), 0, 0, dp(18)));
        }
        if (mid) for (int i = 0; i < bottom.getChildCount(); i++) // the name and the hint
            ((LinearLayout.LayoutParams) bottom.getChildAt(i).getLayoutParams()).gravity = Gravity.CENTER_HORIZONTAL;
        if (listLayout || "hidden".equals(nameSize)) title.setVisibility(View.GONE);

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(listLayout ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        dockRow.setGravity(listLayout ? Gravity.START : Gravity.CENTER);
        dockRow.setClipChildren(false);
        dockRow.setClipToPadding(false);
        GradientDrawable band = new GradientDrawable();
        band.setCornerRadius(dp(26));
        band.setColor(light ? (listLayout ? 0x9EFFFFFF : 0x66FFFFFF) : 0x1FFFFFFF);
        band.setStroke(dp(1), light ? 0x80FFFFFF : 0x14FFFFFF);
        if (heroLayout) {
            dockRow.setPadding(dp(4), dp(14), dp(4), dp(14)); // no band: tiles sit right on the photo
        } else if (listLayout) {
            dockRow.setPadding(dp(10), dp(10), dp(10), dp(10));
            dockRow.setBackground(frost(band, dp(26)));
        } else {
            dockRow.setPadding(dp(20), dp(22), dp(20), dp(22));
            dockRow.setBackground(frost(band, dp(26)));
        }
        // Dock size (classic layout): Large fills the width; Medium and Small pull the band in from the sides.
        String size = Prefs.str(this, "dockSize", "l");
        int side = heroLayout || listLayout ? 0 : (int) (screenW * ("s".equals(size) ? 0.17f : "m".equals(size) ? 0.09f : 0f));
        bottom.addView(dockRow, llp(-1, -2, side, 0, side, 0));
        if (side > 0 && !mid) ((LinearLayout.LayoutParams) title.getLayoutParams()).setMargins(side + dp(8), 0, 0, dp(14));

        // Narrower beside a centred clock.
        hero.addView(buildNowCard(), lp(dp(face != null ? 200 : 380), -2, Gravity.TOP | Gravity.END, 0, dp(92), dp(48), 0));

        // Continue watching (filled by loadShows), the Recent row (apps you opened, and what you watched), then all apps.
        watchBox = new LinearLayout(this);
        watchBox.setOrientation(LinearLayout.VERTICAL);
        watchBox.setClipChildren(false);
        watchBox.setClipToPadding(false);
        watchBox.setVisibility(View.GONE);
        watchBox.addView(sectionLabel("CONTINUE WATCHING"), llp(-2, -2, 0, dp(8), 0, dp(18)));
        watchRow = new LinearLayout(this);
        watchRow.setClipChildren(false);
        watchRow.setClipToPadding(false);
        watchBox.addView(watchRow, llp(-1, -2, 0, 0, 0, dp(30)));
        content.addView(watchBox, llp(-1, -2, dp(68), 0, dp(68), 0));

        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        recentBox.setClipChildren(false);
        recentBox.setClipToPadding(false);
        TextView recentLabel = sectionLabel("RECENT");
        recentBox.addView(recentLabel, llp(-2, -2, 0, dp(8), 0, dp(18)));
        recentRowView = new LinearLayout(this);
        recentRowView.setClipChildren(false);
        recentRowView.setClipToPadding(false);
        recentBox.addView(recentRowView, llp(-1, -2, 0, 0, 0, dp(30)));
        content.addView(recentBox, llp(-1, -2, dp(68), 0, dp(68), 0));

        appsLabel = sectionLabel("ALL APPS");
        content.addView(appsLabel, llp(-2, -2, dp(68), dp(8), 0, dp(18)));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        content.addView(grid, llp(-1, -2, dp(68), 0, dp(68), dp(160)));
        return root;
    }

    private TextView sectionLabel(String s) {
        TextView t = text(11, "sans-serif-medium", light ? 0x99000000 : 0x99FFFFFF);
        t.setText(s);
        t.setLetterSpacing(0.22f);
        return t;
    }

    private View buildHeader() {
        FrameLayout header = new FrameLayout(this);
        header.setClipChildren(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setClipChildren(false);
        greeting = text(10, "sans-serif-medium", 0xB3FFFFFF);
        greeting.setLetterSpacing(0.25f);
        greeting.setSingleLine(true);
        greeting.setPadding(0, 0, dp(16), 0);
        left.addView(greeting);

        clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.BOTTOM);
        boolean large = "large".equals(clockStyle);
        clock = text(large ? 88 : 54, large ? "sans-serif-thin" : "sans-serif-thin", Color.WHITE);
        clock.setIncludeFontPadding(false);
        clockRow.addView(clock);
        ampm = text(large ? 16 : 12, "sans-serif-light", 0xCCFFFFFF);
        clockRow.addView(ampm, llp(-2, -2, dp(6), 0, 0, dp(large ? 14 : 8)));
        if ("flip".equals(clockFace)) {
            clock.setVisibility(View.GONE); ampm.setVisibility(View.GONE);
            flipClock = new ClockFaces.Flip(this, large, !animOff);
            clockRow.addView(flipClock, llp(-2, -2, 0, dp(6), 0, dp(4)));
        } else if ("analog".equals(clockFace)) {
            clock.setVisibility(View.GONE); ampm.setVisibility(View.GONE);
            analogClock = new ClockFaces.Analog(this);
            int sz = dp(large ? 170 : 118);
            clockRow.addView(analogClock, llp(sz, sz, 0, dp(6), 0, dp(4)));
        }
        left.addView(clockRow, llp(-2, -2, 0, dp(2), 0, dp(2)));

        date = text(10, "sans-serif-medium", 0x99FFFFFF);
        date.setSingleLine(true);
        date.setPadding(0, 0, dp(16), 0); // letterSpacing is not counted in the measured width
        date.setLetterSpacing(0.22f);
        left.addView(date);

        // Classical art wallpapers: the painting's title and year, between the date and the weather.
        artCaption = text(11, "serif", 0xD9FFFFFF);
        artCaption.setTypeface(Typeface.create("serif", Typeface.ITALIC));
        artCaption.setSingleLine(true);
        artCaption.setEllipsize(TextUtils.TruncateAt.END);
        artCaption.setMaxWidth(dp(face != null ? 200 : 520));
        if (face != null) { artCaption.setSingleLine(false); artCaption.setMaxLines(3); }
        artCaption.setShadowLayer(dp(10), 0, dp(1), 0xB3000000);
        artCaption.setVisibility(View.GONE);
        left.addView(artCaption, llp(-2, -2, 0, dp(8), 0, 0));

        // Weather: focusable (Left from the Inputs pill); OK shows the forecast.
        weather = text(12, "sans-serif-light", 0xE6FFFFFF);
        weather.setSingleLine(true);
        weather.setVisibility(View.GONE);
        weather.setFocusable(true);
        weather.setId(View.generateViewId());
        weather.setPadding(dp(10), dp(4), dp(12), dp(4));
        GradientDrawable wbg = new GradientDrawable();
        wbg.setCornerRadius(dp(12));
        wbg.setColor(Color.TRANSPARENT);
        weather.setBackground(wbg);
        weather.setOnFocusChangeListener((v, has) -> {
            int wt = paintFocus(wbg, has, Color.TRANSPARENT, glowColor);
            weather.setTextColor(has ? wt : 0xE6FFFFFF);
            weather.setShadowLayer(has ? 0 : dp(10), 0, dp(1), 0xB3000000);
            if (has) { lastFocusedId = v.getId(); scroll.smoothScrollTo(0, 0); fadeGlow(1f); hideRows(); }
        });
        weather.setOnClickListener(v -> showForecast(v));
        left.addView(weather, llp(-2, -2, -dp(10), dp(6), 0, 0));

        for (TextView t : new TextView[]{greeting, clock, ampm, date, weather}) t.setShadowLayer(dp(10), 0, dp(1), 0xB3000000);
        // Clock styles: minimal = time only, hidden = no clock block at all (weather stays).
        if ("minimal".equals(clockStyle)) { greeting.setVisibility(View.GONE); date.setVisibility(View.GONE); }
        if (face != null) { clockRow.setVisibility(View.GONE); date.setVisibility(View.GONE); }
        if ("hidden".equals(clockStyle)) {
            greeting.setVisibility(View.GONE); clockRow.setVisibility(View.GONE); date.setVisibility(View.GONE);
        }
        header.addView(left, new FrameLayout.LayoutParams(dp(560), -2, Gravity.START | Gravity.TOP));

        LinearLayout right = new LinearLayout(this);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.setClipChildren(false);
        TextView inputs = pill("Inputs", R.drawable.ic_pill_inputs);
        inputs.setOnClickListener(v -> showInputs(v));
        wifiPill = pill("Wi-Fi", R.drawable.ic_pill_wifi);
        wifiPill.setOnClickListener(v -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        TextView nextWall = pill("Next wallpaper", R.drawable.ic_pill_nextwall);
        nextWall.setOnClickListener(v -> skipWallpaper());
        nextWall.setOnLongClickListener(v -> { paintingOptions(v); return true; });
        TextView saver = pill("Screensaver", R.drawable.ic_pill_screensaver);
        saver.setOnClickListener(v -> startScreensaver());
        sleepPill = pill("Sleep timer", R.drawable.ic_pill_timer);
        sleepPill.setOnClickListener(v -> showSleepMenu(v));
        TextView settings = pill("Settings", R.drawable.ic_pill_settings);
        settings.setOnClickListener(v -> showQuickSettings(v));
        settings.setOnLongClickListener(v -> { openCustomize(); return true; });
        TextView customize = pill("Customize", R.drawable.ic_pill_customize);
        customize.setOnClickListener(v -> openCustomize());
        // Phone remote: a round QR code, at 36dp each module is 2 whole pixels. OK shows it large enough to scan.
        qrCode = null;
        if (PhoneRemote.enabled(this) && Prefs.button(this, "qr")) {
            QrView q = new QrView(this);
            q.setFocusable(true);
            q.setId(View.generateViewId());
            q.setContentDescription("Phone remote");
            q.setOnClickListener(v -> showBigQr());
            // Glass like the buttons; white, and so scannable, while selected.
            GradientDrawable glass = new GradientDrawable();
            glass.setCornerRadius(dp(18));
            glass.setColor(panelBg());
            glass.setStroke(dp(1), light ? 0x66FFFFFF : 0x33FFFFFF);
            Drawable clear = frost(glass, dp(18));
            q.setBackground(clear);
            q.setClear(panelText());
            q.setOnFocusChangeListener((v, has) -> {
                q.setBackground(has ? null : clear);
                q.setRing(has ? focusRingColor() : 0); // no zoom: it would blur the code
                if (has) { lastFocusedId = v.getId(); scroll.smoothScrollTo(0, 0); fadeGlow(1f); hideRows(); }
            });
            right.addView(q, llp(dp(36), dp(36), 0, 0, 0, 0));
            qrCode = q;
            updateQr();
        }
        TextView[] all = {inputs, wifiPill, nextWall, saver, sleepPill, settings, customize};
        for (int i = 0; i < all.length; i++) {
            TextView p = all[i];
            if (!Prefs.button(this, Prefs.BUTTONS[i + 1][0])) continue;
            right.addView(p, llp(-2, dp(36), dp(10), 0, 0, 0));
            pills.add(p);
        }
        header.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP));
        return header;
    }

    /**
     * Round icon button; it widens to show its name while focused. A short badge (e.g. the sleep
     * timer's "45m") stays visible when it isn't focused.
     */
    private TextView pill(String label, int icon) {
        TextView p = text(11, "sans-serif-medium", panelText());
        p.setGravity(Gravity.CENTER);
        p.setFocusable(true);
        p.setId(View.generateViewId());
        p.setSingleLine(true);
        pillLabels.put(p, label);
        setPillIcon(p, icon);
        p.setCompoundDrawableTintList(ColorStateList.valueOf(panelText()));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(panelBg());
        bg.setStroke(dp(1), light ? 0x66FFFFFF : 0x33FFFFFF);
        p.setBackground(frost(bg, dp(18)));
        layoutPill(p, false);
        p.setOnFocusChangeListener((v, has) -> {
            int ft = paintFocus(bg, has, panelBg(), glowColor);
            int fg = has ? ft : panelText();
            p.setTextColor(fg);
            p.setCompoundDrawableTintList(ColorStateList.valueOf(fg));
            layoutPill(p, has);
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f)
                    .setInterpolator(new OvershootInterpolator(2f)).setDuration(dur(220)).start();
            if (has) { lastFocusedId = v.getId(); scroll.smoothScrollTo(0, 0); fadeGlow(1f); hideRows(); }
        });
        return p;
    }

    private void layoutPill(TextView p, boolean expanded) {
        String label = pillLabels.get(p);
        String badge = pillBadges.get(p);
        String text = expanded ? label : (badge == null ? "" : badge);
        int from = p.getWidth();
        p.setText(text);
        boolean hasText = !text.isEmpty();
        p.setCompoundDrawablePadding(hasText ? dp(7) : 0);
        p.setPadding(hasText ? dp(12) : dp(9), 0, hasText ? dp(15) : dp(9), 0);
        p.setMinWidth(dp(36));
        p.setMinimumWidth(dp(36));
        // Widen/narrow smoothly; the neighbouring buttons slide along as the width changes.
        Object running = p.getTag(R.id.pill_anim);
        if (running instanceof ValueAnimator) ((ValueAnimator) running).cancel();
        ViewGroup.LayoutParams lp = p.getLayoutParams();
        if (animOff || lp == null || from <= 0 || !p.isLaidOut()) {
            if (lp != null && lp.width != ViewGroup.LayoutParams.WRAP_CONTENT) { lp.width = ViewGroup.LayoutParams.WRAP_CONTENT; p.setLayoutParams(lp); }
            return;
        }
        p.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(dp(36), View.MeasureSpec.EXACTLY));
        int to = p.getMeasuredWidth();
        if (to == from) return;
        lp.width = from;
        p.setLayoutParams(lp);
        ValueAnimator va = ValueAnimator.ofInt(from, to);
        va.setDuration(dur(200));
        va.setInterpolator(new DecelerateInterpolator(2f));
        va.addUpdateListener(a -> { lp.width = (int) a.getAnimatedValue(); p.setLayoutParams(lp); });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT; p.setLayoutParams(lp);
            }
        });
        p.setTag(R.id.pill_anim, va);
        va.start();
    }

    private void setPillIcon(TextView p, int icon) {
        Drawable d = getDrawable(icon).mutate();
        d.setBounds(0, 0, dp(18), dp(18));
        p.setCompoundDrawablesRelative(d, null, null, null);
    }

    private void setPillText(TextView p, String label, String badge) {
        if (label != null) pillLabels.put(p, label);
        if (badge == null) pillBadges.remove(p); else pillBadges.put(p, badge);
        layoutPill(p, p.hasFocus());
    }

    // ---------------------------------------------------------------- apps

    private void loadHidden() {
        hidden.clear();
        hidden.addAll(Prefs.userHidden(this));
        hidden.add(getPackageName());
    }

    private Map<String, App> allApps;

    /** App list loading started early in onCreate on a background thread (banners take a while). */
    private java.util.concurrent.Future<Map<String, App>> appsFuture;
    private static final java.util.concurrent.ExecutorService BG = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Labels, banners, icons and glow colours of the TV apps. Safe off the main thread. */
    private Map<String, App> loadAppInfos() {
        PackageManager pm = getPackageManager();
        android.content.pm.ChangedPackages changed = pm.getChangedPackages(packageSeq);
        if (changed != null) packageSeq = changed.getSequenceNumber();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        Map<String, App> byPkg = new HashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (hidden.contains(ai.packageName) || byPkg.containsKey(ai.packageName)) continue;
            App a = new App();
            a.pkg = ai.packageName;
            a.label = Tiles.name(this, a.pkg, ri.loadLabel(pm));
            a.component = new ComponentName(ai.packageName, ai.name);
            Drawable banner = ai.loadBanner(pm);
            if (banner == null) banner = ai.applicationInfo.loadBanner(pm);
            a.isBanner = banner != null;
            a.icon = ri.loadIcon(pm);
            a.art = banner != null ? banner : a.icon;
            a.color = sampleColor(a.pkg, a.art);
            if (Tiles.ICON.equals(Tiles.art(this, a.pkg))) { a.isBanner = false; a.art = a.icon; }
            Drawable mine = Tiles.picture(this, a.pkg, a.label, a.color);
            if (mine != null) {
                a.isBanner = true;
                a.art = mine;
                a.color = sampleColor(Tiles.version(this, a.pkg), mine);
            }
            a.own = mine != null;
            byPkg.put(a.pkg, a);
        }
        return byPkg;
    }

    private void buildApps() {
        Map<String, App> byPkg = null;
        if (appsFuture != null) {
            try { byPkg = appsFuture.get(); } catch (Exception ignored) { }
            appsFuture = null;
        }
        if (byPkg == null) byPkg = loadAppInfos();
        allApps = new HashMap<>(byPkg);

        // Folders: one tile each; their apps leave the list below, unless they're in the dock.
        Map<String, App> folders = new LinkedHashMap<>();
        Set<String> inFolders = new HashSet<>();
        for (Folders.Folder f : Folders.all(this)) {
            App a = folderApp(f);
            if (a == null) continue;
            folders.put(a.pkg, a);
            inFolders.addAll(f.apps);
        }

        List<App> dock = new ArrayList<>();
        for (String p : dockApps) {
            if (p.startsWith("input:")) {
                App in = inputApp(p.substring(6));
                if (in != null) dock.add(in);
            } else if (p.startsWith(Folders.PREFIX)) {
                if (folders.containsKey(p)) dock.add(folders.remove(p));
            } else if (byPkg.containsKey(p)) dock.add(byPkg.remove(p));
        }
        List<App> rest = new ArrayList<>(byPkg.values());
        rest.removeIf(a -> inFolders.contains(a.pkg));
        Collections.sort(rest, (x, y) -> x.label.compareToIgnoreCase(y.label));
        List<App> tops = new ArrayList<>(folders.values());
        Collections.sort(tops, (x, y) -> x.label.compareToIgnoreCase(y.label));
        rest.addAll(0, tops);

        int keepFocus = lastFocusedId;   // removing the focused tile moves focus elsewhere for a moment
        dockRow.removeAllViews();
        grid.removeAllViews();
        lastFocusedId = keepFocus;
        rings.clear();
        recentRings.clear();
        rings.addAll(watchRings);
        dockCards.clear();
        gridCards.clear();

        boolean listLayout = "list".equals(layout);
        for (int i = 0; i < dock.size(); i++) {
            View tile = tile(dock.get(i), 0);
            LinearLayout.LayoutParams p;
            if (listLayout) {
                p = new LinearLayout.LayoutParams(-1, -2);
                p.setMargins(0, i == 0 ? 0 : dp(2), 0, 0);
            } else {
                p = new LinearLayout.LayoutParams(0, -2, 1f);
                p.setMargins(i == 0 ? 0 : dp(10), 0, i == dock.size() - 1 ? 0 : dp(10), 0);
            }
            dockRow.addView(tile, p);
        }

        LinearLayout row = null;
        for (int i = 0; i < rest.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                grid.addView(row, llp(-1, -2, 0, 0, 0, dp(26)));
            }
            View tile = tile(rest.get(i), 2);
            row.addView(tile, cell(i % cols));
        }
        if (row != null) padRow(row, rest.size() % cols);
        appsLabel.setVisibility(rest.isEmpty() ? View.GONE : View.VISIBLE);

        buildRecent(false);
        applyRowState();
        loadShows();

        if (!dock.isEmpty()) { title.setText(dock.get(0).label); setGlow(dock.get(0).color); }
        if (focusPkg != null) {
            for (View c : dockCards) if (focusPkg.equals(((App) c.getTag()).pkg)) lastFocusedId = c.getId();
            for (View c : gridCards) if (focusPkg.equals(((App) c.getTag()).pkg)) lastFocusedId = c.getId();
            focusPkg = null;
        }
        View last = lastFocusedId == View.NO_ID ? null : findViewById(lastFocusedId);
        if (last != null) last.requestFocus();
        else if (!dockCards.isEmpty()) dockCards.get(0).requestFocus();
    }

    private LinearLayout.LayoutParams cell(int col) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        p.setMargins(col == 0 ? 0 : dp(10), 0, col == cols - 1 ? 0 : dp(10), 0);
        return p;
    }

    /** Pad a short last row so tiles keep their width. */
    private void padRow(LinearLayout row, int filled) {
        for (int i = filled; i != 0 && i < cols; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, 1, 1f);
            p.setMargins(dp(10), 0, i == cols - 1 ? 0 : dp(10), 0);
            row.addView(new View(this), p);
        }
    }

    /**
     * Recent row: what you watched (from Now playing, newest first, with the title), then apps you
     * opened from this screen. Dock apps only appear if they have something you watched.
     */
    private void buildRecent(boolean restoreFocus) {
        if (allApps == null) return;
        String keepPkg = null;
        View cur = getCurrentFocus();
        if (restoreFocus && cur != null && recentCards.contains(cur)) keepPkg = ((App) cur.getTag()).pkg;
        LinkedHashMap<String, App> items = new LinkedHashMap<>();
        if (recentRow) {
            try {
                JSONArray w = new JSONArray(Prefs.sp(this).getString("watched", "[]"));
                for (int i = 0; i < w.length() && items.size() < cols; i++) {
                    JSONObject o = w.getJSONObject(i);
                    App base = allApps.get(o.getString("p"));
                    if (base == null || items.containsKey(base.pkg)) continue;
                    App a = copy(base);
                    a.caption = "▶  " + o.optString("t", "");
                    items.put(a.pkg, a);
                }
            } catch (Exception ignored) { }
            for (String p : recentList()) {
                if (items.size() >= cols) break;
                App base = allApps.get(p);
                if (base == null || items.containsKey(p) || dockApps.contains(p)) continue;
                items.put(p, copy(base));
            }
        }
        StringBuilder sig = new StringBuilder(recentRow ? "on" : "off");
        for (App a : items.values()) sig.append('|').append(a.pkg).append(':').append(a.caption);
        if (restoreFocus && sig.toString().equals(recentSig) && recentRowView.getChildCount() > 0) return;  // unchanged
        recentSig = sig.toString();
        recentRowView.removeAllViews();
        recentCards.clear();
        rings.removeAll(recentRings);   // the old tiles' focus rings
        recentRings.clear();
        int i = 0;
        for (App a : items.values()) recentRowView.addView(tile(a, 1), cell(i++));
        padRow(recentRowView, items.size() % cols);
        recentBox.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        recentBox.setAlpha(rowsShown || animOff ? 1f : 0f);
        wireFocus();
        if (keepPkg != null) {
            for (View c : recentCards) if (keepPkg.equals(((App) c.getTag()).pkg)) { c.requestFocus(); return; }
            if (!recentCards.isEmpty()) recentCards.get(0).requestFocus();
        }
    }

    /** Read the shows again in the background; the row is rebuilt only if they changed. */
    private void loadShows() {
        BG.execute(() -> {
            List<KeepWatching.Show> l = KeepWatching.load(this, cols);
            handler.post(() -> { if (!isDestroyed()) buildWatch(l); });
        });
    }

    private void buildWatch(List<KeepWatching.Show> shows) {
        if (allApps == null) return;
        List<App> items = new ArrayList<>();
        StringBuilder sig = new StringBuilder();
        for (KeepWatching.Show s : shows) {
            App base = allApps.get(s.pkg);
            if (base == null) continue;
            App a = copy(base);
            a.show = s;
            a.caption = s.title + (s.detail.isEmpty() ? "" : "  ·  " + s.detail);
            items.add(a);
            sig.append('|').append(s.pkg).append(a.label).append(a.caption).append(s.art).append(Math.round(s.progress * 100)).append(s.open.toUri(0));
        }
        if (sig.toString().equals(watchSig)) return;
        watchSig = sig.toString();
        View cur = getCurrentFocus();
        int at = watchCards.indexOf(cur);
        watchRow.removeAllViews();
        watchCards.clear();
        rings.removeAll(watchRings);
        watchRings.clear();
        for (int i = 0; i < items.size(); i++) watchRow.addView(tile(items.get(i), 4), cell(i));
        padRow(watchRow, items.size() % cols);
        watchBox.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        watchBox.setAlpha(rowsShown || animOff ? 1f : 0f);
        watchBox.setTranslationY(0);
        wireFocus();
        if (at < 0) return;
        if (!watchCards.isEmpty()) watchCards.get(Math.min(at, watchCards.size() - 1)).requestFocus();
        else if (!dockCards.isEmpty()) dockCards.get(0).requestFocus();
    }

    private static final java.util.concurrent.ExecutorService PICS = java.util.concurrent.Executors.newFixedThreadPool(2);

    private void showPicture(ImageView img, KeepWatching.Show s) {
        Bitmap had = KeepWatching.ready(s.art);
        if (had != null) { setShowPicture(img, had); return; }
        PICS.execute(() -> {
            Bitmap b = KeepWatching.picture(this, s.art);
            if (b != null) handler.post(() -> setShowPicture(img, b));
        });
    }

    private static void setShowPicture(ImageView img, Bitmap b) {
        img.setPadding(0, 0, 0, 0);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setImageBitmap(b);
    }

    private static App copy(App b) {
        App a = new App();
        a.pkg = b.pkg; a.label = b.label; a.component = b.component; a.art = b.art; a.icon = b.icon;
        a.isBanner = b.isBanner; a.own = b.own; a.color = b.color;
        return a;
    }

    private List<String> recentList() {
        List<String> out = new ArrayList<>();
        for (String s : Prefs.sp(this).getString("recent", "").split(",")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    static void recordLaunch(Context c, String pkg) {
        List<String> r = new ArrayList<>();
        for (String s : Prefs.sp(c).getString("recent", "").split(",")) if (!s.isEmpty()) r.add(s);
        r.remove(pkg);
        r.add(0, pkg);
        while (r.size() > 12) r.remove(r.size() - 1);
        Prefs.sp(c).edit().putString("recent", TextUtils.join(",", r)).apply();
    }

    private App inputApp(String id) {
        TvInputInfo t = Inputs.find(this, id);
        if (t == null) return null;
        App a = new App();
        a.pkg = "input:" + id;
        a.inputId = id;
        a.label = Inputs.label(this, t);
        a.art = getDrawable(R.drawable.ic_tile_input).mutate();
        a.art.setTint(0xE6FFFFFF);
        a.isBanner = false;
        a.color = 0xFF5E7A9E;
        return a;
    }

    /** A folder as a tile, or null while none of its apps are on the TV. */
    private App folderApp(Folders.Folder f) {
        List<Drawable> art = new ArrayList<>(), icons = new ArrayList<>();
        App first = null;
        for (String p : f.apps) {
            App in = allApps.get(p);
            if (in == null) continue;
            if (first == null) first = in;
            if (art.size() < 4) { art.add(in.art); icons.add(in.icon != null ? in.icon : in.art); }
        }
        if (first == null) return null;
        App a = new App();
        a.pkg = f.key();
        a.folder = f;
        a.label = f.name;
        a.isBanner = true;
        a.art = new android.graphics.drawable.BitmapDrawable(getResources(), Folders.art(art, false));
        a.icon = new android.graphics.drawable.BitmapDrawable(getResources(), Folders.art(icons, true));
        a.color = first.color;
        return a;
    }

    /** The open folder: its name and apps over a darkened home screen. */
    private void openFolder(View from, App folder) {
        if (popup != null) popup.dismiss();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(dp(48), dp(40), dp(48), dp(40));
        TextView name = text(34, "sans-serif-light", Color.WHITE);
        name.setText(folder.label);
        box.addView(name, llp(-2, -2, 0, 0, 0, dp(26)));
        folderCards.clear();
        List<GradientRing> before = new ArrayList<>(rings);
        int per = Math.min(cols, 5), w = (getResources().getDisplayMetrics().widthPixels - dp(96)) / per - dp(20);
        LinearLayout row = null;
        int n = 0;
        for (String p : folder.folder.apps) {
            App in = allApps.get(p);
            if (in == null) continue;
            if (n++ % per == 0) {
                row = new LinearLayout(this);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                box.addView(row, llp(-2, -2, 0, 0, 0, dp(20)));
            }
            row.addView(tile(in, 3), llp(w, -2, dp(10), 0, dp(10), 0));
        }
        for (int i = 0; i < folderCards.size(); i++) {
            View v = folderCards.get(i);
            v.setNextFocusLeftId(folderCards.get(i % per == 0 ? i : i - 1).getId());
            v.setNextFocusRightId(folderCards.get(i % per == per - 1 || i == folderCards.size() - 1 ? i : i + 1).getId());
            v.setNextFocusUpId(folderCards.get(i < per ? i : i - per).getId());
            v.setNextFocusDownId(folderCards.get(i / per == (folderCards.size() - 1) / per ? i : Math.min(folderCards.size() - 1, i + per)).getId());
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this); // only a very full folder needs it
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackgroundColor(0xE6000000);
        sv.addView(box, new FrameLayout.LayoutParams(-1, -2));
        PopupWindow pw = new PopupWindow(sv, -1, -1, true);
        folderTile = from;
        pw.setOnDismissListener(() -> {
            if (popup == pw) popup = null;
            rings.retainAll(before);
            if (from.isAttachedToWindow()) from.requestFocus();
            resetIdle();
        });
        popup = pw;
        pw.setAnimationStyle(0);
        pw.showAtLocation(getWindow().getDecorView(), Gravity.CENTER, 0, 0);
        folderCards.get(0).requestFocus();
        if (animOff) return;
        sv.setAlpha(0f);
        sv.animate().alpha(1f).setDuration(dur(180)).start();
        box.setScaleX(0.9f);
        box.setScaleY(0.9f);
        box.animate().scaleX(1f).scaleY(1f).setDuration(dur(260)).setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    private final List<View> folderCards = new ArrayList<>();
    private View folderTile; // the tile the open folder came from

    private void folderMenu(View anchor, App app) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (Folders.Folder f : Folders.all(this)) {
            if (f.apps.contains(app.pkg)) continue;
            labels.add(f.name);
            actions.add(() -> moveToFolder(app, f.id, f.name));
        }
        for (String s : new String[]{"Tools", "Streaming", "Games"}) {
            if (labels.contains(s)) continue;
            boolean taken = false;
            for (Folders.Folder f : Folders.all(this)) taken |= f.name.equalsIgnoreCase(s);
            if (taken) continue;
            labels.add("New: " + s);
            actions.add(() -> moveToFolder(app, null, s));
        }
        labels.add("New, with another name…");
        actions.add(() -> nameDialog("Folder name", "", s -> moveToFolder(app, null, s)));
        showMenu(anchor, labels, actions, null, dp(230), "Move " + app.label + " to a folder");
    }

    private void moveToFolder(App app, String id, String name) {
        String key = Folders.add(this, app.pkg, id, name);
        applyAppChanges(key);
        toast(app.label + " is now in " + name);
    }

    private void nameDialog(String titleText, String now, PinDone done) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setSingleLine(true);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        e.setText(now);
        e.setSelection(now.length());
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(e);
        Runnable ok = () -> { String s = e.getText().toString().trim(); if (!s.isEmpty()) done.accept(s); };
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(titleText).setView(wrap)
                .setPositiveButton("OK", (dlg, w) -> ok.run())
                .setNegativeButton("Cancel", null).create();
        e.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId != EditorInfo.IME_ACTION_DONE) return false;
            d.dismiss();
            ok.run();
            return true;
        });
        d.show();
        e.requestFocus();
    }

    /** section: 0 = dock, 1 = recent, 3 = in an open folder, 4 = continue watching, 2 = all apps. A 16:9 card; the name shows under it while focused. */
    private View tile(App app, int section) {
        boolean inDock = section == 0;
        boolean listRow = inDock && "list".equals(layout);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(listRow ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        GradientDrawable rowBg = new GradientDrawable();
        rowBg.setCornerRadius(dp(14));
        rowBg.setColor(Color.TRANSPARENT);
        if (listRow) {
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(8), dp(6), dp(12), dp(6));
            box.setBackground(rowBg);
        }

        // Tile style: rounded (default), circle, poster (dock only) or glass. List rows stay rounded.
        String style = listRow ? "rounded" : tileStyle;
        if ("poster".equals(style) && !inDock || section == 4 && !"glass".equals(style)) style = "rounded";
        boolean circle = "circle".equals(style), poster = "poster".equals(style), glass = "glass".equals(style);
        FrameLayout card = new AspectFrame(this, circle ? 1f : poster ? 1.5f : 9f / 16f);
        card.setId(View.generateViewId());
        card.setFocusable(true);
        card.setClickable(true);
        card.setTag(app);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                if (circle) o.setOval(0, 0, v.getWidth(), v.getHeight());
                else o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(poster ? 14 : 10));
            }
        });
        GradientDrawable bg = new GradientDrawable();
        if (circle || poster) {
            bg.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            bg.setColors(new int[]{darken(app.color, 0.75f), darken(app.color, 0.28f)});
        } else {
            bg.setColor(app.isBanner ? 0xFF1C1C1E : darken(app.color, 0.45f));
        }
        card.setBackground(bg);

        ImageView img = new ImageView(this);
        img.setImageDrawable(circle && app.icon != null && !app.own ? app.icon : app.art);
        if (circle) {
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
            img.setPadding(dp(20), dp(20), dp(20), dp(20));
        } else if (poster) {
            // Poster: app art in the middle of a tall colour card, name along the bottom.
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            card.addView(img, lp(-1, -1, Gravity.CENTER, dp(8), dp(10), dp(8), dp(30)));
            TextView pn = text(11, "sans-serif-medium", Color.WHITE);
            pn.setText(app.label);
            pn.setSingleLine(true);
            pn.setEllipsize(TextUtils.TruncateAt.END);
            pn.setGravity(Gravity.CENTER);
            card.addView(pn, lp(-1, -2, Gravity.BOTTOM, dp(6), 0, dp(6), dp(10)));
        } else if (app.isBanner) {
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
        } else {
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
            img.setPadding(dp(22), dp(14), dp(22), dp(14));
        }
        if (app.inputId != null && !poster) {
            // Input tiles: icon plus the input's name on the card itself.
            img.setPadding(dp(30), dp(10), dp(30), dp(30));
            TextView name = text(11, "sans-serif-medium", Color.WHITE);
            name.setText(app.label);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            card.addView(name, lp(-1, -2, Gravity.BOTTOM, dp(6), 0, dp(6), dp(8)));
        }

        if (app.show != null) {
            showPicture(img, app.show);
            ImageView from = new ImageView(this); // whose show it is
            from.setImageDrawable(app.icon);
            card.addView(from, lp(dp(22), dp(22), Gravity.TOP | Gravity.START, dp(7), dp(7), 0, 0));
            if (app.show.progress >= 0.01f) {
                LinearLayout line = new LinearLayout(this);
                GradientDrawable track = new GradientDrawable(), bar = new GradientDrawable();
                track.setCornerRadius(dp(2));
                track.setColor(0x99000000);
                track.setStroke(1, 0x40FFFFFF);
                bar.setCornerRadius(dp(2));
                bar.setColor(Color.WHITE);
                line.setBackground(track);
                View done = new View(this);
                done.setBackground(bar);
                float part = Math.max(0.04f, app.show.progress); // a little is still visible
                line.addView(done, new LinearLayout.LayoutParams(0, -1, part));
                line.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 1f - part));
                card.addView(line, lp(-1, dp(4), Gravity.BOTTOM, dp(10), 0, dp(10), dp(8))); // clear of the round corners
            }
        }

        if (glass) {
            // Glass: a permanent glossy reflection and a fine light edge.
            View gloss = new View(this);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0x55FFFFFF, 0x14FFFFFF, 0x00FFFFFF, 0x00FFFFFF});
            g.setCornerRadius(dp(10));
            g.setStroke(dp(1), 0x4DFFFFFF);
            gloss.setBackground(g);
            card.addView(gloss, new FrameLayout.LayoutParams(-1, -1));
        }

        // Focus ring and sheen, drawn above the art.
        View shine = new View(this);
        GradientRing gring = null;
        float ringRadius = circle ? dp(400) : dp(poster ? 14 : 10);
        if (gradientFocus) {
            gring = new GradientRing(app.color, dp(3.5f), ringRadius);
            if (wallColours) gring.setStops(Prefs.gradientFor(Frost.palette[0], Frost.palette[1]));
            rings.add(gring);
            if (section == 1) recentRings.add(gring);
            if (section == 4) watchRings.add(gring);
            shine.setBackground(gring);
        } else {
            GradientDrawable ring = new GradientDrawable();
            if (circle) ring.setShape(GradientDrawable.OVAL);
            ring.setCornerRadius(ringRadius);
            ring.setStroke(dp(accent == 0xFFFFFFFF ? 2 : 3), withAlpha(accent, 0.9f));
            ring.setOrientation(GradientDrawable.Orientation.TL_BR);
            ring.setColors(new int[]{0x26FFFFFF, 0x00FFFFFF, 0x00FFFFFF});
            shine.setBackground(ring);
        }
        final GradientRing ringAnim = gring;
        shine.setAlpha(0f);
        card.addView(shine, new FrameLayout.LayoutParams(-1, -1));
        if (isLocked(app.pkg)) {
            TextView lock = text(12, "sans-serif", Color.WHITE);
            lock.setText("🔒");
            card.addView(lock, lp(-2, -2, Gravity.TOP | Gravity.END, 0, dp(4), dp(6), 0));
        }

        if (circle || poster) box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(card, listRow ? new LinearLayout.LayoutParams(dp(84), -2)
                : circle ? new LinearLayout.LayoutParams(dp(inDock ? 96 : 84), -2)
                : poster ? new LinearLayout.LayoutParams(dp(106), -2)
                : new LinearLayout.LayoutParams(-1, -2));

        TextView label = text(listRow ? 15 : 11, listRow ? "sans-serif" : "sans-serif-medium",
                listRow ? panelText() : section == 0 || section == 3 ? Color.WHITE : onShade());
        boolean alwaysLabel = (inDock && dockNames) || app.caption != null || listRow;
        label.setText(app.caption != null ? app.caption : app.label);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(listRow ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.CENTER);
        label.setAlpha(listRow ? 1f : alwaysLabel ? 0.85f : 0f);
        if (listRow) box.addView(label, llp(0, -2, dp(14), 0, 0, 0));
        else if (!inDock || alwaysLabel) box.addView(label, llp(-1, -2, 0, dp(10), 0, 0));
        if (listRow) ((LinearLayout.LayoutParams) label.getLayoutParams()).weight = 1f;

        card.setOnClickListener(v -> pressThen(v, () -> { if (app.folder != null) openFolder(v, app); else openApp(app); }));
        card.setOnLongClickListener(v -> { showAppMenu(v, app, section); return true; });
        card.setOnFocusChangeListener((v, has) -> {
            float s = has ? (listRow ? 1.04f : inDock ? 1.12f : 1.1f) : 1f;
            if (listRow) {
                int t = paintFocus(rowBg, has, Color.TRANSPARENT, app.color);
                label.setTextColor(has ? t : panelText());
            }
            sweep(ringAnim, has);
            v.animate().scaleX(s).scaleY(s).translationZ(has && !listRow ? dp(14) : 0)
                    .setInterpolator(has ? new OvershootInterpolator(1.8f) : new DecelerateInterpolator())
                    .setDuration(dur(has ? 320 : 200)).start();
            shine.animate().alpha(has ? 1f : 0f).setDuration(dur(160)).start();
            if (!listRow) label.animate().alpha(has ? 1f : (alwaysLabel ? 0.85f : 0f)).translationY(has ? dp(4) : 0).setDuration(dur(200)).start();
            if (!has || section == 3) return;
            lastFocusedId = v.getId();
            if (inDock) {
                setTitle(app.label);
                animateGlow(wallColours ? Frost.palette[0] : app.color);
                parallaxTo(dockCards.indexOf(v));
                fadeGlow(1f);
                hideRows();
                scroll.smoothScrollTo(0, 0);
            } else {
                fadeGlow(0.35f);
                title.animate().alpha(0f).setDuration(dur(200)).start();
                revealRows();
                scrollToRow(box);
            }
        });

        (inDock ? dockCards : section == 1 ? recentCards : section == 4 ? watchCards : section == 3 ? folderCards : gridCards).add(card);
        return box;
    }

    /** The app name above the dock slides out and the new one slides in. */
    private void setTitle(String s) {
        if (animOff || s.contentEquals(title.getText())) {
            title.animate().cancel();
            title.setText(s);
            title.setTranslationX(0);
            title.animate().alpha(1f).setDuration(dur(200)).start();
            return;
        }
        title.animate().cancel();
        title.animate().alpha(0f).translationX(-dp(10)).setDuration(dur(110))
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(() -> {
                    title.setText(s);
                    title.setTranslationX(dp(14));
                    title.animate().alpha(1f).translationX(0).setDuration(dur(260))
                            .setInterpolator(new DecelerateInterpolator(2f)).start();
                }).start();
    }

    /** Views below the dock: the Recent block, the "ALL APPS" label and each grid row. */
    private List<View> belowRows() {
        List<View> out = new ArrayList<>();
        if (watchBox.getVisibility() == View.VISIBLE) out.add(watchBox);
        if (recentBox.getVisibility() == View.VISIBLE) out.add(recentBox);
        if (appsLabel.getVisibility() == View.VISIBLE) out.add(appsLabel);
        for (int i = 0; i < grid.getChildCount(); i++) out.add(grid.getChildAt(i));
        return out;
    }

    /** Rows glide up one after another the first time you go below the dock. */
    private void revealRows() {
        if (rowsShown) return;
        rowsShown = true;
        List<View> rows = belowRows();
        for (int i = 0; i < rows.size(); i++) {
            View v = rows.get(i);
            v.animate().cancel();
            if (animOff) { v.setAlpha(1f); v.setTranslationY(0); continue; }
            if (animFull) v.setTranslationY(dp(28));
            v.animate().alpha(1f).translationY(0).setStartDelay(animFull ? Math.min(i, 6) * 55L : 0)
                    .setDuration(dur(380)).setInterpolator(new DecelerateInterpolator(2f)).start();
        }
    }

    /** Back on the dock: the rows fade away so the photo is clean again. */
    private void hideRows() {
        if (!rowsShown || animOff) return;
        rowsShown = false;
        for (View v : belowRows()) {
            v.animate().cancel();
            v.animate().alpha(0f).setStartDelay(0).setDuration(dur(240)).start();
        }
    }

    /** After a rebuild, match the rows to the current reveal state. */
    private void applyRowState() {
        for (View v : belowRows()) {
            v.animate().cancel();
            v.setAlpha(rowsShown || animOff ? 1f : 0f);
            v.setTranslationY(0);
        }
    }

    /**
     * Gradient focus ring: slowly turn the gradient around the focused tile (Full motion). Stepped
     * 15 times a second rather than every frame, and it settles after a few seconds without a key
     * press, so an idle home screen isn't repainted continuously (every repaint is a full-screen
     * GPU pass on this TV).
     */
    private GradientRing sweepRing;
    private float sweepPhase;
    private long sweepUntil;
    private static final long SWEEP_STEP = 66, SWEEP_IDLE = 8000;
    private final Runnable sweepTick = new Runnable() {
        @Override public void run() {
            if (sweepRing == null) return;
            sweepPhase = (sweepPhase + SWEEP_STEP / 4000f) % 1f;
            sweepRing.setPhase(sweepPhase);
            if (SystemClock.uptimeMillis() < sweepUntil) handler.postDelayed(this, SWEEP_STEP);
        }
    };

    private void sweep(GradientRing ring, boolean on) {
        if (ring == null) return;
        if (!on) {
            if (ring == sweepRing) { handler.removeCallbacks(sweepTick); sweepRing = null; }
            ring.setPhase(0f);
            return;
        }
        if (!animFull) { ring.setPhase(0f); return; }
        sweepRing = ring;
        sweepPhase = 0f;
        wakeSweep();
    }

    /** A key press: let the focused ring turn again for a few seconds. */
    private void wakeSweep() {
        if (sweepRing == null) return;
        boolean stopped = SystemClock.uptimeMillis() >= sweepUntil;
        sweepUntil = SystemClock.uptimeMillis() + SWEEP_IDLE;
        if (stopped || !handler.hasCallbacks(sweepTick)) { handler.removeCallbacks(sweepTick); handler.post(sweepTick); }
    }

    /** Panel background with frosted glass behind it (or the plain panel when frost is off). */
    private Drawable frost(GradientDrawable g, float radius) {
        return frostOn ? new Frost.Panel(g, radius, false) : g;
    }

    /** Repaint the frosted panels (the photo behind them drifts, scrolls and moves with parallax). */
    private void invalidateFrost() {
        if (!frostOn) return;
        if (dockRow != null) dockRow.invalidate();
        for (TextView p : pills) p.invalidate();
        if (qrCode != null) qrCode.invalidate();
        if (nowCard != null && nowCard.getVisibility() == View.VISIBLE) nowCard.invalidate();
        if (popup != null && popup.getContentView() != null) popup.getContentView().invalidate();
    }

    /** Parallax: the photo slides a little the other way as focus moves along the dock. */
    private void parallaxTo(int index) {
        if (!parallaxOn || index < 0 || wallLayer == null) return;
        float mid = (dockCards.size() - 1) / 2f;
        float tx = (mid - index) * dp(9);
        wallLayer.animate().translationX(tx).setDuration(dur(900)).setInterpolator(new DecelerateInterpolator(2f))
                .setUpdateListener(a -> invalidateFrost()).start();
    }

    /** "Wallpaper colours": recolour glow, focus rings and the frost tint from the photo. */
    private void applyPalette() {
        if (!wallColours) { Frost.tint = 0; return; }
        int[] pal = Frost.palette;
        Frost.tint = withAlpha(darken(pal[0], 0.55f), 0.22f);
        int[] stops = Prefs.gradientFor(pal[0], pal[1]);
        for (GradientRing r : rings) r.setStops(stops);
        animateGlow(pal[0]);
        View f = getCurrentFocus();
        if (f != null && f.getOnFocusChangeListener() != null) f.getOnFocusChangeListener().onFocusChange(f, true);
    }

    /** Weather effects: Auto follows the current weather and time of day. */
    private void updateFx() {
        if (fx == null) return;
        String mode = fxPref;
        if ("auto".equals(mode)) {
            SharedPreferences sp = Prefs.sp(this);
            int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            boolean have = sp.getBoolean("wxOn", false) && sp.contains("wxCode");
            mode = WeatherFx.forWeather(sp.getInt("wxCode", 0), h < 6 || h >= 19, have);
        }
        fx.setMode(mode);
        if (fx.isRunning()) kickMotion();
    }

    /** A quick "press" squish on the tile, then the action. */
    private void pressThen(View card, Runnable action) {
        if (animOff) { action.run(); return; }
        float back = card.getScaleX();
        card.animate().scaleX(back * 0.93f).scaleY(back * 0.93f).setDuration(90)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(() -> {
                    card.animate().scaleX(back).scaleY(back).setDuration(200)
                            .setInterpolator(new OvershootInterpolator(2f)).start();
                    action.run();
                }).start();
    }

    /** After moving a dock app left/right, slide the two swapped tiles into their new places. */
    private void animateSwap(String pkg, int delta) {
        if (animOff) return;
        dockRow.post(() -> {
            int idx = -1;
            for (int i = 0; i < dockCards.size(); i++) if (pkg.equals(((App) dockCards.get(i).getTag()).pkg)) idx = i;
            int other = idx - delta;
            if (idx < 0 || other < 0 || other >= dockCards.size()) return;
            View mb = (View) dockCards.get(idx).getParent(), ob = (View) dockCards.get(other).getParent();
            if ("list".equals(layout)) {
                float dy = mb.getY() - ob.getY();
                mb.setTranslationY(-dy);
                ob.setTranslationY(dy);
                mb.animate().translationY(0).setDuration(dur(320)).setInterpolator(new OvershootInterpolator(1.1f)).start();
                ob.animate().translationY(0).setDuration(dur(320)).setInterpolator(new DecelerateInterpolator(2f)).start();
                return;
            }
            float dx = mb.getX() - ob.getX();
            mb.setTranslationX(-dx);
            ob.setTranslationX(dx);
            mb.animate().translationX(0).setDuration(dur(340)).setInterpolator(new OvershootInterpolator(1.1f)).start();
            ob.animate().translationX(0).setDuration(dur(340)).setInterpolator(new DecelerateInterpolator(2f)).start();
        });
    }

    private void openApp(App app) {
        if (app.show != null) {
            recordLaunch(this, app.pkg);
            if (!launch(new Intent(app.show.open))) openPackage(app.pkg); // the app no longer knows that link
            return;
        }
        if (app.inputId != null) { switchInput(app.inputId); return; }
        Runnable go = () -> {
            recordLaunch(this, app.pkg);
            launch(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                    .setComponent(app.component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        };
        if (isLocked(app.pkg)) askPin("Enter PIN to open " + app.label, go);
        else go.run();
    }

    /** Explicit D-pad targets between the top bar, dock, recent row and grid rows. */
    private void wireFocus() {
        if (pills.isEmpty()) return;
        List<List<View>> rows = new ArrayList<>();
        if ("list".equals(layout)) { for (View d : dockCards) rows.add(Collections.singletonList(d)); }
        else if (!dockCards.isEmpty()) rows.add(dockCards);
        if (!watchCards.isEmpty()) rows.add(watchCards);
        if (!recentCards.isEmpty()) rows.add(recentCards);
        for (int s = 0; s < gridCards.size(); s += cols) rows.add(gridCards.subList(s, Math.min(gridCards.size(), s + cols)));

        boolean now = nowCard != null && nowCard.getVisibility() == View.VISIBLE;
        boolean wx = weather != null && weather.getVisibility() == View.VISIBLE;
        boolean qr = qrCode != null && qrCode.getVisibility() == View.VISIBLE;
        View firstRowMid = rows.isEmpty() ? null : rows.get(0).get(Math.min(rows.get(0).size() - 1, rows.get(0).size() / 2));
        for (int i = 0; i < pills.size(); i++) {
            View p = pills.get(i);
            p.setNextFocusLeftId(i == 0 ? (qr ? qrCode.getId() : wx ? weather.getId() : p.getId()) : pills.get(i - 1).getId());
            p.setNextFocusRightId(i == pills.size() - 1 ? p.getId() : pills.get(i + 1).getId());
            p.setNextFocusUpId(p.getId());
            p.setNextFocusDownId(now ? nowCard.getId() : firstRowMid != null ? firstRowMid.getId() : p.getId());
        }
        if (qr) {
            qrCode.setNextFocusLeftId(wx ? weather.getId() : qrCode.getId());
            qrCode.setNextFocusRightId(pills.get(0).getId());
            qrCode.setNextFocusUpId(qrCode.getId());
            qrCode.setNextFocusDownId(pills.get(0).getNextFocusDownId());
        }
        if (wx) {
            weather.setNextFocusRightId(qr ? qrCode.getId() : pills.get(0).getId());
            weather.setNextFocusLeftId(weather.getId());
            weather.setNextFocusUpId(weather.getId());
            weather.setNextFocusDownId(rows.isEmpty() ? weather.getId() : rows.get(0).get(0).getId());
        }
        if (nowCard != null) {
            nowCard.setNextFocusUpId(pills.get(pills.size() - 1).getId());
            nowCard.setNextFocusDownId(firstRowMid != null ? firstRowMid.getId() : nowCard.getId());
            nowCard.setNextFocusLeftId(nowCard.getId());
            nowCard.setNextFocusRightId(nowCard.getId());
        }
        int topId = now ? nowCard.getId() : pills.get(0).getId();
        for (int r = 0; r < rows.size(); r++) {
            List<View> row = rows.get(r);
            for (int i = 0; i < row.size(); i++) {
                View c = row.get(i);
                c.setNextFocusLeftId(i == 0 ? c.getId() : row.get(i - 1).getId());
                c.setNextFocusRightId(i == row.size() - 1 ? c.getId() : row.get(i + 1).getId());
                c.setNextFocusUpId(r == 0 ? topId : rows.get(r - 1).get(Math.min(i, rows.get(r - 1).size() - 1)).getId());
                c.setNextFocusDownId(r == rows.size() - 1 ? c.getId()
                        : rows.get(r + 1).get(Math.min(i, rows.get(r + 1).size() - 1)).getId());
            }
        }
    }

    private void scrollToRow(View tileBox) {
        View row = (View) tileBox.getParent();
        int y = 0;
        for (View v = row; v != null && v != content; v = (View) v.getParent()) y += v.getTop();
        int screenH = getResources().getDisplayMetrics().heightPixels;
        // First row below the dock: slide the dock band up to the top edge; later rows centre on screen.
        boolean firstBelowDock = !"list".equals(layout) && (watchBox.getVisibility() == View.VISIBLE ? row == watchRow : recentBox.getVisibility() == View.VISIBLE ? row == recentRowView
                : grid.getChildCount() > 0 && row == grid.getChildAt(0));
        View band = (View) dockRow.getParent();
        int target = firstBelowDock
                ? hero.getTop() + band.getTop() + dockRow.getTop() - dp(22)
                : y - (int) (screenH * 0.42f);
        int max = Math.max(0, content.getHeight() - scroll.getHeight());
        scroll.smoothScrollTo(0, Math.max(0, Math.min(target, max)));
    }

    // ---------------------------------------------------------------- inputs

    private void showInputs(View anchor) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        List<Runnable> longActions = new ArrayList<>();
        for (TvInputInfo t : Inputs.list(this)) {
            String id = t.getId();
            labels.add(Inputs.label(this, t));
            actions.add(() -> switchInput(id));
            longActions.add(() -> {
                List<String> d = new ArrayList<>(dockApps);
                if (!d.contains("input:" + id)) d.add("input:" + id);
                Prefs.setDock(this, d);
                applyAppChanges("input:" + id);
                toast(Inputs.label(this, t) + " added to the dock");
            });
        }
        if (Inputs.tuner(this)) { labels.add("Live TV"); actions.add(this::openLiveTv); longActions.add(null); }
        if (labels.isEmpty()) { labels.add("Settings"); actions.add(() -> launch(new Intent(Settings.ACTION_SETTINGS))); longActions.add(null); }
        showMenu(anchor, labels, actions, longActions, dp(230), "Hold OK on an input to add it to the dock");
    }

    private void switchInput(String id) {
        Intent i = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!launch(i)) toast("This TV doesn't let apps switch to that input");
    }

    private void openLiveTv() {
        if (!launch(new Intent(Intent.ACTION_VIEW, TvContract.Channels.CONTENT_URI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
            toast("This TV has no app for live TV");
    }

    // ---------------------------------------------------------------- menus

    private void showAppMenu(View tile, App app, int section) {
        View anchor = section == 3 ? folderTile : tile; // the menu closes the folder, so it opens at the folder's tile
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (app.show != null) {
            labels.add("Open");
            actions.add(() -> openApp(app));
            labels.add("Open " + app.label);
            actions.add(() -> { recordLaunch(this, app.pkg); openPackage(app.pkg); });
            labels.add("Don't show " + app.label + " here");
            actions.add(() -> { KeepWatching.leaveOut(this, app.pkg, true); rev = Prefs.rev(this); loadShows(); toast("Bring it back in Settings › Apps"); });
            showMenu(anchor, labels, actions, null, dp(250), null);
            return;
        }
        int pos = dockApps.indexOf(app.pkg);
        if (section == 0) {
            boolean vertical = "list".equals(layout);
            if (pos > 0) { labels.add(vertical ? "▲  Move up" : "◀  Move left"); actions.add(() -> moveInDock(app.pkg, -1)); }
            if (pos >= 0 && pos < dockApps.size() - 1) { labels.add(vertical ? "▼  Move down" : "Move right  ▶"); actions.add(() -> moveInDock(app.pkg, 1)); }
            labels.add("Remove from dock");
            actions.add(() -> { List<String> d = new ArrayList<>(dockApps); d.remove(app.pkg); Prefs.setDock(this, d); applyAppChanges(null); });
        } else if (!dockApps.contains(app.pkg)) {
            labels.add("Add to dock");
            actions.add(() -> { Folders.takeOut(this, app.pkg); List<String> d = Prefs.dock(this); d.remove(app.pkg); d.add(app.pkg); Prefs.setDock(this, d); applyAppChanges(app.pkg); });
        }
        if (app.folder != null) {
            labels.add("Rename folder");
            actions.add(() -> nameDialog("Folder name", app.label, s -> { Folders.rename(this, app.pkg, s); applyAppChanges(app.pkg); }));
            labels.add("Remove folder");
            actions.add(() -> { Folders.remove(this, app.pkg); applyAppChanges(app.folder.apps.get(0)); toast("Its apps are back in All apps"); });
        } else if (app.inputId == null) {
            if (section == 3) {
                labels.add("Take out of folder");
                actions.add(() -> { Folders.takeOut(this, app.pkg); applyAppChanges(app.pkg); });
            }
            labels.add("Move to folder…");
            actions.add(() -> folderMenu(anchor, app));
            labels.add("Name and picture…");
            actions.add(() -> lookMenu(anchor, app));
            boolean locked = isLocked(app.pkg);
            labels.add(locked ? "Remove PIN lock" : "Lock with PIN");
            actions.add(() -> toggleLock(app, !locked));
            labels.add("Hide app");
            actions.add(() -> { Prefs.setHidden(this, app.pkg, true); applyAppChanges(null);
                toast(app.label + " hidden. Bring it back in Customize"); });
            if (!getPackageName().equals(app.pkg)) {
                labels.add("Force stop");
                actions.add(() -> {
                    boolean auto = ForceStop.enabled(this);
                    if (launch(ForceStop.request(this, app.pkg, app.label)) && !auto) toast("Choose Force stop on this page");
                });
            }
            labels.add("App info");
            actions.add(() -> launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.pkg))));
            if (Tiles.removable(this, app.pkg)) {
                labels.add("Uninstall");
                Runnable go = () -> { // Android asks you to confirm
                    if (!launch(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg)))) toast("This TV can't uninstall apps from here");
                };
                actions.add(() -> { if (locked) askPin("Enter PIN to uninstall " + app.label, go); else go.run(); });
            }
        }
        showMenu(anchor, labels, actions, null, dp(220), null);
    }

    /** Your own name and picture for an app. */
    private void lookMenu(View anchor, App app) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        String now = Tiles.art(this, app.pkg);
        labels.add("Rename…");
        actions.add(() -> nameDialog("Name", app.label, s -> { Tiles.rename(this, app.pkg, s); applyAppChanges(app.pkg); }));
        if (Tiles.renamed(this, app.pkg)) {
            labels.add("Original name");
            actions.add(() -> { Tiles.rename(this, app.pkg, null); applyAppChanges(app.pkg); });
        }
        labels.add("Use a photo…");
        actions.add(() -> pickPhoto(app.pkg));
        if (!Tiles.TEXT.equals(now)) { labels.add("Show its name instead"); actions.add(() -> setArt(app.pkg, Tiles.TEXT)); }
        if (!Tiles.ICON.equals(now)) { labels.add("Show its icon"); actions.add(() -> setArt(app.pkg, Tiles.ICON)); }
        if (!now.isEmpty()) { labels.add("Original picture"); actions.add(() -> setArt(app.pkg, null)); }
        showMenu(anchor, labels, actions, null, dp(230), null);
    }

    private void setArt(String pkg, String kind) {
        Tiles.setArt(this, pkg, kind);
        applyAppChanges(pkg);
    }

    private static final int ASK_PHOTOS = 1;
    private static String photoFor; // the app a photo is being picked for, while Android asks for permission

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        String pkg = photoFor;
        photoFor = null;
        if (code != ASK_PHOTOS || pkg == null || results.length == 0) return;
        if (canReadPhotos(this)) pickPhoto(pkg); else toast("DepthLauncher can't see your photos without that permission");
    }

    /** A page of the photos on this TV to pick from. */
    private void pickPhoto(String pkg) {
        if (!canReadPhotos(this)) { photoFor = pkg; requestPermissions(new String[]{PHOTOS}, ASK_PHOTOS); return; }
        List<String> photos = myPhotos(this);
        if (photos.isEmpty()) { toast("No photos on this TV yet. Put some in Pictures or Download first"); return; }
        android.widget.GridView g = new android.widget.GridView(this);
        g.setNumColumns(5);
        g.setHorizontalSpacing(dp(12));
        g.setVerticalSpacing(dp(12));
        g.setPadding(dp(24), dp(16), dp(24), dp(24));
        g.setClipToPadding(false);
        g.setDrawSelectorOnTop(true);
        GradientDrawable ring = new GradientDrawable();
        ring.setStroke(dp(3), Color.WHITE);
        g.setSelector(ring);
        g.setAdapter(new android.widget.BaseAdapter() {
            @Override public int getCount() { return photos.size(); }
            @Override public Object getItem(int i) { return photos.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View old, android.view.ViewGroup parent) {
                ImageView v = old != null ? (ImageView) old : new ImageView(MainActivity.this);
                String src = photos.get(i);
                v.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(84)));
                v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                v.setBackgroundColor(0x22FFFFFF);
                v.setImageDrawable(null);
                v.setTag(src);
                PICS.execute(() -> {
                    if (!src.equals(v.getTag())) return; // scrolled past
                    Bitmap b = decode(MainActivity.this, src, 320);
                    handler.post(() -> { if (src.equals(v.getTag())) v.setImageBitmap(b); });
                });
                return v;
            }
        });
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Pick a photo").setView(g)
                .setNegativeButton("Cancel", null).create();
        g.setOnItemClickListener((p, v, i, id) -> {
            d.dismiss();
            PICS.execute(() -> {
                boolean ok = Tiles.savePhoto(this, pkg, photos.get(i));
                handler.post(() -> { if (ok) setArt(pkg, Tiles.PHOTO); else toast("Couldn't open that photo"); });
            });
        });
        d.show();
        if (d.getWindow() != null) d.getWindow().setLayout(dp(780), dp(440));
        g.requestFocus();
    }

    private void moveInDock(String pkg, int delta) {
        List<String> d = new ArrayList<>(dockApps);
        int i = d.indexOf(pkg), j = i + delta;
        if (i < 0 || j < 0 || j >= d.size()) return;
        Collections.swap(d, i, j);
        Prefs.setDock(this, d);
        applyAppChanges(pkg);
        animateSwap(pkg, delta);
    }

    /** Re-read dock/hidden/locks from Prefs and rebuild the tiles in place (no full restart). */
    private void applyAppChanges(String focus) {
        rev = Prefs.rev(this);
        dockApps = Prefs.dock(this);
        loadHidden();
        focusPkg = focus;
        if (focus == null) lastFocusedId = View.NO_ID;
        buildApps();
    }

    private void showQuickSettings(View anchor) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Picture"); actions.add(() -> settingsScreen(Settings.ACTION_DISPLAY_SETTINGS));
        labels.add("Sound"); actions.add(() -> settingsScreen(Settings.ACTION_SOUND_SETTINGS));
        labels.add("Remotes & Bluetooth"); actions.add(() -> settingsScreen("com.android.tv.settings.ACCESSORIES_CONNECTED_DEVICES"));
        labels.add("Network & Wi-Fi"); actions.add(() -> settingsScreen(Settings.ACTION_WIFI_SETTINGS));
        labels.add("Date & time"); actions.add(() -> settingsScreen(Settings.ACTION_DATE_SETTINGS));
        labels.add("Apps"); actions.add(() -> settingsScreen(Settings.ACTION_APPLICATION_SETTINGS));
        labels.add("All settings"); actions.add(() -> settingsScreen(Settings.ACTION_SETTINGS));
        labels.add("DepthLauncher settings"); actions.add(this::openCustomize);
        showMenu(anchor, labels, actions, null, dp(230), null);
    }

    private void settingsScreen(String action) {
        if (!launch(new Intent(action))) launch(new Intent(Settings.ACTION_SETTINGS));
    }

    private void showSleepMenu(View anchor) {
        if (!SleepTimer.adminActive(this)) {
            toast("One-time step: approve \"Home\" so the sleep timer may turn the TV off");
            launch(SleepTimer.requestAdmin(this));
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        long left = SleepTimer.remaining(this);
        if (left > 0) {
            labels.add("Cancel timer (" + minutesLeft(left) + " min left)");
            actions.add(() -> { SleepTimer.set(this, 0); updateSleepPill(); toast("Sleep timer off"); });
        }
        int[] options = {15, 30, 45, 60, 90, 120};
        for (int m : options) {
            labels.add(m < 60 ? "Off in " + m + " minutes" : m == 60 ? "Off in 1 hour" : m == 90 ? "Off in 1½ hours" : "Off in 2 hours");
            actions.add(() -> { SleepTimer.set(this, m); updateSleepPill(); toast("TV turns off in " + m + " minutes"); });
        }
        showMenu(anchor, labels, actions, null, dp(250), null);
    }

    private static long minutesLeft(long ms) { return (ms + 59_999) / 60_000; }

    private void updateSleepPill() {
        if (sleepPill == null) return;
        long left = SleepTimer.remaining(this);
        if (left > 0) setPillText(sleepPill, "Sleep in " + minutesLeft(left) + " min", minutesLeft(left) + "m");
        else setPillText(sleepPill, "Sleep timer", null);
    }

    private void showForecast(View anchor) {
        SharedPreferences sp = Prefs.sp(this);
        List<String> labels = new ArrayList<>();
        try {
            JSONObject d = new JSONObject(sp.getString("wxDaily", "{}"));
            JSONArray days = d.getJSONArray("time"), codes = d.getJSONArray("weather_code"),
                    max = d.getJSONArray("temperature_2m_max"), min = d.getJSONArray("temperature_2m_min");
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            SimpleDateFormat out = new SimpleDateFormat("EEE", Locale.getDefault());
            for (int i = 0; i < days.length(); i++) {
                int code = codes.getInt(i);
                String day = i == 0 ? "Today" : out.format(in.parse(days.getString(i)));
                labels.add(day + "   " + Weather.glyph(code, false) + "  " + Math.round(max.getDouble(i)) + "° / "
                        + Math.round(min.getDouble(i)) + "°   " + Weather.describe(code));
            }
        } catch (Exception e) {
            labels.add("Forecast not loaded yet");
        }
        List<Runnable> actions = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) actions.add(() -> { });
        String city = sp.getString("wxCity", "");
        showMenu(anchor, labels, actions, null, dp(330), city.isEmpty() ? null : city);
    }

    private void openCustomize() {
        if (launch(new Intent(this, SettingsActivity.class)) && !animOff) {
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        }
    }

    /**
     * A dropdown next to {@code anchor}. Rows run their action on OK; {@code longActions} (optional)
     * run on a long press. {@code note} is a small caption at the bottom.
     */
    private void showMenu(View anchor, List<String> labels, List<Runnable> actions, List<Runnable> longActions,
                          int width, String note) {
        if (popup != null) popup.dismiss();
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(light ? 0xF5F4F4F7 : 0xF02A2A2E);
        bg.setStroke(dp(1), light ? 0x1A000000 : 0x26FFFFFF);
        list.setBackground(frost(bg, dp(16)));
        PopupWindow pw = new PopupWindow(list, width, -2, true);
        List<TextView> rows = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            TextView r = menuRow(labels.get(i));
            Runnable a = actions.get(i);
            r.setOnClickListener(v -> { pw.dismiss(); a.run(); });
            Runnable la = longActions == null ? null : longActions.get(i);
            if (la != null) r.setOnLongClickListener(v -> { pw.dismiss(); la.run(); return true; });
            rows.add(r);
            list.addView(r, new LinearLayout.LayoutParams(-1, dp(36)));
        }
        if (note != null) {
            TextView n = text(10, "sans-serif", light ? 0x80000000 : 0x80FFFFFF);
            n.setText(note);
            n.setPadding(dp(14), dp(6), dp(14), dp(4));
            list.addView(n);
        }
        for (int i = 0; i < rows.size(); i++) {
            TextView r = rows.get(i);
            r.setNextFocusUpId(rows.get(Math.max(0, i - 1)).getId());
            r.setNextFocusDownId(rows.get(Math.min(rows.size() - 1, i + 1)).getId());
            r.setNextFocusLeftId(r.getId());
            r.setNextFocusRightId(r.getId());
        }
        pw.setOutsideTouchable(true);
        pw.setElevation(dp(16));
        pw.setOnDismissListener(() -> {
            popup = null;
            if (anchor.isAttachedToWindow()) anchor.requestFocus();
        });
        popup = pw;
        list.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        // Below the anchor if it fits, else above it (the dock sits at the bottom of the screen).
        int y = loc[1] + anchor.getHeight() + list.getMeasuredHeight() + dp(16) > screenH
                ? loc[1] - list.getMeasuredHeight() - dp(12) : loc[1] + anchor.getHeight() + dp(12);
        int x = Math.max(dp(16), Math.min(loc[0], screenW - width - dp(16)));
        pw.setAnimationStyle(0); // our own animation below
        pw.showAtLocation(anchor, Gravity.TOP | Gravity.START, x, Math.max(dp(8), y));
        rows.get(0).requestFocus();
        if (!animOff) {
            // Grow out of the button (from the top, or the bottom when it opens above), rows cascade in.
            boolean above = y < loc[1];
            list.setPivotX(Math.max(0, Math.min(width, loc[0] - x + anchor.getWidth() / 2f)));
            list.setPivotY(above ? list.getMeasuredHeight() : 0);
            list.setAlpha(0f);
            list.setScaleX(0.94f);
            list.setScaleY(0.86f);
            list.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(dur(200))
                    .setInterpolator(new DecelerateInterpolator(2.2f)).start();
            if (animFull) for (int i = 0; i < rows.size(); i++) {
                TextView r = rows.get(i);
                r.setAlpha(0f);
                r.setTranslationY(above ? dp(5) : -dp(5));
                r.animate().alpha(1f).translationY(0).setStartDelay(40 + Math.min(i, 10) * 22L).setDuration(170).start();
            }
        }
    }

    private TextView menuRow(String label) {
        TextView r = text(13, "sans-serif", menuText());
        r.setText(label);
        r.setId(View.generateViewId());
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(14), 0, dp(14), 0);
        r.setSingleLine(true);
        r.setEllipsize(TextUtils.TruncateAt.END);
        r.setFocusable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(Color.TRANSPARENT);
        r.setBackground(bg);
        r.setOnFocusChangeListener((v, has) -> {
            int mt = paintFocus(bg, has, Color.TRANSPARENT, glowColor);
            r.setTextColor(has ? mt : menuText());
        });
        return r;
    }

    // ---------------------------------------------------------------- PIN lock

    private boolean isLocked(String pkg) {
        return pkg != null && !Prefs.str(this, "pin", "").isEmpty() && Prefs.sp(this).getStringSet("locked", Collections.emptySet()).contains(pkg);
    }

    private void toggleLock(App app, boolean lock) {
        Runnable apply = () -> {
            Set<String> s = new HashSet<>(Prefs.sp(this).getStringSet("locked", Collections.emptySet()));
            if (lock) s.add(app.pkg); else s.remove(app.pkg);
            Prefs.sp(this).edit().putStringSet("locked", s).apply();
            Prefs.bump(this);
            applyAppChanges(app.pkg);
            toast(lock ? app.label + " now needs your PIN" : app.label + " unlocked");
        };
        if (Prefs.str(this, "pin", "").isEmpty()) {
            askNewPin(apply);
        } else {
            askPin(lock ? "Enter PIN to lock " + app.label : "Enter PIN to unlock " + app.label, apply);
        }
    }

    private void askNewPin(Runnable then) {
        pinDialog("Choose a 4-digit PIN", p -> {
            if (p.length() < 4) { toast("Use at least 4 digits"); return; }
            Prefs.sp(this).edit().putString("pin", p).apply();
            toast("PIN set");
            then.run();
        });
    }

    private void askPin(String titleText, Runnable onOk) {
        pinDialog(titleText, p -> {
            if (p.equals(Prefs.str(this, "pin", ""))) onOk.run();
            else toast("Wrong PIN");
        });
    }

    interface PinDone { void accept(String pin); }

    private void pinDialog(String titleText, PinDone done) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setGravity(Gravity.CENTER);
        e.setLetterSpacing(0.5f);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(e);
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(titleText)
                .setView(wrap)
                .setPositiveButton("OK", (dlg, w) -> done.accept(e.getText().toString()))
                .setNegativeButton("Cancel", null)
                .create();
        e.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { d.dismiss(); done.accept(e.getText().toString()); return true; }
            return false;
        });
        d.show();
        e.requestFocus();
    }

    // ---------------------------------------------------------------- screensaver

    /**
     * Start the system screensaver now (whatever is picked in Android settings).
     * Apps can't call DreamManager directly, so ask TV Settings' "go to screensaver" voice action,
     * which does it with system rights. SystemUI's Somnambulator is the fallback; on some
     * TVs it does nothing.
     */
    private void startScreensaver() {
        Intent tv = new Intent("com.google.android.pano.action.SLEEP").setPackage("com.android.tv.settings");
        Intent sys = new Intent(Intent.ACTION_MAIN)
                .addCategory("android.intent.category.DESK_DOCK")
                .setComponent(new ComponentName("com.android.systemui", "com.android.systemui.Somnambulator"));
        boolean started = getPackageManager().resolveActivity(tv, 0) != null ? launch(tv) : launch(sys);
        if (!started) toast("Couldn't start the screensaver on this TV");
    }

    /** "Start screensaver after N minutes on the home screen" (never while another app is open). */
    private void resetIdle() {
        handler.removeCallbacks(idleSaver);
        int min = Prefs.integer(this, "idleSaver", 0);
        if (min > 0 && tickRegistered) handler.postDelayed(idleSaver, min * 60_000L);
        handler.removeCallbacks(idleShowcase);
        int show = Prefs.integer(this, "showcase", Prefs.SHOWCASE);
        if (show > 0 && tickRegistered && !showcase) handler.postDelayed(idleShowcase, show * 60_000L);
    }

    /** Fade everything but the wallpaper (and a centred clock) out, or back in. The selection stays where it was. */
    private void showcase(boolean on) {
        if (showcase == on) return;
        showcase = on;
        wake = on ? () -> handler.post(() -> showcase(false)) : null;
        overlay.animate().cancel();
        overlay.animate().alpha(on ? 0f : 1f).setDuration(animOff ? 0 : on ? 1800 : 350).withLayer()
                .setUpdateListener(face == null ? null : a -> fadeFace()).start();
        resetIdle();
    }

    // ---------------------------------------------------------------- now playing

    private View buildNowCard() {
        nowCard = new LinearLayout(this);
        nowCard.setId(View.generateViewId());
        nowCard.setOrientation(LinearLayout.HORIZONTAL);
        nowCard.setGravity(Gravity.CENTER_VERTICAL);
        nowCard.setFocusable(true);
        nowCard.setClickable(true);
        nowCard.setPadding(dp(14), dp(12), dp(18), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(light ? 0xC7FFFFFF : 0x73000000);
        bg.setStroke(dp(1), light ? 0x66FFFFFF : 0x33FFFFFF);
        nowCard.setBackground(frost(bg, dp(18)));
        nowIcon = new ImageView(this);
        nowIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        nowCard.addView(nowIcon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        nowState = text(9, "sans-serif-medium", light ? 0x99000000 : 0x99FFFFFF);
        nowState.setLetterSpacing(0.22f);
        nowTitle = text(14, "sans-serif", light ? 0xFF111111 : Color.WHITE);
        nowSub = text(11, "sans-serif-light", light ? 0xB3000000 : 0xB3FFFFFF);
        for (TextView t : new TextView[]{nowState, nowTitle, nowSub}) {
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t);
        }
        LinearLayout.LayoutParams cp = llp(0, -2, dp(14), 0, 0, 0);
        cp.weight = 1f;
        nowCard.addView(col, cp);
        nowCard.setOnFocusChangeListener((v, has) -> {
            int nt = paintFocus(bg, has, light ? 0xC7FFFFFF : 0x73000000, glowColor);
            int f = has ? nt : (light ? 0xFF111111 : Color.WHITE);
            nowTitle.setTextColor(f);
            nowSub.setTextColor((f & 0x00FFFFFF) | 0xB3000000);
            nowState.setTextColor((f & 0x00FFFFFF) | 0x99000000);
            v.animate().scaleX(has ? 1.04f : 1f).scaleY(has ? 1.04f : 1f).setDuration(dur(200)).start();
            if (has) { lastFocusedId = v.getId(); scroll.smoothScrollTo(0, 0); hideRows(); }
        });
        nowCard.setOnClickListener(v -> resumeNow());
        nowCard.setVisibility(View.GONE);
        return nowCard;
    }

    private ComponentName listenerCn() { return new ComponentName(this, MediaListener.class); }

    private boolean nowAllowed() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        return nm != null && nm.isNotificationListenerAccessGranted(listenerCn());
    }

    private void attachMedia() {
        if (!nowAllowed()) { setNow(null); return; }
        try {
            msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            msm.addOnActiveSessionsChangedListener(sessionsCb, listenerCn(), handler);
        } catch (RuntimeException e) {
            msm = null;
        }
        refreshSessions();
    }

    private void detachMedia() {
        if (msm != null) {
            try { msm.removeOnActiveSessionsChangedListener(sessionsCb); } catch (RuntimeException ignored) { }
        }
        msm = null;
        if (nowCtl != null) { nowCtl.unregisterCallback(nowCb); nowCtl = null; }
    }

    private void refreshSessions() {
        MediaController best = null;
        if (msm != null) try {
            for (MediaController c : msm.getActiveSessions(listenerCn())) {
                if (c.getMetadata() == null || getPackageName().equals(c.getPackageName())) continue;
                PlaybackState s = c.getPlaybackState();
                int st = s == null ? PlaybackState.STATE_NONE : s.getState();
                if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) { best = c; break; }
                if (best == null && st == PlaybackState.STATE_PAUSED) best = c;
            }
        } catch (RuntimeException ignored) { }
        setNow(best);
    }

    private void setNow(MediaController c) {
        if (nowCtl != null) nowCtl.unregisterCallback(nowCb);
        nowCtl = c;
        if (c != null) c.registerCallback(nowCb, handler);
        renderNow();
    }

    private void renderNow() {
        if (nowCard == null) return;
        MediaController c = nowCtl;
        MediaMetadata m = c == null ? null : c.getMetadata();
        String t = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if (m != null && TextUtils.isEmpty(t)) t = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        boolean show = c != null && !TextUtils.isEmpty(t) && Prefs.bool(this, "nowPlaying", true);
        if (c != null && !TextUtils.isEmpty(t)) recordWatched(c.getPackageName(), t);
        if (show) {
            PackageManager pm = getPackageManager();
            String appLabel = c.getPackageName();
            try {
                appLabel = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(c.getPackageName(), 0)));
                nowIcon.setImageDrawable(pm.getApplicationIcon(c.getPackageName()));
            } catch (PackageManager.NameNotFoundException ignored) { }
            PlaybackState s = c.getPlaybackState();
            boolean playing = s != null && s.getState() == PlaybackState.STATE_PLAYING;
            String sub = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            if (TextUtils.isEmpty(sub)) sub = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(sub)) sub = m.getString(MediaMetadata.METADATA_KEY_ALBUM);
            nowState.setText((playing ? "NOW PLAYING · " : "PAUSED · PRESS OK TO RESUME · ") + appLabel.toUpperCase(Locale.getDefault()));
            nowTitle.setText(t);
            nowSub.setText(TextUtils.isEmpty(sub) ? appLabel : sub);
        }
        boolean was = nowCard.getVisibility() == View.VISIBLE;
        nowCard.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && !was && !animOff) {
            // Slide in from the right.
            nowCard.setAlpha(0f);
            nowCard.setTranslationX(dp(40));
            nowCard.animate().alpha(1f).translationX(0).setDuration(dur(420))
                    .setInterpolator(new DecelerateInterpolator(2f)).start();
        }
        if (was != show) {
            if (!show && nowCard.hasFocus() && !dockCards.isEmpty()) dockCards.get(0).requestFocus();
            wireFocus();
        }
    }

    /** Remember the last title per app for the Recent row (newest first, 8 apps max). */
    private void recordWatched(String pkg, String titleText) {
        try {
            JSONArray old = new JSONArray(Prefs.sp(this).getString("watched", "[]"));
            if (old.length() > 0 && pkg.equals(old.getJSONObject(0).optString("p"))
                    && titleText.equals(old.getJSONObject(0).optString("t"))) return;
            JSONArray out = new JSONArray();
            out.put(new JSONObject().put("p", pkg).put("t", titleText).put("ts", System.currentTimeMillis()));
            for (int i = 0; i < old.length() && out.length() < 8; i++) {
                JSONObject o = old.getJSONObject(i);
                if (!pkg.equals(o.optString("p"))) out.put(o);
            }
            Prefs.sp(this).edit().putString("watched", out.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void resumeNow() {
        MediaController c = nowCtl;
        if (c == null) return;
        PlaybackState s = c.getPlaybackState();
        if (s != null && s.getState() == PlaybackState.STATE_PAUSED) {
            try { c.getTransportControls().play(); } catch (RuntimeException ignored) { }
        }
        PendingIntent pi = c.getSessionActivity();
        try {
            if (pi != null) {
                android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
                if (android.os.Build.VERSION.SDK_INT >= 34) // let the player's own screen open
                    o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                pi.send(this, 0, null, null, null, null, o.toBundle());
                return;
            }
        } catch (PendingIntent.CanceledException ignored) { }
        openPackage(c.getPackageName());
    }

    // ---------------------------------------------------------------- weather

    private void updateWeather(boolean allowFetch) {
        if (weather == null) return;
        SharedPreferences sp = Prefs.sp(this);
        if (!sp.getBoolean("wxOn", false) || !sp.contains("wxLat")) {
            if (weather.getVisibility() != View.GONE) { weather.setVisibility(View.GONE); wireFocus(); }
            return;
        }
        boolean f = "f".equals(sp.getString("wxUnit", "c"));
        String unitKey = f ? "f" : "c";
        boolean fresh = unitKey.equals(sp.getString("wxTempUnit", ""))
                && System.currentTimeMillis() - sp.getLong("wxTime", 0) < 30 * 60 * 1000L
                && sp.contains("wxDaily");
        if (sp.contains("wxTemp") && unitKey.equals(sp.getString("wxTempUnit", ""))) {
            int code = sp.getInt("wxCode", 0);
            int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            String city = sp.getString("wxCity", "");
            int comma = city.indexOf(',');
            if (comma > 0) city = city.substring(0, comma);
            String desc = Weather.describe(code);
            updateFx();
            weather.setText(Weather.glyph(code, h < 6 || h >= 19) + "  " + Math.round(sp.getFloat("wxTemp", 0)) + "°"
                    + (desc.isEmpty() ? "" : "  " + desc) + (city.isEmpty() ? "" : "  ·  " + city));
            if (weather.getVisibility() != View.VISIBLE) {
                weather.setVisibility(View.VISIBLE);
                wireFocus();
                if (!animOff) {
                    weather.setAlpha(0f);
                    weather.setTranslationY(-dp(6));
                    weather.animate().alpha(1f).translationY(0).setDuration(dur(500)).setStartDelay(dur(250))
                            .setInterpolator(new DecelerateInterpolator(2f)).start();
                }
            }
        }
        if (!allowFetch || fresh || wxFetching) return;
        wxFetching = true;
        double lat = sp.getFloat("wxLat", 0), lon = sp.getFloat("wxLon", 0);
        new Thread(() -> {
            try {
                JSONObject r = Weather.fetch(lat, lon, f);
                JSONObject cur = r.getJSONObject("current");
                sp.edit().putFloat("wxTemp", (float) cur.getDouble("temperature_2m"))
                        .putInt("wxCode", cur.getInt("weather_code"))
                        .putString("wxDaily", r.getJSONObject("daily").toString())
                        .putLong("wxTime", System.currentTimeMillis()).putString("wxTempUnit", unitKey).apply();
            } catch (Exception ignored) {
                // Offline or blocked: keep the last reading and try again in about 5 minutes.
                sp.edit().putLong("wxTime", System.currentTimeMillis() - 25 * 60 * 1000L).apply();
            }
            runOnUiThread(() -> { wxFetching = false; if (!isDestroyed()) updateWeather(false); });
        }).start();
    }

    // ---------------------------------------------------------------- status

    private void updateClock() {
        Calendar now = Calendar.getInstance();
        int h = now.get(Calendar.HOUR_OF_DAY);
        String hello = h < 5 ? "GOOD NIGHT" : h < 12 ? "GOOD MORNING" : h < 17 ? "GOOD AFTERNOON" : "GOOD EVENING";
        String name = Prefs.str(this, "name", "").trim();
        setIfChanged(greeting, name.isEmpty() ? hello : hello + ", " + name.toUpperCase(Locale.getDefault()));
        String fmt = Prefs.str(this, "clock", "system");
        boolean is24 = "24".equals(fmt) || ("system".equals(fmt) && android.text.format.DateFormat.is24HourFormat(this));
        String pattern = (is24 ? "H:mm" : "h:mm") + (clockSeconds ? ":ss" : "");
        String time = new SimpleDateFormat(pattern, Locale.getDefault()).format(now.getTime());
        setIfChanged(clock, time);
        if (flipClock != null) {
            String digits = new SimpleDateFormat((is24 ? "HH" : "hh") + "mm" + (clockSeconds ? "ss" : ""), Locale.getDefault())
                    .format(now.getTime());
            flipClock.setTime(digits, is24 ? "" : (h < 12 ? "AM" : "PM"));
        }
        if (analogClock != null) { analogClock.setSeconds(clockSeconds, accent); analogClock.invalidate(); }
        // A soft "tick" when the minute changes (not every second, that would be busy).
        if (animFull && !clockSeconds && lastClockText != null && !lastClockText.equals(time)) {
            clock.setAlpha(0.3f);
            clock.setTranslationY(dp(4));
            clock.animate().alpha(1f).translationY(0).setDuration(600).setInterpolator(new DecelerateInterpolator(2f)).start();
        }
        lastClockText = time;
        setIfChanged(ampm, is24 ? "" : (h < 12 ? "AM" : "PM"));
        setIfChanged(date, new SimpleDateFormat("EEEE  d MMMM", Locale.getDefault()).format(now.getTime()).toUpperCase(Locale.getDefault()));
        if (face != null) face.set(new SimpleDateFormat(is24 ? "H:mm" : "h:mm", Locale.getDefault()).format(now.getTime()),
                "minimal".equals(clockStyle) ? "" : new SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(now.getTime()));
    }

    /** setText only when the text changes: an unchanged setText still re-lays out the header. */
    private static void setIfChanged(TextView t, CharSequence s) {
        if (!TextUtils.equals(t.getText(), s)) t.setText(s);
    }

    private QrView qrCode;

    /** The code holds the TV's address, which can change with the network. */
    private void updateQr() {
        if (qrCode == null) return;
        String url = PhoneRemote.url(this);
        qrCode.setText(url);
        boolean was = qrCode.getVisibility() == View.VISIBLE;
        qrCode.setVisibility(url.isEmpty() ? View.GONE : View.VISIBLE);
        if (was == url.isEmpty()) wireFocus();
    }

    private int focusRingColor() { return Prefs.gradientFocus(this) ? 0xFF7F9CFF : Prefs.accent(this); }

    /** The code large enough to scan from the sofa; OK or Back closes it. */
    private void showBigQr() {
        String url = PhoneRemote.url(this);
        if (url.isEmpty()) { toast("The TV isn't connected to a network"); return; }
        if (popup != null) popup.dismiss();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xD9000000);
        QrView big = new QrView(this);
        big.setText(url);
        big.setClear(Color.WHITE); // straight on the dark backdrop
        box.addView(big, llp(dp(350), dp(350), 0, 0, 0, 0));
        TextView t = text(20, "sans-serif-light", Color.WHITE);
        t.setText("Scan with your phone's camera to use it as a remote");
        box.addView(t, llp(-2, -2, 0, dp(22), 0, 0));
        TextView n = text(13, "sans-serif", 0x99FFFFFF);
        n.setText("The phone has to be on the same Wi-Fi. Press Back to close.");
        box.addView(n, llp(-2, -2, 0, dp(6), 0, 0));
        PopupWindow pw = new PopupWindow(box, -1, -1, true);
        box.setFocusable(true);
        box.setOnClickListener(v -> pw.dismiss());
        if (qrCode != null) qrCode.setAlpha(0f); // two codes in view would confuse the camera
        pw.setOnDismissListener(() -> {
            if (popup == pw) popup = null;
            if (qrCode != null) qrCode.setAlpha(1f);
            resetIdle();
        });
        popup = pw;
        pw.showAtLocation(getWindow().getDecorView(), Gravity.CENTER, 0, 0);
        box.requestFocus();
        if (qrCode == null || dur(300) <= 0) return;
        // Grow out of the button.
        View from = qrCode;
        big.setAlpha(0f);
        t.setAlpha(0f);
        n.setAlpha(0f);
        big.post(() -> {
            int[] a = new int[2], b = new int[2];
            from.getLocationOnScreen(a);
            big.getLocationOnScreen(b);
            float s = from.getWidth() / (float) Math.max(1, big.getWidth());
            big.setTranslationX(a[0] + from.getWidth() / 2f - b[0] - big.getWidth() / 2f);
            big.setTranslationY(a[1] + from.getHeight() / 2f - b[1] - big.getHeight() / 2f);
            big.setScaleX(s);
            big.setScaleY(s);
            big.setAlpha(1f);
            big.animate().translationX(0).translationY(0).scaleX(1f).scaleY(1f)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).setDuration(dur(300)).start();
            t.animate().alpha(1f).setStartDelay(dur(180)).setDuration(dur(200)).start();
            n.animate().alpha(1f).setStartDelay(dur(180)).setDuration(dur(200)).start();
        });
    }

    private void updateWifi() {
        updateQr();
        String name = "Wi-Fi";
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                String s = wm.getConnectionInfo().getSSID();
                if (s != null && !s.contains("unknown ssid")) name = s.replace("\"", "");
            }
        } catch (SecurityException ignored) { }
        // Without location permission the network id is redacted (-1), so ask ConnectivityManager
        // whether there's actually a connection instead.
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities nc = cm == null ? null
                    : cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc == null) name = "Offline";
            else if (!nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    && "Wi-Fi".equals(name)) name = "Online";
        } catch (SecurityException ignored) { }
        boolean off = "Offline".equals(name);
        if (!Boolean.valueOf(off).equals(wifiPill.getTag())) {
            wifiPill.setTag(off);
            setPillIcon(wifiPill, off ? R.drawable.ic_pill_wifi_off : R.drawable.ic_pill_wifi);
        }
        setPillText(wifiPill, name, off ? "Offline" : null);
    }

    // ---------------------------------------------------------------- glow

    private void setGlow(int color) {
        glowColor = color;
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        // The glow sits behind the apps: centre-bottom for the dock, lower-left for Hero and List.
        g.setGradientCenter("list".equals(layout) ? 0.2f : "hero".equals(layout) && !Prefs.bool(this, "dockMid", true) ? 0.3f : 0.5f, "list".equals(layout) ? 0.68f : 0.82f);
        g.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 0.62f);
        g.setColors(new int[]{withAlpha(color, 0.5f), withAlpha(color, 0.14f), Color.TRANSPARENT});
        glow.setBackground(g);
    }

    private void animateGlow(int to) {
        if (glowAnim != null) glowAnim.cancel();
        glowAnim = ValueAnimator.ofObject(new ArgbEvaluator(), glowColor, to);
        glowAnim.setDuration(450);
        glowAnim.addUpdateListener(a -> setGlow((int) a.getAnimatedValue()));
        glowAnim.start();
    }

    private void fadeGlow(float alpha) {
        glow.animate().alpha(alpha).setDuration(300).start();
        // The rows below sit over the photo's busiest middle part, so dim it while browsing apps.
        gridShade.animate().alpha(alpha < 1f ? 1f : 0f).setDuration(300).start();
    }

    // ---------------------------------------------------------------- wallpaper

    private ImageView wallpaperLayer() {
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        return v;
    }

    private void loadWallpaperList() {
        wallpapers.clear();
        // Only photos with the depth effect; until there is one, the usual pictures.
        if (depthOnly) wallpapers.addAll(Depth.saved(this, feed));
        wallSource = wallpapers.isEmpty() ? feed : Depth.SAVED;
        if (wallpapers.isEmpty()) wallpapers.addAll(wallpaperList(this, wallSource));
        // Nothing downloaded yet: built-in photos until the first one arrives.
        whFallback = downloaded(wallSource) && (wallpapers.isEmpty() || wallpapers.get(0).startsWith("asset:"));
    }

    private static boolean downloaded(String source) {
        return OnlinePhotos.SOURCE.equals(source) || "art".equals(source);
    }

    /** The pictures of a source, in the order they are shown; the built-in photos if it has none. */
    static List<String> wallpaperList(Context c, String source) {
        List<String> out = new ArrayList<>();
        if (downloaded(source)) {
            for (java.io.File f : "art".equals(source) ? ArtWallpaper.cached(c)
                    : OnlinePhotos.cached(c))
                out.add("file:" + f.getAbsolutePath());
        }
        boolean photos = "mine".equals(source) || "both".equals(source);
        if (out.isEmpty() && !"mine".equals(source)) addBuiltIn(c, out);
        if (photos && canReadPhotos(c)) {
            out.addAll(myPhotos(c));
        }
        if (out.isEmpty()) addBuiltIn(c, out);
        return out;
    }

    private static void addBuiltIn(Context c, List<String> out) {
        try {
            String[] a = c.getAssets().list("wallpapers");
            if (a != null) for (String s : a) out.add("asset:" + s);
        } catch (java.io.IOException ignored) { }
    }

    /** The permission for "My photos"; Android 13 gave pictures their own. */
    static final String PHOTOS = android.os.Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES : Manifest.permission.READ_EXTERNAL_STORAGE;

    static boolean canReadPhotos(Context c) { return c.checkSelfPermission(PHOTOS) == PackageManager.PERMISSION_GRANTED; }

    static List<String> myPhotos(Context c) {
        List<String> out = new ArrayList<>();
        for (String vol : MediaStore.getExternalVolumeNames(c)) {
            Uri base = MediaStore.Images.Media.getContentUri(vol);
            boolean primary = MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(vol);
            String sel = primary ? "(" + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE 'Pictures/%' OR "
                    + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE 'Download/%' OR "
                    + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE 'DCIM/%')" : null;
            try (Cursor cur = c.getContentResolver().query(base, new String[]{MediaStore.MediaColumns._ID}, sel, null,
                    MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                if (cur == null) continue;
                while (cur.moveToNext() && out.size() < 300) {
                    out.add("uri:" + Uri.withAppendedPath(base, String.valueOf(cur.getLong(0))));
                }
            } catch (RuntimeException ignored) { }
        }
        return out;
    }

    /** Rotation interval for the current wallpaper setting; 0 means don't rotate. */
    private long wallIntervalMs() {
        switch (wallMode) {
            case "rotate5": return 5 * 60 * 1000L;
            case "rotate30": return 30 * 60 * 1000L;
            case "fixed": case "dark": return 0;
            default: return WALLPAPER_INTERVAL_MS;
        }
    }

    /** On resume: show the saved photo, rotate if it's been up long enough, or stay dark. */
    private void startWallpaper() {
        handler.removeCallbacks(rotateWallpaper);
        syncOnline();
        if ("dark".equals(wallMode) || wallpapers.isEmpty()) {
            wallFront.setImageDrawable(null);
            wallBack.setImageDrawable(null);
            Frost.blurred = null;
            return;
        }
        long interval = wallIntervalMs();
        if (wallIndex < 0) {
            wallIndex = artOrder() ? wallpapers.size() - 1 // the painting shown most recently
                    : Math.floorMod(Prefs.integer(this, "wallIndex", 0), wallpapers.size());
            loadWallpaper();
        } else if (interval > 0 && SystemClock.elapsedRealtime() - wallChangedAt >= interval) {
            nextWallpaper();
            return;
        }
        if (interval > 0) scheduleWallpaper(interval - (SystemClock.elapsedRealtime() - wallChangedAt));
    }

    /**
     * The "Next wallpaper" button: show the next picture from whichever source is in use (built-in,
     * My photos, online or Classical art) and restart the rotation timer from now.
     */
    private void skipWallpaper() {
        if ("dark".equals(wallMode)) { toast("The wallpaper is set to a plain dark background (Customize › Wallpaper)"); return; }
        if (wallpapers.isEmpty()) { toast("No pictures yet. They're still downloading"); return; }
        if (wallpapers.size() == 1) { toast("There's only one picture right now"); return; }
        nextWallpaper();
    }

    private void nextWallpaper() {
        handler.removeCallbacks(rotateWallpaper);
        if (wallpapers.isEmpty() || "dark".equals(wallMode)) return;
        if (artOrder()) {
            // Classical art: the list is ordered never-shown first, so take the first one that isn't on screen.
            loadWallpaperList();
            wallIndex = 0;
            if (wallpapers.size() > 1 && wallpapers.get(0).equals(shownSrc)) wallIndex = 1;
        } else {
            if (OnlinePhotos.SOURCE.equals(wallSource) || Depth.SAVED.equals(wallSource)) { // the set may have been replaced since
                loadWallpaperList();
                if (wallpapers.isEmpty()) return;
                wallIndex = wallpapers.indexOf(shownSrc);
            }
            wallIndex = (Math.max(wallIndex, -1) + 1) % wallpapers.size();
        }
        if (depthPick) wallIndex = nextWithDepth(wallIndex);
        // Saved without bumping rev: a photo change isn't a settings change.
        Prefs.sp(this).edit().putInt("wallIndex", wallIndex).apply();
        loadWallpaper();
        syncOnline();
        long interval = wallIntervalMs();
        if (interval > 0) scheduleWallpaper(interval);
    }

    /** Decode the current photo off the main thread (downscaled to the screen), then crossfade it in. */
    private void loadWallpaper() {
        wallChangedAt = SystemClock.elapsedRealtime();
        String src = wallpapers.get(wallIndex);
        String captionFor = src;
        boolean artSrc = "art".equals(wallSource);
        int targetW = getResources().getDisplayMetrics().widthPixels;
        new Thread(() -> {
            Bitmap result = decode(this, src, targetW);
            try { if (result != null) { Frost.update(result); Frost.shown = src; } } catch (RuntimeException ignored) { }
            Depth.Look look = depthOn ? Depth.load(this, src) : null;
            Depth.shown = look;
            if (result != null && artSrc && src.startsWith("file:")) ArtWallpaper.markShown(getApplicationContext(), new java.io.File(src.substring(5)));
            runOnUiThread(() -> {
                if (result != null) shownSrc = captionFor;
                showWallpaper(result, look);
                updateArtCaption();
            });
        }).start();
    }

    /** Title and year of the painting on screen, only for Classical art wallpapers. */
    private void updateArtCaption() {
        if (artCaption == null) return;
        String text = "";
        if ("art".equals(wallSource) && !"dark".equals(wallMode) && shownSrc != null && shownSrc.startsWith("file:")) {
            java.io.File f = new java.io.File(shownSrc.substring(5));
            text = ArtWallpaper.caption(this, f);
        }
        if (Depth.SAVED.equals(wallSource) && shownSrc != null) text = Depth.caption(this, shownSrc);
        boolean show = !text.isEmpty();
        if (show && text.contentEquals(artCaption.getText()) && artCaption.getVisibility() == View.VISIBLE) return;
        artCaption.setText(text);
        artCaption.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && !animOff) {
            artCaption.setAlpha(0f);
            artCaption.animate().alpha(1f).setDuration(dur(900)).setStartDelay(dur(400)).start();
        }
    }

    /** Online photos and art: fetch/refresh in the background; when new photos land, add them to the rotation. */
    private void syncOnline() {
        boolean art = "art".equals(feed);
        if ((!OnlinePhotos.SOURCE.equals(feed) && !art) || "dark".equals(wallMode)) return;
        new Thread(() -> {
            Context ac = getApplicationContext();
            boolean added = art ? ArtWallpaper.sync(ac) : OnlinePhotos.sync(ac);
            if (!added) {
                if (art) runOnUiThread(() -> { if (!isDestroyed()) updateArtCaption(); }); // list may have been refetched
                return;
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                boolean wasFallback = whFallback;
                loadWallpaperList();
                if (wallpapers.isEmpty()) return;
                if (wasFallback && !whFallback) { wallIndex = 0; loadWallpaper(); } // first downloaded photo: show it now
                else {
                    int at = shownSrc == null ? -1 : wallpapers.indexOf(shownSrc); // the list may have been reordered
                    wallIndex = at >= 0 ? at : Math.floorMod(wallIndex, wallpapers.size());
                    if (at < 0 && OnlinePhotos.SOURCE.equals(wallSource)) { wallIndex = 0; loadWallpaper(); } // another kind was picked
                }
                updateArtCaption(); // titles/years may have just arrived
                if (depthOnly && depthAsked == null) { handler.removeCallbacks(depthNext); handler.postDelayed(depthNext, 5000); }
                syncOnline(); // keep downloading a few at a time until the cache is full
            });
        }).start();
    }

    private boolean whFallback;
    private String recentSig;
    private final List<GradientRing> recentRings = new ArrayList<>();

    /**
     * Hold OK on "Next wallpaper": for a painting, never show it again; for a photo saved for the
     * depth effect, remove it.
     */
    private void paintingOptions(View anchor) {
        java.io.File f = shownSrc != null && shownSrc.startsWith("file:") ? new java.io.File(shownSrc.substring(5)) : null;
        if (Depth.SAVED.equals(wallSource) && shownSrc != null) {
            String gone = shownSrc;
            List<String> what = new ArrayList<>();
            List<Runnable> run = new ArrayList<>();
            what.add("Remove from the depth effect photos");
            run.add(() -> {
                Depth.drop(this, gone);
                toast("Removed. It won't be saved again");
                nextWallpaper();
            });
            what.add("Next wallpaper");
            run.add(this::skipWallpaper);
            showMenu(anchor, what, run, null, dp(280), null);
            return;
        }
        if (!"art".equals(wallSource) || f == null || whFallback) {
            toast("There are options here for classical art, and for photos saved for the depth effect");
            return;
        }
        org.json.JSONObject item = ArtWallpaper.entry(this, f);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Don't show this painting again");
        actions.add(() -> {
            String copy = "file:" + new java.io.File(getFilesDir(), "depth/" + f.getParentFile().getName() + "_" + f.getName()).getPath();
            Depth.drop(this, copy); // also the copy saved for the depth effect
            ArtWallpaper.hide(this, f);
            toast("Hidden. It won't come back");
            loadWallpaperList();
            if (!wallpapers.isEmpty()) nextWallpaper();
            syncOnline();
        });
        labels.add("Next wallpaper");
        actions.add(this::skipWallpaper);
        String title = item == null ? "" : item.optString("title");
        showMenu(anchor, labels, actions, null, dp(280), title.isEmpty() ? null : title);
    }

    /** Classical art photos are picked by shown-history rather than by position. */
    private boolean artOrder() { return "art".equals(wallSource) && !whFallback; }

    private static java.io.InputStream open(Context c, String src) throws java.io.IOException {
        if (src.startsWith("asset:")) return c.getAssets().open("wallpapers/" + src.substring(6));
        if (src.startsWith("file:")) return new java.io.FileInputStream(src.substring(5));
        java.io.InputStream in = c.getContentResolver().openInputStream(Uri.parse(src.substring(4)));
        if (in == null) throw new java.io.IOException("no stream");
        return in;
    }

    /** A picture scaled down to about {@code targetW} wide, or null. Blocking. */
    static Bitmap decode(Context c, String src, int targetW) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (java.io.InputStream in = open(c, src)) { BitmapFactory.decodeStream(in, null, o); }
            int sample = 1;
            while (o.outWidth / (sample * 2) >= targetW) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            try (java.io.InputStream in = open(c, src)) { return BitmapFactory.decodeStream(in, null, o2); }
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- centred clock with depth

    /** The centred clock fades as you scroll down to the rows; when Home is left idle it is all that stays. */
    private void fadeFace() {
        if (face == null) return;
        shade.setAlpha(overlay.getAlpha());
        face.setAlpha(1f - overlay.getAlpha() * Math.min(1f, scroll.getScrollY() / (float) dp(140)));
    }

    private void movePhoto() { face.photoAt(wallFront.getTranslationX(), wallFront.getTranslationY(), wallFront.getScaleX()); }

    /** Stand the subject of the photo in front of the clock, or just centre the clock (null). */
    private void setLook(Depth.Look l, boolean smooth) {
        if (face == null) return;
        cutLive = l != null;
        movePhoto();
        face.show(l, smooth && !animOff ? 900 : 0);
    }

    /**
     * Have the next picture that needs it analysed, a while apart and never during playback: first
     * the one on screen, then the ones coming up.
     */
    private void findDepth() {
        handler.removeCallbacks(depthNext);
        if (!depthOn || !tickRegistered || wallpapers.isEmpty() || shownSrc == null || "dark".equals(wallMode)) return;
        if (nowCtl != null && nowCtl.getPlaybackState() != null && nowCtl.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) return;
        if (depthAsked != null && SystemClock.elapsedRealtime() - depthAskedAt < 90_000) return;
        List<String> next = new ArrayList<>();
        next.add(shownSrc);
        int at = artOrder() ? -1 : wallIndex, n = wallpapers.size();
        boolean saved = Depth.SAVED.equals(wallSource);
        if (!saved) for (int i = 1; i <= Math.min(n, depthPick ? 40 : 2); i++) next.add(wallpapers.get((at + i) % n));
        int enough = depthPick ? 999 : 1; // every one of them may be worth saving
        BG.execute(() -> {
            if (depthOnly) { next.addAll(wallpaperList(this, feed)); next.addAll(wallpaperList(this, "builtin")); }
            boolean kept = false;
            for (String s : next) kept |= keepPhoto(s);
            if (kept) runOnUiThread(this::savedChanged);
            String src = null;
            int good = 0;
            for (int i = 0; i < next.size() && src == null && good < enough; i++) {
                if (!Depth.known(this, next.get(i))) src = next.get(i);
                else if (i > 0 && !next.get(i).equals(next.get(0)) && (!depthPick || Depth.usable(this, next.get(i)))) good++;
            }
            String on = next.get(0);
            android.util.Log.i("depthlauncher", "depth: on screen " + on.substring(on.lastIndexOf('/') + 1) + (!Depth.known(this, on) ? " (not analysed)" : Depth.suits(this, on) ? " (suits)" : " (no effect)")
                    + (src == null ? "" : ", analysing " + src.substring(src.lastIndexOf('/') + 1)));
            if (src == null) return;
            String ask = src;
            runOnUiThread(() -> {
                if (!tickRegistered) return;
                depthAsked = ask;
                depthAskedAt = SystemClock.elapsedRealtime();
                handler.postDelayed(depthNext, 91_000); // should no answer ever come
                if (face != null && !animOff && ask.equals(shownSrc)) face.shimmer.start();
                DepthService.ask(this, ask, new android.os.ResultReceiver(handler) {
                    @Override protected void onReceiveResult(int code, Bundle b) { depthFound(ask); }
                });
            });
        });
    }

    /** Save a downloaded photo if the effect suits it. Not for the main thread. */
    private boolean keepPhoto(String src) {
        if (!src.startsWith("file:") || !Depth.suits(this, src)) return false;
        java.io.File f = new java.io.File(src.substring(5));
        return Depth.keep(this, src, "art".equals(feed) ? ArtWallpaper.caption(this, f) : "");
    }

    /** Another photo suits the effect: with "only those" it joins the rotation, the first one straight away. */
    private void savedChanged() {
        if (isDestroyed() || !depthOnly) return;
        boolean first = !Depth.SAVED.equals(wallSource);
        loadWallpaperList();
        wallIndex = Math.max(0, wallpapers.indexOf(shownSrc));
        if (first && Depth.SAVED.equals(wallSource) && !wallpapers.contains(shownSrc) && !"dark".equals(wallMode)) loadWallpaper();
    }

    private void depthFound(String src) {
        depthAsked = null;
        if (isDestroyed()) return;
        if (face != null) handler.postDelayed(() -> { if (face != null && depthAsked == null) face.shimmer.stop(700); }, 150); // as the subject comes forward
        // Looking through the museums is endless, so take it slowly.
        boolean art = depthOnly && "art".equals(feed) && src.startsWith("file:");
        if (tickRegistered) handler.postDelayed(depthNext, !src.equals(shownSrc) && !depthOnly ? 1000 : art ? 180_000 : 15_000); // the one on screen may be waiting
        BG.execute(() -> {
            boolean kept = keepPhoto(src);
            if (art) ArtWallpaper.markShown(this, new java.io.File(src.substring(5))); // so the next ones are fetched
            if (kept || depthOnly && Depth.suits(this, src)) runOnUiThread(this::savedChanged);
            if (!src.equals(shownSrc)) return;
            Depth.Look l = Depth.load(this, src);
            if (l != null) runOnUiThread(() -> { if (!isDestroyed() && src.equals(shownSrc)) { Depth.shown = l; setLook(l, true); } });
        });
    }

    /**
     * "Prefer photos that suit it": the first one from here on that does, or that isn't known yet.
     * With fewer than three to choose from the same ones would keep coming back: then all take turns.
     */
    private int nextWithDepth(int from) {
        int n = wallpapers.size(), some = 0;
        for (int i = 0; i < n && some < 3; i++) if (!Depth.known(this, wallpapers.get(i)) || Depth.usable(this, wallpapers.get(i))) some++;
        if (some < 3) return from;
        for (int i = 0; i < n; i++) {
            int k = (from + i) % n;
            String s = wallpapers.get(k);
            if (s.equals(shownSrc) || (Depth.known(this, s) && !Depth.usable(this, s))) continue;
            // Passed-over paintings count as shown, so new ones are fetched in their place.
            if (artOrder()) for (int j = 0; j < i; j++) {
                String p = wallpapers.get((from + j) % n);
                if (p.startsWith("file:") && !p.equals(shownSrc)) ArtWallpaper.markShown(this, new java.io.File(p.substring(5)));
            }
            return k;
        }
        return from;
    }

    private void showWallpaper(Bitmap bm, Depth.Look look) {
        if (bm == null || isDestroyed()) return;
        // Swap roles: the old front becomes the back, the new photo fades in on top.
        ImageView old = wallFront;
        wallFront = wallBack;
        wallBack = old;
        ViewGroup root = (ViewGroup) wallFront.getParent();
        root.removeView(wallFront);
        root.addView(wallFront, 1, new FrameLayout.LayoutParams(-1, -1));
        wallFront.setImageBitmap(bm);
        wallFront.setAlpha(0f);
        wallFront.setScaleX(1f); wallFront.setScaleY(1f);
        wallFront.setTranslationX(0); wallFront.setTranslationY(0);
        cutLive = false; // the old outline stays with the old photo while it fades
        if (face != null) { face.uncut(animOff ? 0 : 350); face.shimmer.stop(350); }
        boolean first = firstWallpaper;
        wallFront.animate().alpha(1f).setDuration(animOff ? 0 : firstWallpaper ? 600 : 2000).withEndAction(() -> {
            wallBack.setImageDrawable(null); // release the previous photo
            if (face == null || wallFront.getDrawable() == null) return;
            setLook(look, !first);
            handler.removeCallbacks(depthNext);
            handler.postDelayed(depthNext, 1500);
        }).start();
        firstWallpaper = false;
        Frost.wallView = wallFront;
        startKenBurns();
        applyPalette();
        invalidateFrost();
    }

    /** Slow drift and zoom across the photo while it's shown ("Ken Burns"), Full motion only. */
    private void startKenBurns() {
        handler.removeCallbacks(driftTick);
        driftOn = false;
        driftPausedAt = -1;
        if (!animFull) return;
        long interval = wallIntervalMs();
        driftSpan = interval > 0 ? interval + 4000 : 90_000;
        driftLoop = interval == 0;   // fixed photo: drift back and forth forever
        boolean right = Math.random() < 0.5, down = Math.random() < 0.5;
        driftFrom[0] = 1.02f; driftTo[0] = 1.10f;
        driftFrom[1] = right ? -dp(14) : dp(14); driftTo[1] = right ? dp(22) : -dp(22);
        driftFrom[2] = down ? -dp(8) : dp(8); driftTo[2] = down ? dp(10) : -dp(10);
        if (depthOn) { // gentler, so the subject keeps covering about the same part of the clock
            driftTo[0] = 1.06f;
            driftFrom[1] = right ? -dp(6) : dp(6); driftTo[1] = -driftFrom[1];
            driftFrom[2] = down ? -dp(3) : dp(3); driftTo[2] = -driftFrom[2];
        }
        driftStart = SystemClock.uptimeMillis();
        driftOn = true;
        applyDrift(0);
        lastDriftAt = driftStart;
        kickMotion();
    }

    private void applyDrift(long elapsed) {
        float f = elapsed / (float) driftSpan;
        if (driftLoop) { f = f % 2f; if (f > 1f) f = 2f - f; }
        else if (f >= 1f) { f = 1f; driftOn = false; }
        float sc = driftFrom[0] + (driftTo[0] - driftFrom[0]) * f;
        wallFront.setScaleX(sc);
        wallFront.setScaleY(sc);
        wallFront.setTranslationX(driftFrom[1] + (driftTo[1] - driftFrom[1]) * f);
        wallFront.setTranslationY(driftFrom[2] + (driftTo[2] - driftFrom[2]) * f);
        if (cutLive) movePhoto();
    }

    private void scheduleWallpaper(long delay) {
        handler.removeCallbacks(rotateWallpaper);
        handler.postDelayed(rotateWallpaper, Math.max(1000, delay));
    }

    /** Average the banner's vivid pixels, then push saturation so the glow reads as a colour. */
    private int sampleColor(String pkg, Drawable d) {
        Integer cached = colorCache.get(pkg);
        if (cached != null) return cached;
        int color = 0xFF3A3A3A;
        try {
            Bitmap bm = Bitmap.createBitmap(24, 14, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            d.setBounds(0, 0, 24, 14);
            d.draw(c);
            float[] hsv = new float[3];
            double r = 0, g = 0, b = 0, w = 0;
            for (int y = 0; y < 14; y++) for (int x = 0; x < 24; x++) {
                int p = bm.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                double weight = 0.05 + hsv[1] * hsv[2];
                r += Color.red(p) * weight; g += Color.green(p) * weight; b += Color.blue(p) * weight; w += weight;
            }
            bm.recycle();
            if (w > 0) {
                Color.colorToHSV(Color.rgb((int) (r / w), (int) (g / w), (int) (b / w)), hsv);
                if (hsv[1] > 0.12f) { hsv[1] = Math.max(hsv[1], 0.75f); hsv[2] = 0.85f; }
                else { hsv[1] = 0f; hsv[2] = 0.45f; }
                color = Color.HSVToColor(hsv);
            }
        } catch (RuntimeException ignored) { }
        colorCache.put(pkg, color);
        return color;
    }

    // ---------------------------------------------------------------- entrance

    private void playEntrance() {
        if (animOff) return;
        // Top-bar buttons pop in one after another.
        if (animFull) for (int i = 0; i < pills.size(); i++) {
            View p = pills.get(i);
            p.setAlpha(0f);
            p.setScaleX(0.6f);
            p.setScaleY(0.6f);
            p.animate().alpha(1f).scaleX(1f).scaleY(1f).setInterpolator(new OvershootInterpolator(2f))
                    .setDuration(380).setStartDelay(300 + i * 45L).start();
        }
        View header = hero.getChildAt(0);
        header.setAlpha(0f);
        header.setTranslationY(-dp(12));
        header.animate().alpha(1f).translationY(0).setDuration(500).setStartDelay(80).start();
        title.setAlpha(0f);
        title.animate().alpha(1f).setDuration(500).setStartDelay(200).start();
        for (int i = 0; i < dockRow.getChildCount(); i++) {
            View t = dockRow.getChildAt(i);
            t.setAlpha(0f);
            t.setTranslationY(dp(24));
            t.animate().alpha(1f).translationY(0).setInterpolator(new DecelerateInterpolator(2f))
                    .setDuration(450).setStartDelay(160 + i * 60L).start();
        }
    }

    // ---------------------------------------------------------------- helpers

    private boolean launch(Intent i) {
        try {
            if (!i.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean isInstalled(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void openPackage(String pkg) {
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) launch(i);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // Theme colours. "Light frosted" turns the panels (buttons, dock band, menus, cards) light with dark text.
    private int panelBg() { return light ? 0xBFFFFFFF : 0x66000000; }
    private int panelText() { return light ? 0xFF1A1A1A : 0xE6FFFFFF; }
    private int menuText() { return light ? 0xFF1A1A1A : Color.WHITE; }
    private int onShade() { return light ? 0xFF1A1A1A : Color.WHITE; }
    /** Focus fill: the accent colour, or near-black when a white accent would vanish on light panels. */
    private int focusFill() { return light && accent == 0xFFFFFFFF ? 0xF21C1C1E : withAlpha(accent, 0.95f); }
    private int focusText() { return light && accent == 0xFFFFFFFF ? Color.WHITE : 0xFF111111; }

    /**
     * Paint a focus background. With "Gradient (app colours)" it's a diagonal gradient from
     * {@code base} (the app's colour, or the colour of the app focused in the dock); otherwise the
     * flat focus colour. Returns the text colour that reads best on it.
     */
    private int paintFocus(GradientDrawable d, boolean has, int normal, int base) {
        if (has && gradientFocus) {
            int[] g = wallColours ? Prefs.gradientFor(Frost.palette[0], Frost.palette[1]) : Prefs.gradientFor(base);
            d.setOrientation(GradientDrawable.Orientation.TL_BR);
            d.setColors(new int[]{g[0], g[1]});
            return GradientRing.luminanceText(blend(g[0], g[1]));
        }
        if (gradientFocus) {
            // Once a GradientDrawable has had a gradient, setColor() leaves the old gradient's shader
            // in place; a two-stop "gradient" of one colour resets it reliably.
            int c = has ? focusFill() : normal;
            d.setColors(new int[]{c, c});
            return has ? focusText() : 0;
        }
        d.setColor(has ? focusFill() : normal);
        return has ? focusText() : 0;
    }

    private static int blend(int a, int b) {
        return Color.rgb((Color.red(a) + Color.red(b)) / 2, (Color.green(a) + Color.green(b)) / 2, (Color.blue(a) + Color.blue(b)) / 2);
    }

    /** Animation length for the chosen motion setting: full as given, reduced shorter, off instant. */
    private long dur(long ms) { return animOff ? 0 : animFull ? ms : Math.round(ms * 0.6); }

    private TextView text(float sp, String family, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create(family, Typeface.NORMAL));
        t.setTextColor(color);
        return t;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams lp(int w, int h, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, gravity);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static LinearLayout.LayoutParams llp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static int withAlpha(int c, float a) {
        return Color.argb(Math.round(a * 255), Color.red(c), Color.green(c), Color.blue(c));
    }

    private static int darken(int c, float f) {
        return Color.rgb((int) (Color.red(c) * f), (int) (Color.green(c) * f), (int) (Color.blue(c) * f));
    }

    /** 16:9 container. */
    static final class AspectFrame extends FrameLayout {
        private final float ratio; // height / width
        AspectFrame(Context c) { this(c, 9f / 16f); }
        AspectFrame(Context c, float heightOverWidth) { super(c); ratio = heightOverWidth; }
        @Override protected void onMeasure(int w, int h) {
            int width = MeasureSpec.getSize(w);
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(Math.round(width * ratio), MeasureSpec.EXACTLY));
        }
    }

    /** ScrollView that never auto-scrolls to the focused child; the activity scrolls it by row. */
    static final class HomeScrollView extends android.widget.ScrollView {
        HomeScrollView(Context c) { super(c); }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) { return 0; }
    }
}
