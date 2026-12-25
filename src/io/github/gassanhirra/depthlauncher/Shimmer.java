package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Light round the centred clock while the photo is being analysed. All of it is soft, so it is worked
 * out in small pictures (a quarter of the size) and enlarged. Lengths are in 1080p pixels.
 */
final class Shimmer {
    static final String PREF = "shimmer";
    static final String[] KEYS = {"aurora", "edge", "comet", "ripple", "glow", "pulse", "off"};
    static final String[] NAMES = {"Aurora: colours flow round the digits", "Edge light: a light circles the clock",
            "Comet: a spark runs round each digit", "Ripple: outlines spread out and fade",
            "Glow: a soft light drifts behind the clock", "Pulse: the outline slowly breathes", "Off"};

    private static final int Q = 4, LEFT = 460, TOP = 120, WIDTH = 1000, HEIGHT = 420; // round the usual place
    private static final int SPAN = 900;            // the aurora's colours repeat after this
    private static final int STEPS = 16, REACH = 130; // the ripple: stages, and the widest outline

    private final Context ctx;
    private final String style;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix moved = new Matrix();
    private final RectF at = new RectF();
    private Shader shader;
    private Bitmap mask;                            // the blurred outline
    private Bitmap[] rings;
    private Bitmap spark;
    private final List<PathMeasure> outlines = new ArrayList<>();
    private String time = "";
    private float[] built;

    Shimmer(Context c, String style) {
        ctx = c;
        this.style = style;
        if (style.equals("aurora")) shader = new LinearGradient(0, 0, SPAN, 160,
                new int[]{0xFF7FD8F0, 0xFF8FA6F5, 0xFFBBA0F0, 0xFFE8A8CF, 0xFF7FD8F0}, null, Shader.TileMode.REPEAT);
        if (style.equals("edge")) shader = new LinearGradient(500, 0, 1420, 0,
                new int[]{0xFF7FDCF5, 0xFF8FB0FF, 0x1A8FB0FF, 0x1AC0A0F5, 0xFFC0A0F5}, new float[]{0, .28f, .48f, .72f, 1}, Shader.TileMode.CLAMP);
    }

    /** Milliseconds between pictures: only what moves quickly needs many. */
    int every() { return style.equals("comet") ? 40 : style.equals("edge") ? 60 : 80; }

    private Canvas on(Bitmap b) {
        Canvas c = new Canvas(b);
        c.scale(1f / Q, 1f / Q);
        c.translate(-LEFT, -TOP);
        return c;
    }

    private static Bitmap small(Bitmap.Config f) { return Bitmap.createBitmap(WIDTH / Q, HEIGHT / Q, f); }

    private static Paint stroke(float width, float blur) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(width > 0 ? Paint.Style.STROKE : Paint.Style.FILL);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(width);
        if (blur > 0) p.setMaskFilter(new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL));
        return p;
    }

    private void digits(Canvas c, float[] x, Paint p) {
        for (int i = 0; i < 3; i++) DepthClock.piece(c, ctx, i, time, "", x[i], built[0], built[1], false, p);
    }

    private void build(String t, float[] place) {
        time = t;
        built = place.clone();
        float[] x = new float[4];
        DepthClock.middles(DepthClock.widths(ctx, time), built, x);
        switch (style) {
            case "aurora": case "edge": case "pulse":
                if (mask == null) mask = small(Bitmap.Config.ALPHA_8);
                mask.eraseColor(0);
                digits(on(mask), x, stroke(34, 26));
                break;
            case "ripple":
                if (rings == null) rings = new Bitmap[STEPS];
                for (int i = 0; i < STEPS; i++) {
                    if (rings[i] == null) rings[i] = small(Bitmap.Config.ALPHA_8);
                    rings[i].eraseColor(0);
                    Canvas c = on(rings[i]);
                    float w = REACH * i / (float) (STEPS - 1);
                    digits(c, x, stroke(w + 16, 5));
                    Paint out = stroke(w, 0);
                    out.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
                    digits(c, x, out);
                }
                break;
            case "comet":
                outlines.clear();
                int colon = time.indexOf(':');
                Paint f = new Paint();
                f.setTypeface(Depth.font(ctx));
                f.setTextSize(built[1]);
                Rect r = new Rect();
                f.getTextBounds("0", 0, 1, r);
                float[] w = DepthClock.widths(ctx, time);
                float k = built[1] / Depth.SIZE, left = 0;
                for (int i = 0; i < time.length(); i++) {
                    if (i == 0) left = x[0] - w[0] * k / 2;
                    if (i == colon) left = x[1] - w[1] * k / 2;
                    if (i == colon + 1 && colon > 0) left = x[2] - w[2] * k / 2;
                    Path p = new Path();
                    f.getTextPath(time, i, i + 1, left, built[0] - r.exactCenterY(), p);
                    left += f.measureText(time, i, i + 1);
                    longest(p);
                }
        }
    }

    /** The outside of a digit, not the holes in it; both dots of the colon. */
    private void longest(Path p) {
        float most = 0;
        PathMeasure m = new PathMeasure(p, true);
        do most = Math.max(most, m.getLength()); while (m.nextContour());
        m.setPath(p, true);
        do {
            if (m.getLength() < most * 0.95f) continue;
            Path one = new Path();
            m.getSegment(0, m.getLength(), one, true);
            one.close();
            outlines.add(new PathMeasure(one, true));
        } while (m.nextContour());
    }

    /** The clock's time, where it is (as in Depth.PLAIN), seconds since the start, and 0..1 while it comes and goes. */
    void draw(Canvas c, String t, float[] place, float s, float level) {
        if (level <= 0 || t.isEmpty()) return;
        if (!style.equals("glow") && (built == null || !time.equals(t))) build(t, place);
        paint.setShader(null);
        paint.setColor(0xFFFFFFFF);
        if (style.equals("glow")) { glow(c, place[0], s, level); return; }
        // It follows when the clock starts to move.
        float z = place[1] / built[1];
        at.set(960 + (LEFT - 960) * z, place[0] + (TOP - built[0]) * z,
                960 + (LEFT + WIDTH - 960) * z, place[0] + (TOP + HEIGHT - built[0]) * z);
        switch (style) {
            case "aurora":
                float by = s * 150 % SPAN;
                moved.setTranslate(by, 160f / SPAN * by); // along the slope of the colours, so the repeat doesn't show
                shader.setLocalMatrix(moved);
                show(c, mask, shader, 0, 0.5f * level * (0.88f + 0.12f * (float) Math.sin(s * 1.6)));
                break;
            case "edge":
                moved.setRotate(s * 80 % 360, 960, built[0]);
                shader.setLocalMatrix(moved);
                show(c, mask, shader, 0, 0.85f * level);
                break;
            case "pulse":
                show(c, mask, null, 0xFFA9C8FF, level * (0.46f - 0.3f * (float) Math.cos(s * 1.9)));
                break;
            case "ripple":
                int[] tint = {0xFF8FDCF5, 0xFF9DB0FA, 0xFFC2A6F2};
                for (int i = 0; i < 3; i++) {
                    float q = (s / 3.6f + i / 3f) % 1, a = 0.95f * level * (float) Math.pow(1 - q, 1.3) * Math.min(1, q * 6);
                    float n = q * (STEPS - 1);
                    int j = (int) n;
                    show(c, rings[j], null, tint[i], a * (1 - (n - j)));
                    if (j + 1 < STEPS) show(c, rings[j + 1], null, tint[i], a * (n - j));
                }
                break;
            case "comet":
                if (spark == null) spark = small(Bitmap.Config.ARGB_8888);
                spark.eraseColor(0);
                Canvas b = on(spark);
                Paint tail = stroke(26, 16), head = stroke(40, 20);
                head.setColor(0xD96FDDFA);
                for (PathMeasure m : outlines) {
                    float len = m.getLength(), end = (s / 4.2f % 1) * len;
                    for (int i = 0; i < 4; i++) { // fading towards its end
                        tail.setColor((0x24 + i * 0x26) << 24 | 0x5F93FF);
                        bit(b, m, end - len * (0.26f - i * 0.065f), end - len * (0.195f - i * 0.065f), tail);
                    }
                    bit(b, m, end - len * 0.02f, end, head);
                }
                show(c, spark, null, 0xFFFFFFFF, level);
        }
    }

    private static void bit(Canvas c, PathMeasure m, float from, float to, Paint p) {
        float len = m.getLength();
        Path path = new Path();
        if (from < 0 && to <= 0) { from += len; to += len; }
        if (from < 0) { m.getSegment(from + len, len, path, true); from = 0; }
        m.getSegment(from, to, path, true);
        c.drawPath(path, p);
    }

    private void show(Canvas c, Bitmap b, Shader sh, int color, float alpha) {
        paint.setShader(sh);
        if (sh == null) paint.setColor(color);
        paint.setAlpha(Math.round(255 * Math.max(0, Math.min(1, alpha))));
        c.drawBitmap(b, null, at, paint);
    }

    private void glow(Canvas c, float cy, float s, float level) {
        paint.setAlpha(Math.round(255 * 0.58f * level * (0.85f + 0.15f * (float) Math.sin(s * 1.7))));
        for (int i = 0; i < 2; i++) {
            float x = 960 + (i == 0 ? 210 : -210) * (float) Math.sin(s * 0.7 + i * 0.4), y = cy + (i == 0 ? 30 : -30) * (float) Math.cos(s * 0.9);
            int rgb = i == 0 ? 0x6FBEFA : 0xB79FF5;
            if (blobs[i] == null) blobs[i] = new RadialGradient(0, 0, 420, 0xFF000000 | rgb, rgb, Shader.TileMode.CLAMP);
            moved.setScale(1, 0.56f);
            moved.postTranslate(x, y);
            blobs[i].setLocalMatrix(moved);
            paint.setShader(blobs[i]);
            c.drawRect(x - 420, y - 236, x + 420, y + 236, paint);
        }
    }

    private final RadialGradient[] blobs = new RadialGradient[2];

    /**
     * Runs it on Home. It is painted into the clock's own texture: one more layer to blend made every
     * frame on Home miss its time.
     */
    static final class Runner {
        private final View view;
        private Shimmer fx;
        private boolean on;
        private float level, goal, flowed;          // flowed: seconds
        private long began, last, restUntil, fadeOut = 700;

        Runner(View v) { view = v; }

        private final Runnable step = new Runnable() {
            @Override public void run() {
                if (!on) return;
                long now = SystemClock.uptimeMillis();
                if (now - began > 60_000) goal = 0; // no answer
                float by = (now - last) / (float) (goal > level ? 1200 : fadeOut);
                float dt = Math.min(0.1f, (now - last) / 1000f);
                last = now;
                if (level == goal && now < restUntil) { view.postDelayed(this, 80); return; }
                flowed += dt;
                level = goal > level ? Math.min(goal, level + by) : Math.max(goal, level - by);
                if (level == 0 && goal == 0) { stop(0); return; }
                view.invalidate();
                view.postDelayed(this, level == goal ? fx.every() : 40);
            }
        };

        void start() {
            String style = Prefs.str(view.getContext(), PREF, KEYS[0]);
            if (style.equals("off")) return;
            if (fx == null || !fx.style.equals(style)) fx = new Shimmer(view.getContext(), style);
            began = SystemClock.uptimeMillis();
            goal = 1f;
            if (on) return;
            on = true;
            last = began;
            fx.built = null; // the clock may be elsewhere now
            view.post(step);
        }

        /** A key was pressed: hold still so that everything else moves smoothly. */
        void rest() { restUntil = SystemClock.uptimeMillis() + 450; }

        void stop(long ms) {
            if (!on) return;
            goal = 0;
            if (ms > 0 && view.isShown()) { fadeOut = ms; return; }
            on = false;
            view.removeCallbacks(step);
            level = 0;
            view.invalidate();
        }

        void draw(Canvas c, String time, float[] place) { if (on) fx.draw(c, time, place, flowed, level); }
    }
}
