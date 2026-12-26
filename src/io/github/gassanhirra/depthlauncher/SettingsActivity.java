package io.github.gassanhirra.depthlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The launcher's own settings: a D-pad friendly list, saved instantly, applied when you go back home. */
public class SettingsActivity extends Activity {

    private GlideLayout list, bar;
    private final java.util.Map<String, String> lastValues = new java.util.HashMap<>(); // to animate the ones that change
    private ScrollView scroller;
    private final List<View> rows = new ArrayList<>();
    private int focusIndex = 0;
    private Preview preview;
    private boolean firstRender = true;

    @Override
    public void finish() {
        super.finish();
        if (!"off".equals(Prefs.str(this, "anim", "full"))) overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    interface Action { void run(); }

    /** One pill at the top: a page of related sections. {@code preview}: show the live preview beside it. */
    private static final class Category {
        final String pill, title, about; final int icon; final boolean preview; final List<String> sections;
        Category(String pill, String title, String about, int icon, boolean preview, String... sections) {
            this.pill = pill; this.title = title; this.about = about; this.icon = icon; this.preview = preview;
            this.sections = java.util.Arrays.asList(sections);
        }
    }

    // Every section(...) in render() must be listed here, or it won't be shown anywhere.
    private static final Category[] CATS = {
            new Category("Appearance", "Appearance", "Layout, theme, tiles and motion", R.drawable.ic_pill_customize, true,
                    "Layout", "Style", "Buttons", "Motion"),
            new Category("Apps", "Apps", "Dock, continue watching and hidden apps", R.drawable.ic_set_apps, true,
                    "Dock", "Continue watching", "Recent row", "When the TV starts", "Force stop", "Folders", "Hidden apps"),
            new Category("Wallpaper", "Wallpaper", "Photos and paintings behind the home screen", R.drawable.ic_set_wallpaper, true,
                    "Wallpaper"),
            new Category("Clock & weather", "Clock & weather", "Greeting, time and forecast", R.drawable.ic_set_clock, true,
                    "Clock & greeting", "Weather"),
            new Category("Sleep", "Screensaver & sleep", "When the screensaver starts and the TV turns off", R.drawable.ic_pill_screensaver, false,
                    "Screensaver & sleep"),
            new Category("Media", "Media & inputs", "Phone remote, now playing and input names", R.drawable.ic_set_media, false,
                    "Phone remote", "Now playing", "Inputs", "Remote"),
            new Category("Lock", "PIN lock", "Ask for a PIN before opening an app", R.drawable.ic_set_lock, false, "PIN lock"),
            new Category("System", "System", "Updates, your other TVs and backup", R.drawable.ic_set_sync, false,
                    "Updates", "Sync between TVs", "Backup"),
    };

    private final List<TextView> pills = new ArrayList<>();
    private int cat;
    private boolean shown;      // the section being built belongs to the open category
    private boolean inList;     // focus is on a setting, not on the pills
    private boolean rendering;  // focus moves by itself while rows are rebuilt: ignore it
    private TextView title, about;
    private View previewBox;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF15151A, 0xFF0B0B0E, 0xFF000000}));

        bar = new GlideLayout(this, dp(19));
        bar.setPadding(dp(48), 0, dp(48), 0);
        for (int i = 0; i < CATS.length; i++) bar.addView(categoryPill(i), llp(-2, dp(38), 0, 0, dp(4), 0));
        android.widget.HorizontalScrollView barScroll = new android.widget.HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.addView(bar);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        bp.topMargin = dp(28);
        root.addView(barScroll, bp);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        title = text(30, "sans-serif-light", Color.WHITE);
        left.addView(title);
        about = text(13, "sans-serif", 0x99FFFFFF);
        left.addView(about, llp(-1, -2, 0, dp(2), 0, 0));
        // Live preview of the home screen with the current settings (and the choice you're hovering over).
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        preview = new Preview(this);
        preview.setElevation(dp(12));
        box.addView(preview, llp(dp(352), dp(198), 0, dp(22), 0, 0));
        TextView hint = text(12, "sans-serif", 0x99FFFFFF);
        hint.setText("Live preview. Changes are saved right away.\n"
                + "Hold OK on an app on the home screen to move or hide it.");
        hint.setLineSpacing(0, 1.25f);
        box.addView(hint, llp(-1, -2, 0, dp(14), 0, 0));
        previewBox = box;
        left.addView(box);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.START | Gravity.TOP);
        lp.setMargins(dp(48), dp(86), dp(48), 0);
        root.addView(left, lp);

        scroller = new ScrollView(this);
        scroller.setVerticalScrollBarEnabled(false);
        GradientDrawable panel = new GradientDrawable();
        panel.setCornerRadius(dp(18));
        panel.setColor(0x12FFFFFF);
        scroller.setBackground(panel);
        scroller.setClipToOutline(true);
        list = new GlideLayout(this, dp(12));
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));
        scroller.addView(list, new FrameLayout.LayoutParams(-1, -2));
        root.addView(scroller, new FrameLayout.LayoutParams(-1, -1, Gravity.END));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        fetchOnline();
        render(); // also refreshes "Notification access" after returning from Android settings
    }

    /** Left and Right go to the next category from any setting too, and stay among the settings. */
    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        boolean right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (inList && (right || code == KeyEvent.KEYCODE_DPAD_LEFT)) {
            int to = cat + (right ? 1 : -1);
            if (to < 0 || to >= CATS.length || e.getRepeatCount() % 4 != 0) return true;
            cat = to;
            focusIndex = 0;
            render();
            scroller.scrollTo(0, 0);
            enterPage(right ? 1 : -1);
            return true;
        }
        return super.onKeyDown(code, e);
    }

    private TextView categoryPill(int i) {
        TextView p = text(14, "sans-serif-medium", Color.WHITE);
        p.setText(CATS[i].pill);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setSingleLine(true);
        p.setPadding(dp(14), 0, dp(16), 0);
        android.graphics.drawable.Drawable d = getDrawable(CATS[i].icon).mutate();
        d.setBounds(0, 0, dp(17), dp(17));
        p.setCompoundDrawablesRelative(d, null, null, null);
        p.setCompoundDrawablePadding(dp(8));
        p.setFocusable(true);
        p.setClickable(true);
        p.setId(View.generateViewId());
        p.setOnFocusChangeListener((v, has) -> {
            if (rendering) return;
            if (has) {
                inList = false;
                if (cat != i) { int dir = i > cat ? 1 : -1; cat = i; focusIndex = 0; render(); scroller.scrollTo(0, 0); enterPage(dir); }
            }
            stylePills();
        });
        p.setOnClickListener(v -> { if (!rows.isEmpty()) rows.get(0).requestFocus(); });
        pills.add(p);
        return p;
    }

    /** Filled while you're on the pills; dimmed, but still marked, while you're in its settings. */
    private void stylePills() {
        boolean grad = Prefs.gradientFocus(this);
        for (int i = 0; i < pills.size(); i++) {
            TextView p = pills.get(i);
            boolean on = i == cat, lit = on && p.isFocused();
            if (on) {
                bar.colours(Prefs.accent(this), grad, 0x2EFFFFFF);
                bar.to(p, lit, dur(240));
            }
            int c = lit && !grad ? 0xFF111111 : on ? Color.WHITE : 0xA6FFFFFF;
            p.setTextColor(c);
            p.getCompoundDrawablesRelative()[0].setTint(c);
        }
    }

    private long dur(long ms) {
        String a = Prefs.str(this, "anim", "full");
        return "off".equals(a) ? 0 : "full".equals(a) ? ms : Math.round(ms * 0.6);
    }

    /** The page comes in from the side you're moving towards, row after row; dir 0 = from below, on opening. */
    private void enterPage(int dir) {
        if (dur(100) == 0) return;
        boolean full = "full".equals(Prefs.str(this, "anim", "full"));
        List<View> in = new ArrayList<>();
        in.add(title);
        in.add(about);
        if (dir == 0) in.add(previewBox);
        for (int i = 0; i < in.size() + list.getChildCount(); i++) {
            View v = i < in.size() ? in.get(i) : list.getChildAt(i - in.size());
            int step = Math.min(i < in.size() ? i : i - in.size(), 9);
            v.animate().cancel();
            v.setAlpha(0f);
            v.setTranslationX(full ? dir * dp(28) : 0);
            v.setTranslationY(full && dir == 0 ? dp(20) : 0);
            v.animate().alpha(1f).translationX(0).translationY(0).setStartDelay(full ? step * 24L : 0)
                    .setDuration(dur(260)).setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();
        }
        if (dir == 0 && full) for (int i = 0; i < pills.size(); i++) {
            View v = pills.get(i);
            v.setAlpha(0f);
            v.setTranslationY(-dp(10));
            v.animate().alpha(1f).translationY(0).setStartDelay(i * 24L).setDuration(260).start();
        }
    }

    private void render() {
        rendering = true;
        Category page = CATS[cat];
        title.setText(page.title);
        about.setText(page.about);
        previewBox.setVisibility(page.preview ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams sl = (FrameLayout.LayoutParams) scroller.getLayoutParams();
        sl.width = page.preview ? dp(460) : -1;
        sl.setMargins(page.preview ? 0 : dp(48), page.preview ? dp(90) : dp(164), dp(48), dp(28));
        scroller.setLayoutParams(sl);
        list.removeAllViews();
        rows.clear();
        SharedPreferences sp = Prefs.sp(this);

        section("Dock");
        String[] sizeKeys = {"l", "m", "s"};
        String[] sizeNames = {"Large", "Medium", "Small"};
        row("Dock size", label(sizeKeys, sizeNames, Prefs.str(this, "dockSize", "l")),
                () -> Prefs.put(this, "dockSize", next(sizeKeys, Prefs.str(this, "dockSize", "l"))));
        row("App names under dock", onOff(Prefs.bool(this, "dockNames", false)),
                () -> Prefs.put(this, "dockNames", !Prefs.bool(this, "dockNames", false)));
        int ai = Prefs.integer(this, "accent", 0);
        row("Focus colour", Prefs.ACCENT_NAMES[Math.max(0, Math.min(ai, Prefs.ACCENT_NAMES.length - 1))],
                () -> Prefs.put(this, "accent", (Prefs.integer(this, "accent", 0) + 1) % Prefs.ACCENT_NAMES.length));
        row("Reset dock", "Start again with a few of the apps on this TV", () -> {
            Prefs.resetDock(this);
            toast("Dock reset");
        });

        section("Layout");
        String[] layKeys = {"dock", "hero", "list"};
        String[] layNames = {"Dock (classic): big tiles along the bottom", "Hero: large title, small tiles, mostly photo",
                "List: apps down the left side"};
        row("Layout style", label(layKeys, layNames, Prefs.str(this, "layout", "hero")),
                () -> choose("Layout style", layKeys, layNames, Prefs.str(this, "layout", "hero"), v -> { Prefs.put(this, "layout", v); render(); }));
        String[] themeKeys = {"dark", "light"};
        String[] themeNames = {"Dark glass", "Light frosted glass"};
        row("Theme", label(themeKeys, themeNames, Prefs.str(this, "theme", "dark")),
                () -> Prefs.put(this, "theme", next(themeKeys, Prefs.str(this, "theme", "dark"))));

        if (!"list".equals(Prefs.str(this, "layout", "hero"))) {
            boolean dm = Prefs.bool(this, "dockMid", true);
            boolean strip = "hero".equals(Prefs.str(this, "layout", "hero")); // the classic dock is as wide as the screen
            row(strip ? "Dock position" : "App name position", dm ? (strip ? "Centred, with the app's name above it" : "Centred") : "Left",
                    () -> Prefs.put(this, "dockMid", !dm));
            String[] atKeys = {"large", "small", "hidden"}, atNames = {"Large", "Small", "Hidden"};
            String at = Prefs.str(this, "appTitle", "small");
            row("App name above the dock", label(atKeys, atNames, at), () -> Prefs.put(this, "appTitle", next(atKeys, at)));
        }

        section("Style");
        String[] tsKeys = {"rounded", "circle", "poster", "glass"};
        String[] tsNames = {"Rounded (classic)", "Circle icons", "Posters (tall dock cards)", "Glass (glossy reflection)"};
        row("Tile style", label(tsKeys, tsNames, Prefs.str(this, "tileStyle", "rounded")),
                () -> choose("Tile style", tsKeys, tsNames, Prefs.str(this, "tileStyle", "rounded"), v -> { Prefs.put(this, "tileStyle", v); render(); }));
        String[] cfKeys = {"digital", "flip", "analog"};
        String[] cfNames = {"Digital", "Flip clock", "Analog"};
        row("Clock face", label(cfKeys, cfNames, Prefs.str(this, "clockFace", "digital")),
                () -> choose("Clock face", cfKeys, cfNames, Prefs.str(this, "clockFace", "digital"), v -> { Prefs.put(this, "clockFace", v); render(); }));
        row("Frosted glass", onOff(Prefs.bool(this, "frost", true)) + "  ·  blurs the photo behind the dock, buttons and menus",
                () -> Prefs.put(this, "frost", !Prefs.bool(this, "frost", true)));
        row("Parallax", onOff(Prefs.bool(this, "parallax", true)) + "  ·  the photo shifts as you move",
                () -> Prefs.put(this, "parallax", !Prefs.bool(this, "parallax", true)));
        row("Weather effects", label(WeatherFx.KEYS, WeatherFx.NAMES, Prefs.str(this, "fx", "off")),
                () -> choose("Weather effects", WeatherFx.KEYS, WeatherFx.NAMES, Prefs.str(this, "fx", "off"), v -> { Prefs.put(this, "fx", v); render(); }));

        section("Buttons");
        for (String[] b : Prefs.BUTTONS) {
            String id = b[0];
            boolean on = Prefs.button(this, id) && (!id.equals("qr") || PhoneRemote.enabled(this));
            row(b[1], on ? "Shown" : "Hidden", () -> {
                boolean way = id.equals("settings") || id.equals("customize");
                if (on && way && !Prefs.button(this, id.equals("settings") ? "customize" : "settings")) {
                    toast("Settings or Customize has to stay, or you couldn't get back here");
                    return;
                }
                if (id.equals("qr") && !on) Prefs.put(this, "phoneRemote", true);
                Prefs.put(this, "btn_" + id, !on);
            });
        }

        section("Motion");
        String[] animKeys = {"full", "reduced", "off"};
        String[] animNames = {"Full (drifting photos, cascading rows)", "Reduced (short and simple)", "Off"};
        row("Animations", label(animKeys, animNames, Prefs.str(this, "anim", "full")),
                () -> Prefs.put(this, "anim", next(animKeys, Prefs.str(this, "anim", "full"))));

        section("Clock & greeting");
        String name = Prefs.str(this, "name", "");
        row("Your name", name.isEmpty() ? "Not set (\"Good evening\")" : "\"Good evening, " + name + "\"",
                () -> ask("Your name", name, v -> Prefs.put(this, "name", v)));
        String[] clockKeys = {"system", "12", "24"};
        String[] clockNames = {"Follow system", "12-hour", "24-hour"};
        row("Clock", label(clockKeys, clockNames, Prefs.str(this, "clock", "system")),
                () -> Prefs.put(this, "clock", next(clockKeys, Prefs.str(this, "clock", "system"))));
        boolean mid = "center".equals(Prefs.str(this, "clockPlace", "center"));
        String[] cpKeys = {"corner", "center"}, cpNames = {"Top left corner", "Large, in the centre"};
        row("Clock position", label(cpKeys, cpNames, mid ? "center" : "corner"),
                () -> Prefs.put(this, "clockPlace", mid ? "corner" : "center"));
        if (mid) {
            if ("list".equals(Prefs.str(this, "layout", "hero"))) info("With the List layout the clock stays in the corner: the apps need the room.");
            boolean dep = Prefs.bool(this, "depth", true);
            row("Depth effect", onOff(dep) + "  ·  the subject of the photo stands in front of the clock",
                    () -> Prefs.put(this, "depth", !Prefs.bool(this, "depth", true)));
            if (dep) {
                String sh = Prefs.str(this, Shimmer.PREF, Shimmer.KEYS[0]);
                row("Clock effect", label(Shimmer.KEYS, Shimmer.NAMES, sh).split(":")[0] + "  ·  while a new photo is being analysed",
                        () -> choose("Clock effect", Shimmer.KEYS, Shimmer.NAMES, sh, v -> {
                            Prefs.put(this, Shimmer.PREF, v);
                            render();
                        }));
                String[] duKeys = {"all", "prefer", "only"}, duNames = {"All photos", "Prefer those that suit the effect", "Only those that suit the effect"};
                String du = Prefs.bool(this, "depthOnly", false) ? "only" : Prefs.bool(this, "depthPick", false) ? "prefer" : "all";
                int saved = Depth.saved(this, Prefs.str(this, "wallSource", "builtin")).size();
                row("Photos to use", label(duKeys, duNames, du) + "  ·  " + saved + (saved == 1 ? " suits it so far" : " suit it so far"),
                        () -> choose("Photos to use", duKeys, duNames, du, v -> {
                            Prefs.sp(this).edit().putBoolean("depthPick", v.equals("prefer")).apply();
                            Prefs.put(this, "depthOnly", v.equals("only"));
                            render();
                            if (v.equals("only")) showPhoto(false);
                        }));
                int all = Depth.all(this, Prefs.str(this, "wallSource", "builtin")).size();
                row("View these photos", all + (all == 1 ? " photo" : " photos") + (all > saved ? "  ·  " + (all - saved) + " excluded" : "")
                                + "  ·  see each one with the effect, exclude or remove it",
                        () -> startActivityForResult(new android.content.Intent(this, DepthPhotos.class), 71));
                info("Photos that suit the effect are saved as they come up. With \"Only\", more are looked for in the background.");
            }
            info("The centred clock is always digital, without seconds. New photos take a few seconds to get the effect.");
        }
        String[] styleKeys = {"standard", "large", "minimal", "hidden"};
        String[] styleNames = {"Standard (greeting, time, date)", "Large time", "Minimal (time only)", "Hidden"};
        row("Clock style", label(styleKeys, styleNames, Prefs.str(this, "clockStyle", "standard")),
                () -> Prefs.put(this, "clockStyle", next(styleKeys, Prefs.str(this, "clockStyle", "standard"))));
        row("Show seconds", onOff(Prefs.bool(this, "clockSeconds", false)),
                () -> Prefs.put(this, "clockSeconds", !Prefs.bool(this, "clockSeconds", false)));

        section("Screensaver & sleep");
        int off = ScreenOff.current(this);
        row("Turn the TV off after", ScreenOff.describe(off) + (off > 0 ? " without a button press  ·  not while a video plays" : ""),
                () -> {
                    if (!ScreenOff.allowed(this)) { toast("Needs a one-time permission first: see the note below"); return; }
                    choose("Turn the TV off after", ScreenOff.KEYS, ScreenOff.NAMES, String.valueOf(ScreenOff.current(this)), v -> {
                        Prefs.put(this, "screenOff", Integer.parseInt(v));
                        if (!ScreenOff.apply(this)) toast("The TV didn't accept the change");
                        render();
                    });
                });
        if (!ScreenOff.allowed(this)) info("To change this, run once on your computer:  adb shell " + ScreenOff.GRANT);
        if (ScreenOff.watchingLimit(this)) info("This TV also has a \"When watching\" limit in Settings › Energy saver, which can turn it off during a video.");
        String[] showKeys = {"0", "1", "3", "5", "7"}, showNames = {"Never", "1 minute", "3 minutes", "5 minutes", "7 minutes"};
        String show = String.valueOf(Prefs.integer(this, "showcase", Prefs.SHOWCASE));
        String showTitle = Depth.centred(this) ? "Show only the wallpaper and clock after" : "Show only the wallpaper after";
        row(showTitle, "0".equals(show) ? "Never" : label(showKeys, showNames, show) + " idle on the home screen  ·  any button brings everything back",
                () -> choose(showTitle, showKeys, showNames, show, v -> {
                    Prefs.put(this, "showcase", Integer.parseInt(v));
                    render();
                }));
        int[] idleKeys = {0, 2, 5, 10, 15, 30};
        int idle = Prefs.integer(this, "idleSaver", 0);
        row("Start screensaver on the home screen after", idle == 0 ? "Off (only the TV's own timer)" : idle + " minutes idle",
                () -> {
                    int cur = Prefs.integer(this, "idleSaver", 0), n = 0;
                    for (int k = 0; k < idleKeys.length; k++) if (idleKeys[k] == cur) n = (k + 1) % idleKeys.length;
                    Prefs.put(this, "idleSaver", idleKeys[n]);
                });
        boolean twice = Prefs.bool(this, "backTwice", true);
        row("Press Back twice for the screensaver", twice ? "On, from the dock" : "Off", () -> Prefs.put(this, "backTwice", !twice));
        boolean pa = Prefs.bool(this, "pauseAwake", true);
        int paMax = Prefs.integer(this, "pauseAwakeMax", 0);
        int[] paKeys = {0, 30, 60, 120, 240};
        String paLimit = paMax == 0 ? "no time limit" : paMax < 60 ? "up to " + paMax + " minutes" : "up to " + (paMax / 60) + (paMax == 60 ? " hour" : " hours");
        String paNeeds = !listenerGranted() ? "  ·  needs notification access (see Media)" : "";
        row("Paused videos keep the TV awake", (pa ? "On, " + paLimit + "  ·  only in the player, not the app's menus" : "Off") + paNeeds,
                () -> {
                    // Off → on (no limit) → 30 min → 1 h → 2 h → 4 h → off
                    boolean on = Prefs.bool(this, "pauseAwake", true);
                    int cur = Prefs.integer(this, "pauseAwakeMax", 0);
                    if (!on) { Prefs.sp(this).edit().putInt("pauseAwakeMax", 0).apply(); Prefs.put(this, "pauseAwake", true); }
                    else {
                        int n = 0;
                        for (int k = 0; k < paKeys.length; k++) if (paKeys[k] == cur) n = k + 1;
                        if (n >= paKeys.length) Prefs.put(this, "pauseAwake", false);
                        else Prefs.put(this, "pauseAwakeMax", paKeys[n]);
                    }
                    PausedGuard.poke();
                });
        if (pa) {
            String st = !PausedGuard.running()
                    ? "Not running yet: the TV hasn't started DepthLauncher in the background. If it stays like this, some TVs need this from a computer:  adb shell appops set io.github.gassanhirra.depthlauncher AUTO_START allow"
                    : "Right now: " + PausedGuard.status;
            if (!PausedGuard.usageAccess(this)) st += "\nTo tell the player from the menus it also needs usage access:  adb shell appops set io.github.gassanhirra.depthlauncher GET_USAGE_STATS allow";
            info(st);
        }
        boolean admin = SleepTimer.adminActive(this);
        row("Sleep timer permission", admin ? "Approved. Use the timer pill on the home screen"
                        : "Not approved. Press OK, then choose Activate on the TV",
                () -> {
                    if (SleepTimer.adminActive(this)) {
                        toast("To remove it: Settings › Privacy › Security & restrictions › Device admin apps");
                    } else {
                        try { startActivity(SleepTimer.requestAdmin(this)); } catch (RuntimeException e) { toast("Not available on this TV"); }
                    }
                });

        section("Force stop");
        row("One-press Force stop", ForceStop.enabled(this) ? "On  ·  hold OK on an app, then Force stop"
                        : "Off  ·  Force stop opens the app's page. Press OK, then turn on \"DepthLauncher: Force stop\" to have it done for you",
                () -> {
                    try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                    catch (RuntimeException e) { toast("Open the TV's Settings › Accessibility"); }
                });

        section("Continue watching");
        boolean cwOk = KeepWatching.allowed(this), cw = KeepWatching.enabled(this);
        row("Show Continue watching", !cw ? "Off" : cwOk ? "On" : "Needs permission: press OK, then choose Allow", () -> {
            if (cw && !cwOk) { requestPermissions(new String[]{KeepWatching.PERMISSION}, 2); return; }
            Prefs.put(this, "cwRow", !cw);
        });
        if (cw && cwOk && shown) {
            List<KeepWatching.Source> lists = KeepWatching.sources(this);
            List<String> out = KeepWatching.leftOut(this);
            List<String> gone = new ArrayList<>(out); // left-out apps that share no list of their own
            for (KeepWatching.Source s : lists) {
                boolean left = s.pkg != null && out.contains(s.pkg);
                row(s.pkg == null ? "Watch Next" : Tiles.name(this, s.pkg) + ": " + s.name,
                        left || !s.on ? "Not shown" : s.pkg == null ? "Shown  ·  what apps add to Android's own list" : "Shown", () -> {
                    if (left) KeepWatching.leaveOut(this, s.pkg, false);
                    KeepWatching.choose(this, s.key, left || !s.on);
                });
                gone.remove(s.pkg);
            }
            for (String pkg : gone) row(Tiles.name(this, pkg), "Left out. Press OK to show it again", () -> KeepWatching.leaveOut(this, pkg, false));
            info("Apps decide what they share. Shows of hidden and PIN-locked apps are left out.");
        }

        section("When the TV starts");
        String first = Prefs.str(this, "startApp", "");
        row("Open an app", first.isEmpty() ? "Off: show the home screen" : Tiles.name(this, first), () -> {
            java.util.Map<String, String> apps = Tiles.apps(this);
            List<String> keys = new ArrayList<>(apps.keySet()), names = new ArrayList<>(apps.values());
            keys.add(0, "");
            names.add(0, "Off");
            choose("Open when the TV starts", keys.toArray(new String[0]), names.toArray(new String[0]), first, v -> { Prefs.put(this, "startApp", v); render(); });
        });
        if (!first.isEmpty()) {
            boolean wake = Prefs.bool(this, "startWake", false);
            row("Also when it wakes up", wake ? "On, if the home screen is showing" : "Off: only after a restart", () -> Prefs.put(this, "startWake", !wake));
            info("Press any button within a second to stay on the home screen.");
        }

        section("Recent row");
        row("Show Recent row", onOff(Prefs.bool(this, "recentRow", true)),
                () -> Prefs.put(this, "recentRow", !Prefs.bool(this, "recentRow", true)));
        row("Clear Recent row", "Forget recently opened and watched apps", () -> {
            Prefs.sp(this).edit().remove("recent").remove("watched").apply();
            Prefs.bump(this);
            toast("Recent row cleared");
        });

        section("Weather");
        boolean wxOn = Prefs.bool(this, "wxOn", false);
        row("Weather", onOff(wxOn), () -> {
            Prefs.put(this, "wxOn", !Prefs.bool(this, "wxOn", false));
            if (Prefs.bool(this, "wxOn", false) && !sp.contains("wxLat")) toast("Now set your city");
        });
        row("City", sp.getString("wxCity", "Not set"), () -> ask("City", "", this::setCity));
        boolean f = "f".equals(Prefs.str(this, "wxUnit", "c"));
        row("Units", f ? "°F" : "°C", () -> Prefs.put(this, "wxUnit", f ? "c" : "f"));

        section("Wallpaper");
        String[] wallKeys = {"rotate10", "rotate5", "rotate30", "fixed", "dark"};
        String[] wallNames = {"Photos, change every 10 min", "Photos, change every 5 min",
                "Photos, change every 30 min", "Keep current photo", "Plain dark background"};
        row("Wallpaper", label(wallKeys, wallNames, Prefs.str(this, "wall", "rotate10")),
                () -> Prefs.put(this, "wall", next(wallKeys, Prefs.str(this, "wall", "rotate10"))));
        String[] srcKeys = {"builtin", "mine", "both", OnlinePhotos.SOURCE, "art"};
        String[] srcNames = {"Built-in nature photos", "My photos (Pictures, Download, DCIM, USB)", "Both", "Online wallpapers (4kwallpapers.com)",
                "Classical art (museum paintings)"};
        String src = Prefs.str(this, "wallSource", "builtin");
        boolean canRead = MainActivity.canReadPhotos(this);
        boolean needsRead = "mine".equals(src) || "both".equals(src);
        String srcValue = label(srcKeys, srcNames, src);
        if (needsRead) srcValue += canRead ? "  ·  " + MainActivity.myPhotos(this).size() + " photos found"
                : "  ·  needs photo access, press OK";
        if (Depth.only(this)) info("Home shows only the photos saved for the depth effect (Clock & weather). New ones are looked for in the source below.");
        row("Photos from", srcValue, () -> choose("Photos from", srcKeys, srcNames, Prefs.str(this, "wallSource", "builtin"), picked -> {
            Prefs.put(this, "wallSource", picked);
            showPhoto(false);
            fetchOnline();
            boolean granted = MainActivity.canReadPhotos(this);
            if (("mine".equals(picked) || "both".equals(picked)) && !granted) {
                requestPermissions(new String[]{MainActivity.PHOTOS}, 1);
            }
            render();
        }));
        if (OnlinePhotos.SOURCE.equals(src)) {
            String q = OnlinePhotos.query(this);
            row("Kind of pictures", q.isEmpty() ? label(OnlinePhotos.KIND_KEYS, OnlinePhotos.KIND_NAMES, OnlinePhotos.kind(this))
                    : "Using your search instead. Pick a kind to go back", () -> choose("Kind of pictures", OnlinePhotos.KIND_KEYS,
                    OnlinePhotos.KIND_NAMES, OnlinePhotos.kind(this), v -> {
                        Prefs.put(this, "wpQuery", "");
                        Prefs.put(this, "wpKind", v);
                        newOnline();
                    }));
            row("Search", q.isEmpty() ? "Off  ·  e.g. mountains, ocean, city night" : "\"" + q + "\"  ·  leave empty to turn off",
                    () -> ask("Search wallpapers", q, v -> { Prefs.put(this, "wpQuery", v); newOnline(); }));
            int n = OnlinePhotos.cached(this).size();
            long t = OnlinePhotos.lastUpdate(this);
            row("Get new photos now", n + " on the TV, up to " + OnlinePhotos.MAX
                    + (t == 0 ? "" : "  ·  picked " + android.text.format.DateUtils.getRelativeTimeSpanString(t))
                    + (OnlinePhotos.lastError.isEmpty() ? "" : "\n" + OnlinePhotos.lastError), () -> {
                newOnline();
                toast("New photos arrive one by one");
            });
        }
        if ("art".equals(src)) {
            row("Art collection", label(ArtWallpaper.KEYS, ArtWallpaper.NAMES, ArtWallpaper.collection(this)) + "  ·  wide paintings only",
                    () -> choose("Art collection", ArtWallpaper.KEYS, ArtWallpaper.NAMES, ArtWallpaper.collection(this), v -> {
                        Prefs.put(this, "artCol", v);
                        ArtWallpaper.invalidate(this);
                        render();
                    }));
            row("Hide nudity", (ArtWallpaper.hideNudes(this) ? "On  ·  skips paintings with nude figures" : "Off  ·  shows everything"),
                    () -> Prefs.put(this, "artNoNudes", !ArtWallpaper.hideNudes(this)));
            int n = ArtWallpaper.cached(this).size();
            long t = ArtWallpaper.lastUpdate(this);
            String err = ArtWallpaper.lastResult;
            row("Get new paintings now", (artBusy ? "Downloading…" : n + " on the TV (new ones arrive as you go)")
                    + "  ·  Art Institute of Chicago (public domain)"
                    + (t == 0 || artBusy ? "" : "  ·  updated " + android.text.format.DateUtils.getRelativeTimeSpanString(t))
                    + (err.isEmpty() || artBusy ? "" : "\n" + err), () -> {
                if (artBusy) return;
                ArtWallpaper.invalidate(this);
                Prefs.bump(this);
                artBusy = true;
                render();
                android.content.Context ac = getApplicationContext();
                new Thread(() -> {
                    // A first round fetches the list and a few paintings; keep going until some are ready.
                    for (int i = 0; i < 4; i++) {
                        ArtWallpaper.sync(ac);
                        if (!ArtWallpaper.lastResult.isEmpty() || ArtWallpaper.cached(ac).size() >= 8) break;
                    }
                    runOnUiThread(() -> {
                        artBusy = false;
                        if (isDestroyed()) return;
                        int got = ArtWallpaper.cached(this).size();
                        toast(ArtWallpaper.lastResult.isEmpty() ? got + " paintings ready" : ArtWallpaper.lastResult);
                        render();
                    });
                }).start();
            });
        }
        if ("art".equals(src)) info("Tip: hold OK on the Next wallpaper button on the home screen to hide a painting for good.");
        row("Next photo", "Switch to the next wallpaper now", () -> {
            if ("dark".equals(Prefs.str(this, "wall", "rotate10"))) toast("The wallpaper is set to a plain dark background");
            else showPhoto(true);
        });

        section("Now playing");
        boolean np = Prefs.bool(this, "nowPlaying", true);
        row("Now playing card", onOff(np), () -> Prefs.put(this, "nowPlaying", !Prefs.bool(this, "nowPlaying", true)));
        boolean granted = listenerGranted();
        row("Notification access", granted ? "Granted" : "Not granted. Press OK, then turn on \"DepthLauncher: now playing\"",
                () -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                    } catch (RuntimeException e) {
                        toast("This TV doesn't have that settings screen");
                    }
                });

        section("Inputs");
        info("Hold OK on an input in the Inputs menu to put it in the dock. Devices that report their name over HDMI-CEC show it automatically.");
        for (android.media.tv.TvInputInfo t : Inputs.list(this)) {
            String id = t.getId();
            String custom = Prefs.str(this, "inname:" + id, "");
            String base = Inputs.baseLabel(this, t, ((android.media.tv.TvInputManager) getSystemService(TV_INPUT_SERVICE)).getTvInputList());
            row(base, custom.isEmpty() ? "Rename (e.g. \"PlayStation\")" : "Shown as \"" + custom + "\". Press OK to change",
                    () -> ask("Name for " + base + " (empty = default)", custom, v -> Prefs.put(this, "inname:" + id, v)));
        }

        section("PIN lock");
        boolean hasPin = !Prefs.str(this, "pin", "").isEmpty();
        row(hasPin ? "Change PIN" : "Set a PIN", hasPin ? "Needed to open locked apps"
                        : "Then hold OK on an app and choose \"Lock with PIN\"",
                () -> {
                    if (Prefs.str(this, "pin", "").isEmpty()) newPin();
                    else checkPin("Current PIN", this::newPin);
                });
        java.util.Set<String> locked = Prefs.sp(this).getStringSet("locked", java.util.Collections.emptySet());
        for (String pkg : new ArrayList<>(locked)) {
            String appLabel = Tiles.name(this, pkg);
            row("🔒  " + appLabel, "Locked. Press OK to unlock (needs PIN)", () -> checkPin("PIN", () -> {
                java.util.Set<String> s = new java.util.HashSet<>(Prefs.sp(this).getStringSet("locked", java.util.Collections.emptySet()));
                s.remove(pkg);
                Prefs.sp(this).edit().putStringSet("locked", s).apply();
                Prefs.bump(this);
                toast(appLabel + " unlocked");
                render();
            }));
        }
        if (hasPin) row("Remove PIN", "Unlocks every app", () -> checkPin("PIN", () -> {
            Prefs.sp(this).edit().remove("pin").remove("locked").apply();
            Prefs.bump(this);
            toast("PIN removed");
            render();
        }));

        section("Phone remote");
        row("Use your phone as a remote", !PhoneRemote.enabled(this) ? "Off" : Prefs.button(this, "qr") ? "On  ·  scan the QR code on the home screen" : "On  ·  its QR code is hidden under Appearance › Buttons",
                () -> Prefs.put(this, "phoneRemote", !PhoneRemote.enabled(this)));
        if (PhoneRemote.enabled(this)) row("Allow button presses", TvKeys.ready() ? "On" : "Off  ·  press OK, then turn on \"DepthLauncher: phone remote\"", () -> {
            try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch (RuntimeException e) { toast("Open the TV's Settings › Accessibility"); }
        });
        if (PhoneRemote.enabled(this)) row("Make a new code", "Phones that scanned the old one stop working until they scan again", () -> {
            PhoneRemote.newToken(this);
            Prefs.bump(this);
            toast("New QR code on the home screen");
        });

        section("Remote");
        info("Number keys 1–9 on the remote open dock apps 1–9. The Menu key opens Inputs. Hold OK on the Settings pill to open this screen.");

        section("Updates");
        row("Check for updates", "Version " + Updates.current(this) + (Updates.status.isEmpty() ? "" : "  ·  " + Updates.status), () -> Updates.check(this, updated));
        if (Updates.found != null) {
            row("Install version " + Updates.found.version, Updates.busy ? "Downloading…" : "Downloads it from GitHub; the TV asks before installing", () -> {
                if (Updates.allowed(this)) { Updates.install(this, updated); return; }
                toast("Allow DepthLauncher to install apps, then come back and press this again");
                try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:" + getPackageName()))); }
                catch (RuntimeException e) { toast("Find it in the TV's settings, under Security: Unknown sources"); }
            });
            if (!Updates.found.notes.isEmpty()) info(Updates.found.notes);
        }

        section("Sync between TVs");
        row("Keep settings the same on all TVs", LanSync.enabled(this) ? "On" : "Off", () -> {
            Prefs.sp(this).edit().putBoolean("syncOn", !LanSync.enabled(this)).commit();
            if (LanSync.enabled(this)) { LanSync.start(this); LanSync.syncSoon(300); }
            render();
        });
        if (LanSync.enabled(this)) {
            java.util.Set<String> peers = LanSync.peers(this);
            info((peers.isEmpty() ? "No other TV found yet." : "Other TVs: " + android.text.TextUtils.join(", ", peers)) + "  ·  "
                    + LanSync.status + (LanSync.lastSync > 0 ? "  ·  last synced "
                    + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(LanSync.lastSync)) : ""));
            row("Sync code", LanSync.code(this) + "  ·  enter the same code on your other TVs. Press OK to change it", () ->
                    ask("Sync code from your other TV", LanSync.code(this), v -> {
                        if (!LanSync.setCode(this, v)) toast("A code has 12 letters and numbers");
                        else LanSync.syncSoon(500);
                    }));
            info("Settings, dock and hidden apps follow the TV you last changed. "
                    + "Wallpaper position, recently watched, the sleep timer and downloads stay per TV.");
            row("Sync now", "Send this TV's changes and fetch the others'", () -> {
                LanSync.syncSoon(0);
                toast("Syncing…");
                list.postDelayed(this::render, 2500);
            });
            if (!peers.isEmpty()) row("Forget other TVs", "Find them again on the network", () -> { LanSync.forget(this); render(); });
        }

        section("Backup");
        row("Back up settings", "Saves to " + Backup.file(this).getAbsolutePath(), () -> {
            try { Backup.save(this); toast("Saved. Copy it to a computer: it is deleted if you uninstall DepthLauncher"); }
            catch (Exception e) { toast("Backup failed: " + e.getMessage()); }
        });
        row("Restore settings", Backup.file(this).exists() ? "From the saved backup file" : "No backup file yet", () -> {
            try {
                if (Backup.restore(this)) toast("Settings restored");
                else toast("No backup file yet");
            } catch (Exception e) { toast("Restore failed: " + e.getMessage()); }
        });

        section("Folders");
        for (Folders.Folder fo : Folders.all(this)) {
            row(fo.name, fo.apps.size() + (fo.apps.size() == 1 ? " app" : " apps") + "  ·  press OK to remove the folder and put its apps back", () -> {
                Folders.remove(this, fo.key());
                toast(fo.name + " removed");
            });
        }
        info("Hold OK on an app on the home screen and choose Move to folder. Hold OK on a folder to rename it or add it to the dock.");

        section("Hidden apps");
        List<String> hidden = new ArrayList<>(Prefs.userHidden(this));
        Collections.sort(hidden);
        if (hidden.isEmpty()) info("No hidden apps. Long-press an app on the home screen to hide it.");
        for (String pkg : hidden) {
            String appLabel = Tiles.name(this, pkg);
            row(appLabel, "Hidden. Press OK to show it again", () -> {
                Prefs.setHidden(this, pkg, false);
                toast(appLabel + " is back");
            });
        }

        if (page.preview) preview.refresh();

        boolean opening = firstRender;
        firstRender = false;

        // Put focus back where it was: on the same row, or on the open category's pill.
        int up = pills.get(cat).getId();
        for (int r = 0; r < rows.size(); r++) {
            View v = rows.get(r);
            v.setNextFocusUpId(r == 0 ? up : rows.get(r - 1).getId());
            v.setNextFocusDownId(rows.get(Math.min(rows.size() - 1, r + 1)).getId());
            v.setNextFocusLeftId(v.getId());
            v.setNextFocusRightId(v.getId());
        }
        for (int k = 0; k < pills.size(); k++) {
            TextView p = pills.get(k);
            p.setNextFocusUpId(p.getId());
            p.setNextFocusDownId(rows.isEmpty() ? p.getId() : rows.get(0).getId());
            p.setNextFocusLeftId(pills.get(Math.max(0, k - 1)).getId());
            p.setNextFocusRightId(pills.get(Math.min(pills.size() - 1, k + 1)).getId());
        }
        list.colours(Prefs.accent(this), Prefs.gradientFocus(this), 0);
        if (inList && !rows.isEmpty()) rows.get(Math.max(0, Math.min(focusIndex, rows.size() - 1))).requestFocus();
        else pills.get(cat).requestFocus();
        rendering = false;
        stylePills();
        if (opening) enterPage(0);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        Prefs.bump(this); // reload wallpapers on the home screen
        render();
    }

    private void newPin() {
        pinDialog("New PIN (4+ digits)", p -> {
            if (p.length() < 4) { toast("Use at least 4 digits"); return; }
            Prefs.sp(this).edit().putString("pin", p).apply();
            Prefs.bump(this);
            toast("PIN saved");
            render();
        });
    }

    private void checkPin(String title, Action ok) {
        pinDialog(title, p -> {
            if (p.equals(Prefs.str(this, "pin", ""))) ok.run();
            else toast("Wrong PIN");
        });
    }

    private void pinDialog(String title, Done done) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setGravity(Gravity.CENTER);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(e);
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title).setView(wrap)
                .setPositiveButton("OK", (dlg, w) -> done.accept(e.getText().toString()))
                .setNegativeButton("Cancel", null).create();
        e.setOnEditorActionListener((tv, a, ev) -> {
            if (a == EditorInfo.IME_ACTION_DONE) { d.dismiss(); done.accept(e.getText().toString()); return true; }
            return false;
        });
        d.show();
        e.requestFocus();
    }

    private void setCity(String city) {
        if (city.isEmpty()) return;
        toast("Looking up " + city + "…");
        new Thread(() -> {
            String[] r = null;
            try { r = Weather.geocode(city); } catch (Exception ignored) { }
            String[] res = r;
            runOnUiThread(() -> {
                if (res == null) { toast("Couldn't find \"" + city + "\". Check the spelling or the connection."); return; }
                Prefs.sp(this).edit()
                        .putString("wxCity", res[0])
                        .putFloat("wxLat", Float.parseFloat(res[1]))
                        .putFloat("wxLon", Float.parseFloat(res[2]))
                        .putBoolean("wxOn", true)
                        .remove("wxTime")
                        .apply();
                Prefs.bump(this);
                toast("Weather set to " + res[0]);
                render();
            });
        }).start();
    }

    private boolean listenerGranted() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        return nm != null && nm.isNotificationListenerAccessGranted(new ComponentName(this, MediaListener.class));
    }

    // ---------------------------------------------------------------- building blocks

    private boolean artBusy;

    /** Pick a new set of online photos and start downloading; the home screen carries on when you go back. */
    private void newOnline() {
        OnlinePhotos.invalidate(this);
        OnlinePhotos.retryNow();
        Prefs.bump(this);
        render();
        fetchOnline();
    }

    private boolean resumed, fetching, photoBusy;

    @Override
    protected void onPause() { resumed = false; super.onPause(); }

    private boolean online() { return OnlinePhotos.SOURCE.equals(Prefs.str(this, "wallSource", "builtin")); }

    /** Download online photos one by one while this page is open. */
    private void fetchOnline() {
        if (fetching || !resumed || !online()) return;
        fetching = true;
        android.content.Context ac = getApplicationContext();
        new Thread(() -> {
            boolean added = OnlinePhotos.sync(ac);
            runOnUiThread(() -> {
                fetching = false;
                if (isDestroyed() || !online()) return;
                String now = Frost.shown;
                // First picture of a new source or kind: show it straight away.
                if (added && !Depth.only(this) && (now == null || !MainActivity.wallpaperList(this, OnlinePhotos.SOURCE).contains(now))) showPhoto(false);
                if (resumed && CATS[cat].sections.contains("Wallpaper")) render(); // the number of photos
                if (added) fetchOnline();
            });
        }).start();
    }

    /** Back from the depth effect photos: the one in the preview may be excluded or gone. */
    @Override
    protected void onActivityResult(int code, int result, android.content.Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 71 && result == RESULT_OK && Depth.only(this)) showPhoto(false);
    }

    /** Put a photo in the preview, and make it the one the home screen shows. {@code next}: move on by one. */
    private void showPhoto(boolean next) {
        if (photoBusy) return;
        photoBusy = true;
        android.content.Context ac = getApplicationContext();
        String src = Prefs.str(this, "wallSource", "builtin");
        new Thread(() -> {
            List<String> only = Depth.only(ac) ? Depth.saved(ac, src) : new ArrayList<>();
            List<String> l = only.isEmpty() ? MainActivity.wallpaperList(ac, src) : only;
            boolean art = only.isEmpty() && "art".equals(src) && !l.isEmpty() && l.get(0).startsWith("file:");
            int at = -1, size = l.size();
            android.graphics.Bitmap bm = null;
            if (size > 0) {
                int cur = l.indexOf(Frost.shown);
                if (art) at = !next ? size - 1 : cur == 0 && size > 1 ? 1 : 0; // never shown first, most recent last
                else at = next ? (cur + 1) % size : Math.floorMod(Prefs.integer(ac, "wallIndex", 0), size);
                bm = MainActivity.decode(ac, l.get(at), 960);
            }
            if (bm != null) {
                Frost.update(bm);
                Frost.shown = l.get(at);
                Depth.shown = Depth.enabled(ac) ? Depth.load(ac, l.get(at)) : null;
                if (art) ArtWallpaper.markShown(ac, new java.io.File(l.get(at).substring(5)));
            }
            int index = at;
            boolean ok = bm != null;
            runOnUiThread(() -> {
                photoBusy = false;
                if (ok) Prefs.put(ac, "wallIndex", index);
                if (isDestroyed()) return;
                if (!ok) toast("That picture couldn't be opened");
                else if (next && size == 1) toast("There's only one picture right now");
                preview.refresh();
            });
        }).start();
    }

    /** The update check has something new to say. */
    private final Runnable updated = () -> { if (!isDestroyed() && resumed) render(); };

    private void section(String name) {
        shown = CATS[cat].sections.contains(name);
        if (!shown || CATS[cat].sections.size() == 1) return; // a page of one section needs no heading
        TextView t = text(11, "sans-serif-medium", 0x80FFFFFF);
        t.setText(name.toUpperCase());
        t.setLetterSpacing(0.22f);
        list.addView(t, llp(-1, -2, dp(16), list.getChildCount() == 0 ? dp(8) : dp(22), 0, dp(6)));
    }

    private void info(String s) {
        if (!shown) return;
        TextView t = text(13, "sans-serif", 0x80FFFFFF);
        t.setText(s);
        list.addView(t, llp(-1, -2, dp(16), dp(4), dp(16), dp(4)));
    }

    private void row(String title, String value, Action onClick) {
        if (!shown) return;
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setFocusable(true);
        r.setClickable(true);
        r.setId(View.generateViewId());
        r.setPadding(dp(16), dp(10), dp(16), dp(10));
        TextView t = text(15, "sans-serif", Color.WHITE);
        t.setText(title);
        TextView v = text(12, "sans-serif", 0x99FFFFFF);
        v.setText(value);
        r.addView(t);
        r.addView(v, llp(-1, -2, 0, dp(2), 0, 0));
        // A value you just changed slides into place.
        String was = lastValues.put(CATS[cat].pill + "/" + title, value);
        if (was != null && !was.equals(value) && dur(100) > 0) {
            v.setAlpha(0f);
            v.setTranslationY(dp(7));
            v.animate().alpha(1f).translationY(0).setDuration(dur(240))
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();
        }
        int index = rows.size();
        boolean grad = Prefs.gradientFocus(this);
        r.setOnFocusChangeListener((view, has) -> {
            if (has) list.to(r, true, rendering ? 0 : dur(200));
            else if (!rendering) list.post(() -> { if (list.getFocusedChild() == null) list.leave(dur(160)); });
            t.setTextColor(has ? (grad ? Color.WHITE : 0xFF111111) : Color.WHITE);
            v.setTextColor(has ? (grad ? 0xCCFFFFFF : 0xB3111111) : 0x99FFFFFF);
            if (has) {
                focusIndex = index;
                inList = true;
                if (index == 0) scroller.post(() -> { if (r.isFocused()) scroller.smoothScrollTo(0, 0); }); // keep the heading in view
                else scroller.post(() -> { // the last row also brings any note below it into view
                    if (r.isFocused() && index == rows.size() - 1) scroller.smoothScrollTo(0, list.getHeight());
                });
                if (!rendering) stylePills();
            }
        });
        r.setOnClickListener(x -> { onClick.run(); render(); });
        list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        rows.add(r);
    }

    interface Done { void accept(String s); }

    private void ask(String title, String current, Done done) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setText(current);
        e.setSelection(current.length());
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(e);
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton("Save", (dlg, w) -> { done.accept(e.getText().toString().trim()); render(); })
                .setNegativeButton("Cancel", null)
                .create();
        e.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_UP)) {
                d.dismiss();
                done.accept(e.getText().toString().trim());
                render();
                return true;
            }
            return false;
        });
        d.show();
        e.requestFocus();
    }

    /** A pick-one list (instead of cycling) for choices where passing through an option has side effects. */
    private void choose(String title, String[] keys, String[] names, String current, Done picked) {
        int checked = 0;
        for (int k = 0; k < keys.length; k++) if (keys[k].equals(current)) checked = k;
        // Which setting this list changes, so the preview can show the option you're hovering over.
        String key = "Layout style".equals(title) ? "layout" : "Tile style".equals(title) ? "tileStyle"
                : "Clock face".equals(title) ? "clockFace" : "Weather effects".equals(title) ? "fx"
                : "Clock effect".equals(title) ? Shimmer.PREF : null;
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(names, checked, (dlg, which) -> { dlg.dismiss(); picked.accept(keys[which]); })
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnDismissListener(x -> {
            if (preview == null) return;
            preview.clearOverrides();
            if (Shimmer.PREF.equals(key)) preview.playShimmer(Prefs.str(this, Shimmer.PREF, Shimmer.KEYS[0]), 4000);
        });
        d.show();
        // Open on the right and without dimming, so the live preview on the left stays visible.
        android.view.Window w = d.getWindow();
        if (w != null) {
            android.view.WindowManager.LayoutParams wp = w.getAttributes();
            wp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            wp.x = dp(40);
            wp.width = dp(440);
            w.setAttributes(wp);
            w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        if (key != null && preview != null) {
            d.getListView().setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(android.widget.AdapterView<?> parent, View v, int pos, long id) {
                    if (key.equals(Shimmer.PREF)) preview.playShimmer(keys[pos], 60_000);
                    else preview.override(key, keys[pos]);
                }
                @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
            });
        }
    }

    private static String onOff(boolean b) { return b ? "On" : "Off"; }

    private static String label(String[] keys, String[] names, String key) {
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(key)) return names[i];
        return names[0];
    }

    private static String next(String[] keys, String key) {
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(key)) return keys[(i + 1) % keys.length];
        return keys[0];
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private TextView text(float sp, String family, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create(family, Typeface.NORMAL));
        t.setTextColor(color);
        return t;
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static LinearLayout.LayoutParams llp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }
}
