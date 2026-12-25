package io.github.gassanhirra.depthlauncher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.ImageView;

/**
 * Frosted glass. For each wallpaper we keep a tiny, heavily blurred copy; panels (dock, buttons,
 * menus, cards) paint the matching part of it behind their usual tint, which looks like the photo
 * seen through frosted glass. Also extracts the photo's main colours for "Wallpaper colours".
 */
final class Frost {
    private Frost() { }

    static Bitmap blurred;          // small blurred copy of the current wallpaper (null: no frost)
    static Bitmap preview;          // ~640 px copy of the current wallpaper, for the Customize preview
    static volatile String shown;    // the picture it is a copy of ("file:...", "asset:..." or "uri:...")
    static int srcW, srcH;           // size of the full wallpaper bitmap it came from
    static ImageView wallView;      // the wallpaper view (for its crop/scale/drift)
    static View wallLayer;          // its parallax parent
    static int[] palette = {0xFF6A5ACD, 0xFF3FA7D6};
    static int tint;                // wallpaper-colour tint over panels (0 = none)
    static boolean enabled = true;

    /** Make the blurred copy (about 96 px wide) and the palette from a newly shown wallpaper. */
    static void update(Bitmap bm) {
        if (bm == null) { blurred = null; return; }
        srcW = bm.getWidth();
        srcH = bm.getHeight();
        preview = Bitmap.createScaledBitmap(bm, 640, Math.max(1, Math.round(640f * srcH / srcW)), true);
        int w = 96, h = Math.max(1, Math.round(96f * srcH / srcW));
        Bitmap small = Bitmap.createScaledBitmap(bm, w, h, true).copy(Bitmap.Config.ARGB_8888, true);
        boxBlur(small, 4);
        boxBlur(small, 4);
        blurred = small;
        palette = paletteOf(small);
    }

    /** Fast in-place box blur, run twice for a smooth (almost gaussian) result. */
    private static void boxBlur(Bitmap b, int r) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h], out = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 2; pass++) {
            boolean horiz = pass == 0;
            int lines = horiz ? h : w, len = horiz ? w : h;
            for (int l = 0; l < lines; l++) {
                for (int i = 0; i < len; i++) {
                    int rs = 0, gs = 0, bs = 0, n = 0;
                    for (int k = -r; k <= r; k++) {
                        int j = Math.max(0, Math.min(len - 1, i + k));
                        int p = horiz ? px[l * w + j] : px[j * w + l];
                        rs += (p >> 16) & 255; gs += (p >> 8) & 255; bs += p & 255; n++;
                    }
                    int idx = horiz ? l * w + i : i * w + l;
                    out[idx] = 0xFF000000 | ((rs / n) << 16) | ((gs / n) << 8) | (bs / n);
                }
            }
            int[] t = px; px = out; out = t;
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }

    /** Two main vivid colours: the strongest hue, and the strongest one at least 35° away. */
    private static int[] paletteOf(Bitmap b) {
        float[][] sum = new float[24][4];
        float[] hsv = new float[3];
        for (int y = 0; y < b.getHeight(); y += 2) for (int x = 0; x < b.getWidth(); x += 2) {
            int p = b.getPixel(x, y);
            Color.colorToHSV(p, hsv);
            float wgt = hsv[1] * hsv[2] * hsv[2];
            int bin = (int) (hsv[0] / 15f) % 24;
            sum[bin][0] += wgt; sum[bin][1] += Color.red(p) * wgt; sum[bin][2] += Color.green(p) * wgt; sum[bin][3] += Color.blue(p) * wgt;
        }
        int a = 0;
        for (int i = 1; i < 24; i++) if (sum[i][0] > sum[a][0]) a = i;
        int bIdx = -1;
        for (int i = 0; i < 24; i++) {
            int dist = Math.min(Math.abs(i - a), 24 - Math.abs(i - a));
            if (dist >= 3 && (bIdx < 0 || sum[i][0] > sum[bIdx][0])) bIdx = i;
        }
        int c1 = vivid(sum[a]);
        int c2 = bIdx >= 0 && sum[bIdx][0] > sum[a][0] * 0.08f ? vivid(sum[bIdx]) : shift(c1, 40f);
        return new int[]{c1, c2};
    }

    private static int vivid(float[] s) {
        if (s[0] <= 0) return 0xFF6A7A8C;
        float[] hsv = new float[3];
        Color.colorToHSV(Color.rgb((int) (s[1] / s[0]), (int) (s[2] / s[0]), (int) (s[3] / s[0])), hsv);
        hsv[1] = Math.max(hsv[1], 0.6f);
        hsv[2] = Math.max(hsv[2], 0.82f);
        return Color.HSVToColor(hsv);
    }

    private static int shift(int c, float deg) {
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        hsv[0] = (hsv[0] + deg) % 360f;
        return Color.HSVToColor(hsv);
    }

    /**
     * Panel background: the blurred photo behind the panel, then the panel's own colour on top.
     * Keeps the inner GradientDrawable so focus colouring etc. keeps working unchanged.
     */
    static final class Panel extends Drawable implements Drawable.Callback {
        private final GradientDrawable inner;
        private final float radius;
        private final boolean oval;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint tintPaint = new Paint();
        private final Path clip = new Path();
        private final Matrix m = new Matrix(), inv = new Matrix();
        private final RectF r = new RectF();
        private final Rect src = new Rect();
        private final int[] loc = new int[2];

        Panel(GradientDrawable inner, float radius, boolean oval) {
            this.inner = inner;
            this.radius = radius;
            this.oval = oval;
            inner.setCallback(this);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            inner.setBounds(b);
            clip.reset();
            RectF rf = new RectF(b);
            if (oval) clip.addOval(rf, Path.Direction.CW);
            else clip.addRoundRect(rf, radius, radius, Path.Direction.CW);
        }

        @Override
        public void draw(Canvas c) {
            Object cb = getCallback();
            if (enabled && blurred != null && wallView != null && cb instanceof View && !getBounds().isEmpty()) {
                View v = (View) cb;
                v.getLocationOnScreen(loc);
                // Screen rect of the panel → wallpaper bitmap coordinates (undo crop, drift and parallax).
                m.set(wallView.getImageMatrix());
                m.postConcat(wallView.getMatrix());
                if (wallLayer != null) m.postConcat(wallLayer.getMatrix());
                if (m.invert(inv)) {
                    Rect b = getBounds();
                    r.set(loc[0] + b.left, loc[1] + b.top, loc[0] + b.right, loc[1] + b.bottom);
                    inv.mapRect(r);
                    float sx = blurred.getWidth() / (float) srcW, sy = blurred.getHeight() / (float) srcH;
                    src.set(Math.round(r.left * sx), Math.round(r.top * sy), Math.round(r.right * sx), Math.round(r.bottom * sy));
                    int save = c.save();
                    c.clipPath(clip);
                    c.drawBitmap(blurred, src, getBounds(), paint);
                    if (tint != 0) { tintPaint.setColor(tint); c.drawRect(getBounds(), tintPaint); }
                    c.restoreToCount(save);
                }
            }
            inner.draw(c);
        }

        @Override public void setAlpha(int a) { inner.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { inner.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public void invalidateDrawable(Drawable who) { invalidateSelf(); }
        @Override public void scheduleDrawable(Drawable who, Runnable what, long when) { scheduleSelf(what, when); }
        @Override public void unscheduleDrawable(Drawable who, Runnable what) { unscheduleSelf(what); }
    }
}
