package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * Gentle animated weather over the wallpaper: rain, snow, fog, drifting dust, fireflies or stars.
 * Cheap on purpose: a fixed set of particles, drawn with simple shapes, paused when hidden.
 */
final class WeatherFx extends View {

    static final String[] KEYS = {"auto", "off", "rain", "snow", "fog", "dust", "fireflies", "stars"};
    static final String[] NAMES = {"Auto (follows the weather)", "Off", "Rain", "Snow", "Fog", "Drifting dust",
            "Fireflies", "Stars"};

    private String mode = "off";
    private boolean running;
    private boolean reduced;
    private long last;
    private final Random rnd = new Random();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] x = new float[0], y = new float[0], s = new float[0], v = new float[0], ph = new float[0];
    private Paint[] glows = new Paint[0];
    private final float density;
    private Bitmap fogBmp;
    private Canvas fogCanvas;
    private final android.graphics.Rect fogDst = new android.graphics.Rect();
    private final Paint fogPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    WeatherFx(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
    }

    /** Pick the effect for a WMO weather code and time of day ("auto"). */
    static String forWeather(int code, boolean night, boolean haveWeather) {
        if (!haveWeather) return night ? "stars" : "dust";
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82) || code >= 95) return "rain";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "snow";
        if (code == 45 || code == 48 || code == 3) return "fog";
        if (night) return code == 0 ? "stars" : "fireflies";
        return "dust";
    }

    void setReduced(boolean r) { reduced = r; }

    void setMode(String m) {
        if (m == null) m = "off";
        if (m.equals(mode)) return;
        mode = m;
        seed();
        setVisibility("off".equals(mode) ? GONE : VISIBLE);
        invalidate();
    }

    /**
     * Frames are requested by the home screen's shared motion timer ({@link #frameMs} apart), so
     * the effect and the wallpaper drift repaint together. Standalone (the Customize preview), the
     * view times itself.
     */
    boolean driven;

    void setRunning(boolean r) {
        running = r;
        last = SystemClock.uptimeMillis();
        if (r) invalidate();
    }

    boolean isRunning() { return running && getVisibility() == VISIBLE && x.length > 0; }

    /**
     * Milliseconds between frames for each effect. Slow effects (stars twinkling, fog drifting)
     * look the same at a fraction of 60 fps, and every frame repaints the whole screen.
     */
    long frameMs() {
        switch (mode) {
            case "rain": case "snow": return 33;
            case "fireflies": return 42;
            case "dust": return 50;
            case "stars": return 100;
            case "fog": return 250;   // drifts a few pixels a second: 4 steps a second look the same
            default: return 50;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        seed();
    }

    private float scale = 1f;

    /** Shrink particles and speeds (used by the small Customize preview). */
    void setScale(float sc) { if (sc != scale) { scale = sc; seed(); } }

    private float dp(float d) { return d * density * scale; }

    private void seed() {
        int w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
        int n;
        switch (mode) {
            case "rain": n = 110; break;
            case "snow": n = 80; break;
            case "fog": n = 7; break;
            case "dust": n = 45; break;
            case "fireflies": n = 26; break;
            case "stars": n = 140; break;
            default: n = 0;
        }
        if (reduced) n = n / 2;
        x = new float[n]; y = new float[n]; s = new float[n]; v = new float[n]; ph = new float[n];
        glows = new Paint[0];
        for (int i = 0; i < n; i++) {
            x[i] = rnd.nextFloat() * w;
            y[i] = rnd.nextFloat() * h;
            ph[i] = rnd.nextFloat() * 6.283f;
            switch (mode) {
                case "rain": s[i] = dp(14 + rnd.nextFloat() * 18); v[i] = dp(900 + rnd.nextFloat() * 500); break;
                case "snow": s[i] = dp(1.4f + rnd.nextFloat() * 2.6f); v[i] = dp(18 + rnd.nextFloat() * 30); break;
                case "fog": s[i] = dp(220 + rnd.nextFloat() * 260); v[i] = dp(4 + rnd.nextFloat() * 8); y[i] = h * (0.35f + rnd.nextFloat() * 0.6f); break;
                case "dust": s[i] = dp(0.8f + rnd.nextFloat() * 1.8f); v[i] = dp(4 + rnd.nextFloat() * 10); break;
                case "fireflies": s[i] = dp(2f + rnd.nextFloat() * 2f); v[i] = dp(10 + rnd.nextFloat() * 18); y[i] = h * (0.3f + rnd.nextFloat() * 0.65f); break;
                case "stars": s[i] = dp(0.6f + rnd.nextFloat() * 1.4f); v[i] = 0.6f + rnd.nextFloat() * 1.6f; y[i] = rnd.nextFloat() * h * 0.62f; break;
                default: break;
            }
        }
        if ("fog".equals(mode)) {
            glows = new Paint[n];
            for (int i = 0; i < n; i++) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setShader(new RadialGradient(0, 0, s[i], new int[]{0x26FFFFFF, 0x10FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                glows[i] = p;
            }
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        if ("off".equals(mode) || x.length == 0) return;
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(0.12f, (now - last) / 1000f);
        last = now;
        float t = now / 1000f;
        int w = getWidth(), h = getHeight();
        switch (mode) {
            case "rain": {
                paint.setStrokeWidth(dp(1.1f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                float slant = 0.18f;
                for (int i = 0; i < x.length; i++) {
                    y[i] += v[i] * dt; x[i] += v[i] * slant * dt;
                    if (y[i] > h) { y[i] = -s[i]; x[i] = rnd.nextFloat() * w * 1.1f - w * 0.1f; }
                    paint.setColor((int) (0x30 + 0x30 * (s[i] / dp(32))) << 24 | 0xD8E6FF);
                    c.drawLine(x[i], y[i], x[i] - s[i] * slant, y[i] - s[i], paint);
                }
                break;
            }
            case "snow": {
                for (int i = 0; i < x.length; i++) {
                    y[i] += v[i] * dt;
                    float sway = (float) Math.sin(t * 0.8f + ph[i]) * dp(14);
                    if (y[i] > h + 10) { y[i] = -10; x[i] = rnd.nextFloat() * w; }
                    paint.setColor(0xCCFFFFFF);
                    c.drawCircle(x[i] + sway, y[i], s[i], paint);
                }
                break;
            }
            case "fog": {
                // Seven huge soft blobs cost seven full-screen blends on the GPU. Paint them into a
                // sixth-size image instead (fog is blurry anyway) and stretch that over the screen.
                int fw = Math.max(1, w / 6), fh = Math.max(1, h / 6);
                if (fogBmp == null || fogBmp.getWidth() != fw || fogBmp.getHeight() != fh) {
                    fogBmp = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888);
                    fogCanvas = new Canvas(fogBmp);
                }
                fogBmp.eraseColor(0);
                fogCanvas.save();
                fogCanvas.scale(fw / (float) w, fh / (float) h);
                for (int i = 0; i < x.length; i++) {
                    x[i] += v[i] * dt;
                    if (x[i] - s[i] > w) x[i] = -s[i];
                    fogCanvas.save();
                    fogCanvas.translate(x[i], y[i] + (float) Math.sin(t * 0.1f + ph[i]) * dp(10));
                    fogCanvas.scale(1.8f, 0.7f);
                    fogCanvas.drawCircle(0, 0, s[i], glows[i]);
                    fogCanvas.restore();
                }
                fogCanvas.restore();
                fogDst.set(0, 0, w, h);
                c.drawBitmap(fogBmp, null, fogDst, fogPaint);
                break;
            }
            case "dust": {
                for (int i = 0; i < x.length; i++) {
                    x[i] += v[i] * dt * 0.6f;
                    y[i] -= v[i] * dt * 0.35f;
                    if (x[i] > w) x[i] = 0;
                    if (y[i] < 0) y[i] = h;
                    float a = 0.25f + 0.25f * (float) Math.sin(t * 0.9f + ph[i]);
                    paint.setColor(((int) (a * 255) << 24) | 0xFFF1D6);
                    c.drawCircle(x[i] + (float) Math.sin(t * 0.3f + ph[i]) * dp(8), y[i], s[i], paint);
                }
                break;
            }
            case "fireflies": {
                for (int i = 0; i < x.length; i++) {
                    x[i] += (float) Math.cos(t * 0.35f + ph[i]) * v[i] * dt;
                    y[i] += (float) Math.sin(t * 0.27f + ph[i] * 1.7f) * v[i] * dt * 0.7f;
                    if (x[i] < 0) x[i] = w; if (x[i] > w) x[i] = 0;
                    float pulse = 0.5f + 0.5f * (float) Math.sin(t * 1.6f + ph[i] * 3f);
                    paint.setColor(((int) (pulse * 60) << 24) | 0xD8FF7A);
                    c.drawCircle(x[i], y[i], s[i] * 4.5f, paint);
                    paint.setColor(((int) (90 + pulse * 165) << 24) | 0xF4FFB0);
                    c.drawCircle(x[i], y[i], s[i], paint);
                }
                break;
            }
            case "stars": {
                for (int i = 0; i < x.length; i++) {
                    float a = 0.35f + 0.45f * (0.5f + 0.5f * (float) Math.sin(t * v[i] + ph[i]));
                    paint.setColor(((int) (a * 255) << 24) | 0xFFFFFF);
                    c.drawCircle(x[i], y[i], s[i], paint);
                }
                break;
            }
            default: break;
        }
        if (running && !driven) postInvalidateDelayed(frameMs());
    }
}
