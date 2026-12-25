package io.github.gassanhirra.depthlauncher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * The large centred clock over the wallpaper. For the depth effect the photo's subject is cut out of
 * the clock, so the photo behind shows there and the clock seems to stand behind it. Laid out in
 * 1080p pixels.
 */
final class DepthClock {
    private DepthClock() { }

    /** Darker at the top (clock, buttons) and bottom (dock), so text on the photo stays readable. */
    static final int[] SHADE = {0xB3000000, 0x40000000, 0x26000000, 0x8C000000, 0xE6000000};

    private static final RectF SCREEN = new RectF(0, 0, 1920, 1080);

    /**
     * Time and date as pieces that can be moved: 0 the hours, 1 the colon, 2 the minutes, 3 the date,
     * each centred on x (see {@link #middles}). {@code cy} and {@code size} as in Depth.PLAIN.
     */
    static void piece(Canvas c, Context ctx, int n, String time, String date, float x, float cy, float size, boolean shadow, Paint p) {
        int at = time.indexOf(':');
        p.setTextAlign(Paint.Align.CENTER);
        p.setLetterSpacing(0);
        p.setColor(Color.WHITE);
        p.setTypeface(Depth.font(ctx));
        p.setTextSize(size);
        Rect r = new Rect();
        p.getTextBounds("0", 0, 1, r);
        if (n < 3) {
            if (shadow) p.setShadowLayer(26, 0, 3, 0x73000000);
            String s = at < 0 ? (n == 0 ? time : "") : n == 0 ? time.substring(0, at) : n == 1 ? ":" : time.substring(at + 1);
            c.drawText(s, x, cy - r.exactCenterY(), p);
        } else {
            float k = size / Depth.SIZE;
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(30 * k);
            if (shadow) p.setShadowLayer(14, 0, 2, 0x80000000);
            c.drawText(date, x, cy - r.height() / 2f - 34 * k, p);
        }
        p.clearShadowLayer();
        p.setTextAlign(Paint.Align.LEFT);
    }

    /** Widths of hours, colon and minutes at the usual size. */
    static float[] widths(Context ctx, String time) {
        Paint p = new Paint();
        p.setTypeface(Depth.font(ctx));
        p.setTextSize(Depth.SIZE);
        int at = time.indexOf(':');
        if (at < 0) return new float[]{p.measureText(time), 0, 0};
        return new float[]{p.measureText(time, 0, at), p.measureText(":"), p.measureText(time, at + 1, time.length())};
    }

    /** Where the middle of each piece is, for a place as in Depth.PLAIN. */
    static void middles(float[] w, float[] place, float[] out) {
        float k = place[1] / Depth.SIZE, gap = place[2];
        // Together they are centred as a whole; apart, the colon is what stays in the middle.
        float apart = Math.min(1f, gap / 40f), colon = 960 + place[3] + (1 - apart) * (w[0] - w[2]) * k / 2;
        out[0] = colon - (w[1] * k + gap + w[0] * k) / 2;
        out[1] = colon;
        out[2] = colon + (w[1] * k + gap + w[2] * k) / 2;
        out[3] = place[4];
    }

    private static float[] floats(int[] v) {
        float[] f = new float[v.length];
        for (int i = 0; i < f.length; i++) f[i] = v[i];
        return f;
    }

    /** All in one go, for the Customize preview; {@code look} and {@code fx} may be null. */
    static void draw(Canvas c, Context ctx, String time, String date, Depth.Look look, Shimmer fx, float seconds, int w) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        int save = c.saveLayer(null, null);
        c.scale(w / 1920f, w / 1920f);
        float[] place = floats(look == null ? Depth.PLAIN : look.at(time)), x = new float[4];
        middles(widths(ctx, time), place, x);
        if (fx != null) fx.draw(c, time, place, seconds, Math.min(1f, seconds * 2));
        for (int i = 0; i < 8; i++) piece(c, ctx, i % 4, time, date, x[i % 4], place[0], place[1], i < 4, p); // shadows first
        if (look != null) {
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
            c.drawBitmap(look.mask, null, SCREEN, p);
        }
        c.restoreToCount(save);
    }

    /**
     * The clock on Home. It is kept as one texture (a hardware layer) no larger than it needs to be,
     * which is only redrawn when the time changes or the photo drifts.
     */
    static final class Face extends View {
        static final int LEFT = 260, TOP = 30, WIDTH = 1400, HEIGHT = 600;
        // Each piece's box in the sheet, which has them once with their shadow and once more, below, without.
        private static final int PAD = 50, TALL = 380, ROW = 480;
        private static final int[] BOX_X = {0, 500, 700, 0}, BOX_Y = {0, 0, 0, TALL}, BOX_W = {500, 200, 500, 700}, BOX_H = {TALL, TALL, TALL, ROW - TALL};
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG), erase = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF at = new RectF();
        private final float k = getResources().getDisplayMetrics().widthPixels / 1920f; // screen pixels per unit
        private String time = "", date = "";
        private Bitmap digits;                      // the pieces of time and date at the usual size
        private float[] place = floats(Depth.PLAIN), wide = new float[3];
        private final float[] mid = new float[4];
        private final Rect from = new Rect();
        private float cutting;
        final Shimmer.Runner shimmer = new Shimmer.Runner(this); // while its photo is analysed
        private Depth.Look look;
        private float px, py, zoom = 1f;            // where the photo is
        private ValueAnimator move, fade;

        Face(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_HARDWARE, null);
            erase.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        }

        void set(String t, String d) {
            if (t.equals(time) && d.equals(date)) return;
            boolean longer = t.length() != time.length();
            time = t;
            date = d;
            setContentDescription(t);
            if (digits == null) digits = Bitmap.createBitmap(Math.round(1200 * k), Math.round(2 * ROW * k), Bitmap.Config.ARGB_8888);
            digits.eraseColor(0);
            Canvas c = new Canvas(digits);
            c.scale(k, k);
            wide = widths(getContext(), time);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (int i = 0; i < 8; i++) {
                int n = i % 4;
                piece(c, getContext(), n, time, date, BOX_X[n] + BOX_W[n] / 2f, middle(n) + (i < 4 ? 0 : ROW), Depth.SIZE, i < 4, p);
            }
            if (longer && look != null) { // 9:59 to 10:00: this photo's place for it may be another
                if (move != null) move.cancel();
                place = floats(look.at(time));
            }
            invalidate();
        }

        /** Where the clock's centre line is in the sheet when piece n is drawn in its box. */
        private static float middle(int n) { return n < 3 ? TALL / 2f : TALL + PAD + 155; }

        /** The photo moved: the cut-out part moves with it. */
        void photoAt(float x, float y, float z) {
            px = x / k; py = y / k; zoom = z;
            if (look != null) invalidate();
        }

        /** Bring the subject to the front, moving to where it leaves room; null for a plain clock. */
        void show(Depth.Look l, long ms) {
            if (fade != null) fade.cancel();
            cutting = 0;
            look = l;
            float[] was = place, to = floats(l == null ? Depth.PLAIN : l.at(time));
            if (move != null) move.cancel();
            if (ms == 0) { place = to; cutting = 1f; invalidate(); return; }
            if (!java.util.Arrays.equals(was, to)) {
                move = ValueAnimator.ofFloat(0f, 1f).setDuration(ms);
                move.addUpdateListener(a -> {
                    float[] now = new float[5];
                    for (int i = 0; i < 5; i++) now[i] = was[i] + (to[i] - was[i]) * a.getAnimatedFraction();
                    place = now;
                    invalidate();
                });
                move.start();
            }
            if (l != null) fade(1f, ms, ms / 2);
        }

        /** Another photo is coming: the clock is whole again. */
        void uncut(long ms) {
            if (fade != null) fade.cancel();
            if (look == null || cutting == 0) return;
            if (ms > 0) fade(0f, ms, 0); else { cutting = 0; invalidate(); }
        }

        private void fade(float to, long ms, long delay) {
            fade = ValueAnimator.ofFloat(cutting, to).setDuration(ms);
            fade.setStartDelay(delay);
            fade.addUpdateListener(a -> { cutting = (float) a.getAnimatedValue(); invalidate(); });
            fade.start();
        }

        @Override protected void onDraw(Canvas c) {
            if (digits == null) return;
            c.scale(k, k);
            c.translate(-LEFT, -TOP);
            shimmer.draw(c, time, place);
            float s = place[1] / Depth.SIZE;
            middles(wide, place, mid);
            for (int i = 0; i < 8; i++) { // the shadows first, so none falls on the digit beside it
                int n = i % 4, y = BOX_Y[n] + (i < 4 ? 0 : ROW);
                from.set(Math.round(BOX_X[n] * k), Math.round(y * k), Math.round((BOX_X[n] + BOX_W[n]) * k), Math.round((y + BOX_H[n]) * k));
                float top = place[0] + (BOX_Y[n] - middle(n)) * s;
                at.set(mid[n] - BOX_W[n] / 2f * s, top, mid[n] + BOX_W[n] / 2f * s, top + BOX_H[n] * s);
                c.drawBitmap(digits, from, at, paint);
            }
            if (look == null || cutting == 0) return;
            erase.setAlpha(Math.round(255 * cutting));
            c.translate(px, py);
            c.scale(zoom, zoom, 960, 540);
            c.drawBitmap(look.mask, null, SCREEN, erase);
        }
    }
}
