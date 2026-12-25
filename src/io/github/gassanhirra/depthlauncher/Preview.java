package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live miniature of the home screen for the Customize page. It reads the same settings as the home
 * screen (plus temporary overrides while you hover over a choice) and draws a scaled copy: the
 * wallpaper, glow, weather effects, clock face, top-bar buttons and the dock in the chosen layout,
 * tile style, theme, frost and focus colour. Coordinates are in a 960×540 "home screen" space.
 */
final class Preview extends FrameLayout {

    private final Map<String, String> overrides = new HashMap<>();
    private final List<Tile> tiles = new ArrayList<>();
    private Bitmap fallback;
    private String looked;
    private final Back back;
    private final Front front;
    private final WeatherFx fx;
    private final Path clip = new Path();

    static final class Tile { String label; Drawable banner, icon; int color; }

    Preview(Context c) {
        super(c);
        back = new Back(c);
        fx = new WeatherFx(c);
        front = new Front(c);
        addView(back, new LayoutParams(-1, -1));
        addView(fx, new LayoutParams(-1, -1));
        addView(front, new LayoutParams(-1, -1));
        setWillNotDraw(false);
        loadTiles();
        refresh();
    }

    // ---------------------------------------------------------------- state

    void override(String key, String value) {
        if (key == null) return;
        if (value == null) overrides.remove(key); else overrides.put(key, value);
        refresh();
    }

    void clearOverrides() { overrides.clear(); refresh(); }

    // The clock's shimmer, played for as long as you're choosing one and a little after.
    private Shimmer shimmer;
    private long demoFrom, demoUntil;
    private final Runnable demoStep = new Runnable() {
        @Override public void run() {
            if (shimmer == null) return;
            if (SystemClock.uptimeMillis() > demoUntil) shimmer = null;
            else postDelayed(this, shimmer.every());
            back.invalidate();
        }
    };

    void playShimmer(String style, long ms) {
        removeCallbacks(demoStep);
        shimmer = "off".equals(style) || "off".equals(get("anim", "full")) ? null : new Shimmer(getContext(), style);
        demoFrom = SystemClock.uptimeMillis();
        demoUntil = demoFrom + ms;
        back.invalidate();
        if (shimmer != null) post(demoStep);
    }

    private String get(String key, String def) {
        String o = overrides.get(key);
        if (o != null) return o;
        SharedPreferences sp = Prefs.sp(getContext());
        Object v = sp.getAll().get(key);
        return v == null ? def : String.valueOf(v);
    }

    private boolean bool(String key, boolean def) { return Boolean.parseBoolean(get(key, String.valueOf(def))); }

    private int integer(String key, int def) {
        try { return Integer.parseInt(get(key, String.valueOf(def))); } catch (NumberFormatException e) { return def; }
    }

    void refresh() {
        String anim = get("anim", "full");
        String mode = "off".equals(anim) ? "off" : get("fx", "off");
        if ("auto".equals(mode)) {
            SharedPreferences sp = Prefs.sp(getContext());
            int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            mode = WeatherFx.forWeather(sp.getInt("wxCode", 0), h < 6 || h >= 19, sp.getBoolean("wxOn", false) && sp.contains("wxCode"));
        }
        fx.setReduced(!"full".equals(anim));
        fx.setMode(mode);
        // The effect may just have been turned on: fetch the photo's outline, once per photo.
        String src = Frost.shown;
        if (centred() && bool("depth", true) && src != null && !src.equals(looked) && (Depth.shown == null || !src.equals(Depth.shown.src))) {
            looked = src;
            new Thread(() -> {
                Depth.Look l = Depth.load(getContext(), src);
                if (l != null && src.equals(Frost.shown)) { Depth.shown = l; back.postInvalidate(); }
            }).start();
        }
        back.invalidate();
        front.invalidate();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); fx.setRunning(true); }
    @Override protected void onDetachedFromWindow() { fx.setRunning(false); removeCallbacks(demoStep); shimmer = null; super.onDetachedFromWindow(); }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        fx.setScale(w / (float) getResources().getDisplayMetrics().widthPixels);
        clip.reset();
        float r = 14 * getResources().getDisplayMetrics().density;
        clip.addRoundRect(new RectF(0, 0, w, h), r, r, Path.Direction.CW);
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        int save = c.save();
        c.clipPath(clip);
        super.dispatchDraw(c);
        c.restoreToCount(save);
    }

    /** The dock apps' art, as the home screen shows them. */
    private void loadTiles() {
        PackageManager pm = getContext().getPackageManager();
        for (String pkg : Prefs.dock(getContext())) {
            if (tiles.size() >= 6 || pkg.startsWith("input:")) continue;
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setPackage(pkg);
            List<ResolveInfo> r = pm.queryIntentActivities(q, 0);
            if (r.isEmpty()) continue;
            ActivityInfo ai = r.get(0).activityInfo;
            Tile t = new Tile();
            t.label = Tiles.name(getContext(), pkg, r.get(0).loadLabel(pm));
            t.banner = ai.loadBanner(pm);
            if (t.banner == null) t.banner = ai.applicationInfo.loadBanner(pm);
            t.icon = r.get(0).loadIcon(pm);
            t.color = average(t.banner != null ? t.banner : t.icon);
            if (Tiles.ICON.equals(Tiles.art(getContext(), pkg))) t.banner = null;
            Drawable mine = Tiles.picture(getContext(), pkg, t.label, t.color);
            if (mine != null) t.banner = mine;
            tiles.add(t);
        }
    }

    private static int average(Drawable d) {
        try {
            Bitmap b = Bitmap.createBitmap(12, 7, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, 12, 7);
            d.draw(new Canvas(b));
            float[] hsv = new float[3];
            double r = 0, g = 0, bl = 0, w = 0;
            for (int y = 0; y < 7; y++) for (int x = 0; x < 12; x++) {
                int p = b.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                double k = 0.05 + hsv[1] * hsv[2];
                r += Color.red(p) * k; g += Color.green(p) * k; bl += Color.blue(p) * k; w += k;
            }
            if (w == 0) return 0xFF3A3A3A;
            Color.colorToHSV(Color.rgb((int) (r / w), (int) (g / w), (int) (bl / w)), hsv);
            if (hsv[1] > 0.12f) { hsv[1] = Math.max(hsv[1], 0.75f); hsv[2] = 0.85f; } else { hsv[1] = 0; hsv[2] = 0.45f; }
            return Color.HSVToColor(hsv);
        } catch (RuntimeException e) {
            return 0xFF3A3A3A;
        }
    }

    private Bitmap wallpaper() {
        if (Frost.preview != null) return Frost.preview;
        if (fallback == null) {
            try {
                String[] a = getContext().getAssets().list("wallpapers");
                if (a != null && a.length > 0) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = 4;
                    try (java.io.InputStream in = getContext().getAssets().open("wallpapers/" + a[0])) {
                        fallback = BitmapFactory.decodeStream(in, null, o);
                    }
                }
            } catch (Exception ignored) { }
        }
        return fallback;
    }

    private boolean centred() {
        return "center".equals(get("clockPlace", "center")) && !"list".equals(get("layout", "hero"))
                && !"hidden".equals(get("clockStyle", "standard"));
    }

    private boolean light() { return "light".equals(get("theme", "dark")); }

    private int accentIndex() { return integer("accent", 0); }

    private int accentColor() {
        int i = accentIndex();
        return Prefs.ACCENT_COLORS[Math.max(0, Math.min(Prefs.ACCENT_COLORS.length - 1, i))];
    }

    private boolean gradient() { int i = accentIndex(); return i == Prefs.GRADIENT_INDEX || i == Prefs.WALLPAPER_INDEX; }

    private boolean wallColours() { return accentIndex() == Prefs.WALLPAPER_INDEX; }

    private int glowColor() {
        if (wallColours()) return Frost.palette[0];
        return tiles.isEmpty() ? 0xFF6A5ACD : tiles.get(0).color;
    }

    // ---------------------------------------------------------------- background: photo, scrim, glow

    private final class Back extends View {
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

        Back(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            c.drawColor(Color.BLACK);
            if (!"dark".equals(get("wall", "rotate10"))) {
                Bitmap bm = wallpaper();
                if (bm != null) drawCrop(c, bm, w, h, p);
            }
            p.setShader(new LinearGradient(0, 0, 0, h, DepthClock.SHADE, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            if (centred()) {
                boolean demo = shimmer != null;
                Depth.Look l = bool("depth", true) && !"dark".equals(get("wall", "rotate10")) ? Depth.shown : null;
                if (l != null && !l.src.equals(Frost.shown)) l = null;
                Calendar now = Calendar.getInstance();
                String fmt = get("clock", "system");
                boolean is24 = "24".equals(fmt) || ("system".equals(fmt) && android.text.format.DateFormat.is24HourFormat(getContext()));
                DepthClock.draw(c, getContext(), new SimpleDateFormat(is24 ? "H:mm" : "h:mm", Locale.getDefault()).format(now.getTime()),
                        "minimal".equals(get("clockStyle", "standard")) ? "" : new SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(now.getTime()),
                        demo ? null : l, demo ? shimmer : null, (SystemClock.uptimeMillis() - demoFrom) / 1000f, w);
            }
            String layout = get("layout", "hero");
            float cx = w * ("list".equals(layout) ? 0.2f : "hero".equals(layout) && !bool("dockMid", true) ? 0.3f : 0.5f);
            float cy = h * ("list".equals(layout) ? 0.68f : 0.82f);
            int g = glowColor();
            p.setShader(new RadialGradient(cx, cy, w * 0.62f, new int[]{withAlpha(g, 0.5f), withAlpha(g, 0.14f), 0},
                    null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
        }
    }

    /** Draw a bitmap "centre crop" into w×h. */
    static void drawCrop(Canvas c, Bitmap bm, int w, int h, Paint p) {
        Matrix m = new Matrix();
        float s = Math.max(w / (float) bm.getWidth(), h / (float) bm.getHeight());
        m.setScale(s, s);
        m.postTranslate((w - bm.getWidth() * s) / 2f, (h - bm.getHeight() * s) / 2f);
        c.drawBitmap(bm, m, p);
    }

    // ---------------------------------------------------------------- foreground: header, pills, dock

    private final class Front extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG),
                stroke = new Paint(Paint.ANTI_ALIAS_FLAG), bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private float s;

        Front(Context c) {
            super(c);
            stroke.setStyle(Paint.Style.STROKE);
        }

        private float u(float v) { return v * s; }

        @Override
        protected void onDraw(Canvas c) {
            s = getWidth() / 960f;
            drawHeader(c);
            drawPills(c);
            String layout = get("layout", "hero");
            if ("list".equals(layout)) drawList(c);
            else drawDock(c, "hero".equals(layout));
        }

        // ---- frosted / plain panel
        private void panel(Canvas c, RectF r, float radius, int color, boolean oval) {
            Path path = new Path();
            if (oval) path.addOval(r, Path.Direction.CW); else path.addRoundRect(r, radius, radius, Path.Direction.CW);
            if (bool("frost", true) && Frost.blurred != null && !"dark".equals(get("wall", "rotate10"))) {
                int save = c.save();
                c.clipPath(path);
                drawCrop(c, Frost.blurred, getWidth(), getHeight(), bmp);
                c.restoreToCount(save);
            }
            fill.setShader(null);
            fill.setColor(color);
            c.drawPath(path, fill);
        }

        private Typeface tf(String family) { return Typeface.create(family, Typeface.NORMAL); }

        private void label(Canvas c, String t, float x, float y, float size, int color, String family, float spacing) {
            text.setTypeface(tf(family));
            text.setTextSize(u(size));
            text.setColor(color);
            text.setLetterSpacing(spacing);
            text.setShadowLayer(u(6), 0, u(1), 0x99000000);
            c.drawText(t, x, y, text);
            text.setShadowLayer(0, 0, 0, 0);
        }

        private void drawHeader(Canvas c) {
            String style = get("clockStyle", "standard");
            if ("hidden".equals(style)) { drawWeather(c, u(48), u(60)); return; }
            boolean large = "large".equals(style), minimal = "minimal".equals(style);
            Calendar now = Calendar.getInstance();
            String fmt = get("clock", "system");
            boolean is24 = "24".equals(fmt) || ("system".equals(fmt) && android.text.format.DateFormat.is24HourFormat(getContext()));
            boolean secs = bool("clockSeconds", false);
            float x = u(48), y = u(36);
            if (!minimal) {
                int hr = now.get(Calendar.HOUR_OF_DAY);
                String hello = hr < 5 ? "GOOD NIGHT" : hr < 12 ? "GOOD MORNING" : hr < 17 ? "GOOD AFTERNOON" : "GOOD EVENING";
                String name = get("name", "").trim();
                label(c, name.isEmpty() ? hello : hello + ", " + name.toUpperCase(Locale.getDefault()), x, y + u(10), 10, 0xB3FFFFFF, "sans-serif-medium", 0.25f);
                y += u(16);
            }
            if (centred()) { drawWeather(c, x, y + u(8)); return; }
            String face = get("clockFace", "digital");
            float clockH;
            if ("analog".equals(face)) {
                float d = u(large ? 170 : 118);
                drawAnalog(c, x + d / 2, y + u(6) + d / 2, d / 2 - u(3), now, secs);
                clockH = d + u(10);
            } else if ("flip".equals(face)) {
                String digits = new SimpleDateFormat((is24 ? "HH" : "hh") + "mm" + (secs ? "ss" : ""), Locale.getDefault()).format(now.getTime());
                clockH = drawFlip(c, x, y + u(6), digits, large, is24 ? "" : (now.get(Calendar.HOUR_OF_DAY) < 12 ? "AM" : "PM"));
            } else {
                float size = large ? 88 : 54;
                String t = new SimpleDateFormat((is24 ? "H:mm" : "h:mm") + (secs ? ":ss" : ""), Locale.getDefault()).format(now.getTime());
                label(c, t, x - u(2), y + u(size * 0.82f), size, Color.WHITE, "sans-serif-thin", 0);
                if (!is24) {
                    float tw = text.measureText(t);
                    label(c, now.get(Calendar.HOUR_OF_DAY) < 12 ? "AM" : "PM", x + tw + u(4), y + u(size * 0.82f), large ? 16 : 12, 0xCCFFFFFF, "sans-serif-light", 0);
                }
                clockH = u(size * 0.95f);
            }
            y += clockH;
            if (!minimal) {
                String date = new SimpleDateFormat("EEEE  d MMMM", Locale.getDefault()).format(now.getTime()).toUpperCase(Locale.getDefault());
                label(c, date, x, y + u(10), 10, 0x99FFFFFF, "sans-serif-medium", 0.22f);
                y += u(16);
            }
            drawWeather(c, x, y + u(8));
        }

        private void drawWeather(Canvas c, float x, float y) {
            SharedPreferences sp = Prefs.sp(getContext());
            if (!sp.getBoolean("wxOn", false) || !sp.contains("wxTemp")) return;
            int code = sp.getInt("wxCode", 0);
            String city = sp.getString("wxCity", "");
            int comma = city.indexOf(',');
            if (comma > 0) city = city.substring(0, comma);
            String desc = Weather.describe(code);
            label(c, Weather.glyph(code, false) + "  " + Math.round(sp.getFloat("wxTemp", 0)) + "°"
                    + (desc.isEmpty() ? "" : "  " + desc) + (city.isEmpty() ? "" : "  ·  " + city), x, y + u(10), 12, 0xE6FFFFFF, "sans-serif-light", 0);
        }

        private float drawFlip(Canvas c, float x, float y, String digits, boolean large, String ampm) {
            float w = u(large ? 58 : 40), h = u(large ? 82 : 56), gap = u(4);
            for (int i = 0; i < digits.length(); i++) {
                if (i == 2 || i == 4) { label(c, ":", x + u(2), y + h * 0.72f, large ? 44 : 30, 0xCCFFFFFF, "sans-serif-light", 0); x += u(12); }
                RectF r = new RectF(x, y, x + w, y + h);
                fill.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0xE62C2C30, 0xE61A1A1D, Shader.TileMode.CLAMP));
                c.drawRoundRect(r, u(8), u(8), fill);
                fill.setShader(null);
                text.setTypeface(tf("sans-serif-light"));
                text.setTextSize(u(large ? 54 : 38));
                text.setColor(Color.WHITE);
                text.setLetterSpacing(0);
                String d = String.valueOf(digits.charAt(i));
                c.drawText(d, r.centerX() - text.measureText(d) / 2, r.centerY() + text.getTextSize() * 0.36f, text);
                fill.setColor(0x99000000);
                c.drawRect(r.left, r.centerY() - u(0.75f), r.right, r.centerY() + u(0.75f), fill);
                x += w + gap;
            }
            if (!ampm.isEmpty()) label(c, ampm, x + u(4), y + h - u(6), large ? 16 : 12, 0xCCFFFFFF, "sans-serif-light", 0);
            return h + u(10);
        }

        private void drawAnalog(Canvas c, float cx, float cy, float r, Calendar now, boolean secs) {
            fill.setColor(0x40000000);
            c.drawCircle(cx, cy, r, fill);
            stroke.setStrokeWidth(u(1.5f));
            stroke.setColor(0x80FFFFFF);
            stroke.setShader(null);
            c.drawCircle(cx, cy, r, stroke);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 12; i++) {
                double a = Math.toRadians(i * 30);
                float in = i % 3 == 0 ? r * 0.8f : r * 0.87f;
                stroke.setStrokeWidth(u(i % 3 == 0 ? 2.6f : 1.6f));
                stroke.setColor(0xCCFFFFFF);
                c.drawLine(cx + (float) Math.sin(a) * in, cy - (float) Math.cos(a) * in,
                        cx + (float) Math.sin(a) * r * 0.93f, cy - (float) Math.cos(a) * r * 0.93f, stroke);
            }
            float sec = now.get(Calendar.SECOND), m = now.get(Calendar.MINUTE) + sec / 60f, h = now.get(Calendar.HOUR) + m / 60f;
            hand(c, cx, cy, h * 30f, r * 0.52f, u(4.2f), Color.WHITE);
            hand(c, cx, cy, m * 6f, r * 0.76f, u(2.8f), Color.WHITE);
            if (secs) hand(c, cx, cy, sec * 6f, r * 0.85f, u(1.4f), 0xFFFF9F43);
            fill.setColor(Color.WHITE);
            c.drawCircle(cx, cy, u(3.5f), fill);
        }

        private void hand(Canvas c, float cx, float cy, float deg, float len, float w, int color) {
            double a = Math.toRadians(deg);
            stroke.setStrokeWidth(w);
            stroke.setColor(color);
            c.drawLine(cx, cy, cx + (float) Math.sin(a) * len, cy - (float) Math.cos(a) * len, stroke);
        }

        private void drawPills(Canvas c) {
            boolean light = light();
            int[] icons = {R.drawable.ic_pill_qr, R.drawable.ic_pill_inputs, R.drawable.ic_pill_wifi, R.drawable.ic_pill_nextwall, R.drawable.ic_pill_screensaver,
                    R.drawable.ic_pill_timer, R.drawable.ic_pill_settings, R.drawable.ic_pill_customize};
            float r = u(18), x = u(960 - 48) - r, y = u(36) + r;
            for (int i = icons.length - 1; i >= 0; i--) {
                if (!Prefs.button(getContext(), Prefs.BUTTONS[i][0]) || (i == 0 && !PhoneRemote.enabled(getContext()))) continue;
                RectF rr = new RectF(x - r, y - r, x + r, y + r);
                panel(c, rr, r, light ? 0xBFFFFFFF : 0x66000000, true);
                stroke.setShader(null);
                stroke.setStrokeWidth(Math.max(1, u(1)));
                stroke.setColor(light ? 0x66FFFFFF : 0x33FFFFFF);
                c.drawOval(rr, stroke);
                Drawable d = getContext().getDrawable(icons[i]).mutate();
                d.setTint(light ? 0xFF1A1A1A : 0xE6FFFFFF);
                int is = Math.round(u(18));
                d.setBounds(Math.round(x - is / 2f), Math.round(y - is / 2f), Math.round(x + is / 2f), Math.round(y + is / 2f));
                d.draw(c);
                x -= 2 * r + u(10);
            }
        }

        /** Focus ring paint: solid accent, or a gradient from the app/wallpaper colours. */
        private void ringPaint(RectF r, int appColor) {
            stroke.setStrokeWidth(u(3));
            if (gradient()) {
                int[] g = wallColours() ? Prefs.gradientFor(Frost.palette[0], Frost.palette[1]) : Prefs.gradientFor(appColor);
                stroke.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, new int[]{g[0], g[1], g[2], g[0]}, null, Shader.TileMode.CLAMP));
            } else {
                stroke.setShader(null);
                stroke.setColor(withAlpha(accentColor(), 0.9f));
            }
        }

        private void drawTile(Canvas c, RectF r, Tile t, String style, boolean focused, boolean label) {
            boolean circle = "circle".equals(style), poster = "poster".equals(style), glass = "glass".equals(style);
            float rad = circle ? r.width() / 2f : u(poster ? 14 : 10);
            Path p = new Path();
            if (circle) p.addOval(r, Path.Direction.CW); else p.addRoundRect(r, rad, rad, Path.Direction.CW);
            int save = c.save();
            c.clipPath(p);
            if (circle || poster) {
                fill.setShader(new LinearGradient(0, r.top, 0, r.bottom, darken(t.color, 0.75f), darken(t.color, 0.28f), Shader.TileMode.CLAMP));
                c.drawRect(r, fill);
                fill.setShader(null);
            } else {
                fill.setColor(t.banner != null ? 0xFF1C1C1E : darken(t.color, 0.45f));
                c.drawRect(r, fill);
            }
            Drawable art = circle && t.icon != null ? t.icon : t.banner != null ? t.banner : t.icon;
            if (art != null) {
                RectF a;
                if (circle) a = inset(r, r.width() * 0.22f);
                else if (poster) {
                    float bw = r.width() - u(16), bh = bw * 9f / 16f;
                    a = new RectF(r.left + u(8), r.centerY() - bh / 2 - u(10), r.right - u(8), r.centerY() + bh / 2 - u(10));
                } else if (t.banner != null) a = new RectF(r);
                else a = inset(r, r.height() * 0.15f);
                art.setBounds(Math.round(a.left), Math.round(a.top), Math.round(a.right), Math.round(a.bottom));
                art.draw(c);
            }
            if (poster) {
                text.setTypeface(tf("sans-serif-medium"));
                text.setTextSize(u(11));
                text.setColor(Color.WHITE);
                text.setLetterSpacing(0);
                String n = ellipsize(t.label, r.width() - u(12));
                c.drawText(n, r.centerX() - text.measureText(n) / 2, r.bottom - u(12), text);
            }
            if (glass) {
                fill.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, new int[]{0x55FFFFFF, 0x14FFFFFF, 0, 0}, null, Shader.TileMode.CLAMP));
                c.drawRect(r, fill);
                fill.setShader(null);
            }
            c.restoreToCount(save);
            if (glass) {
                stroke.setShader(null);
                stroke.setStrokeWidth(Math.max(1, u(1)));
                stroke.setColor(0x4DFFFFFF);
                c.drawPath(p, stroke);
            }
            if (focused) {
                ringPaint(r, t.color);
                RectF rr = inset(r, u(1.5f));
                if (circle) c.drawOval(rr, stroke); else c.drawRoundRect(rr, rad, rad, stroke);
                stroke.setShader(null);
            }
            if (label) {
                text.setTypeface(tf("sans-serif-medium"));
                text.setTextSize(u(11));
                text.setColor(0xD9FFFFFF);
                text.setLetterSpacing(0);
                String n = ellipsize(t.label, r.width() + u(16));
                c.drawText(n, r.centerX() - text.measureText(n) / 2, r.bottom + u(18), text);
            }
        }

        private String ellipsize(String s, float max) {
            if (text.measureText(s) <= max) return s;
            while (s.length() > 1 && text.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
            return s + "…";
        }

        /** Like label(), in the middle of the screen. */
        private void middle(Canvas c, String t, float y, float size, int color, String font, float spacing) {
            text.setTypeface(tf(font));
            text.setTextSize(u(size));
            text.setLetterSpacing(spacing);
            label(c, t, (getWidth() - text.measureText(t)) / 2f, y, size, color, font, spacing);
        }

        private void drawDock(Canvas c, boolean hero) {
            if (tiles.isEmpty()) return;
            int n = tiles.size();
            String style = get("tileStyle", "rounded");
            boolean circle = "circle".equals(style), poster = "poster".equals(style);
            boolean names = bool("dockNames", false);
            boolean light = light();
            boolean mid = bool("dockMid", true);
            String nameSize = get("appTitle", "small");
            float left, right, padX, padY, gap = u(20);
            if (hero) {
                left = u(mid ? 480 * 0.38f : 48); right = left + u(960 * 0.62f); padX = u(4); padY = u(14);
            } else {
                String size = get("dockSize", "l");
                float side = 960 * ("s".equals(size) ? 0.17f : "m".equals(size) ? 0.09f : 0f);
                left = u(48 + side); right = u(960 - 48 - side); padX = u(20); padY = u(22);
            }
            float cell = (right - left - 2 * padX - (n - 1) * gap) / n;
            float tw = circle ? Math.min(cell, u(96)) : poster ? Math.min(cell, u(106)) : cell;
            float th = circle ? tw : poster ? tw * 1.5f : tw * 9f / 16f;
            float labelH = names || circle && names ? u(26) : 0;
            float bottom = u(540 - (hero ? 34 : 30));
            float bandTop = bottom - th - 2 * padY - labelH;
            if (!hero) {
                RectF band = new RectF(left, bandTop, right, bottom);
                panel(c, band, u(26), light ? 0x66FFFFFF : 0x1FFFFFFF, false);
                stroke.setShader(null);
                stroke.setStrokeWidth(Math.max(1, u(1)));
                stroke.setColor(light ? 0x80FFFFFF : 0x14FFFFFF);
                c.drawRoundRect(band, u(26), u(26), stroke);
            }
            Tile first = tiles.get(0);
            boolean small = "small".equals(nameSize);
            if ("hidden".equals(nameSize)) {
                // only the tiles
            } else if (mid) {
                boolean big = hero && !small;
                if (big) middle(c, "PRESS OK TO OPEN  ·  HOLD OK FOR OPTIONS", bandTop - u(14), 10, 0xB3FFFFFF, "sans-serif-medium", 0.22f);
                middle(c, first.label, bandTop - u(big ? 34 : hero ? 6 : 18), big ? 64 : small ? (hero ? 28 : 22) : 34, Color.WHITE,
                        big ? "sans-serif-thin" : "sans-serif-light", 0);
            } else if (small) {
                label(c, first.label, left + u(8), bandTop - u(hero ? 6 : 18), hero ? 28 : 22, Color.WHITE, "sans-serif-light", 0);
            } else if (hero) {
                label(c, "PRESS OK TO OPEN  ·  HOLD OK FOR OPTIONS", u(58), bandTop - u(14), 10, 0xB3FFFFFF, "sans-serif-medium", 0.22f);
                label(c, first.label, u(54), bandTop - u(34), 64, Color.WHITE, "sans-serif-thin", 0);
            } else {
                label(c, first.label, left + u(8), bandTop - u(14), 34, Color.WHITE, "sans-serif-light", 0);
            }
            for (int i = 0; i < n; i++) {
                float cx = left + padX + i * (cell + gap) + cell / 2f;
                RectF r = new RectF(cx - tw / 2, bandTop + padY, cx + tw / 2, bandTop + padY + th);
                if (i == 0) {   // focused tile is a little bigger, like on the TV
                    float gx = r.width() * 0.06f, gy = r.height() * 0.06f;
                    r = new RectF(r.left - gx, r.top - gy, r.right + gx, r.bottom + gy);
                }
                drawTile(c, r, tiles.get(i), style, i == 0, names);
            }
        }

        private void drawList(Canvas c) {
            if (tiles.isEmpty()) return;
            boolean light = light();
            int n = tiles.size();
            float rowH = u(59), w = u(300), x = u(40);
            float h = n * rowH + u(20) + (n - 1) * u(2);
            float bottom = u(540 - 30);
            RectF panelR = new RectF(x, bottom - h, x + w, bottom);
            panel(c, panelR, u(26), light ? 0x9EFFFFFF : 0x1FFFFFFF, false);
            float y = panelR.top + u(10);
            for (int i = 0; i < n; i++) {
                Tile t = tiles.get(i);
                RectF row = new RectF(x + u(10), y, x + w - u(10), y + rowH);
                int textColor = light ? 0xFF1A1A1A : 0xE6FFFFFF;
                if (i == 0) {
                    if (gradient()) {
                        int[] g = wallColours() ? Prefs.gradientFor(Frost.palette[0], Frost.palette[1]) : Prefs.gradientFor(t.color);
                        fill.setShader(new LinearGradient(row.left, row.top, row.right, row.bottom, g[0], g[1], Shader.TileMode.CLAMP));
                        textColor = GradientRing.luminanceText(g[0]);
                    } else {
                        fill.setShader(null);
                        int a = accentColor();
                        fill.setColor(light && a == 0xFFFFFFFF ? 0xF21C1C1E : withAlpha(a, 0.95f));
                        textColor = light && a == 0xFFFFFFFF ? Color.WHITE : 0xFF111111;
                    }
                    c.drawRoundRect(row, u(14), u(14), fill);
                    fill.setShader(null);
                }
                RectF card = new RectF(row.left + u(8), row.top + u(6), row.left + u(8 + 84), row.top + u(6 + 47));
                drawTile(c, card, t, "rounded", i == 0, false);
                text.setTypeface(tf("sans-serif"));
                text.setTextSize(u(15));
                text.setColor(textColor);
                text.setLetterSpacing(0);
                c.drawText(t.label, card.right + u(14), row.centerY() + u(5), text);
                y += rowH + u(2);
            }
        }
    }

    private static RectF inset(RectF r, float d) { return new RectF(r.left + d, r.top + d, r.right - d, r.bottom - d); }

    static int withAlpha(int c, float a) { return Color.argb(Math.round(a * 255), Color.red(c), Color.green(c), Color.blue(c)); }

    static int darken(int c, float f) { return Color.rgb((int) (Color.red(c) * f), (int) (Color.green(c) * f), (int) (Color.blue(c) * f)); }
}
