package io.github.gassanhirra.depthlauncher;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Focus ring for "Gradient (app colours)": a rounded stroke whose gradient comes from the app's
 * own colour, plus a soft sheen. {@link #setPhase} turns the gradient around the card.
 */
final class GradientRing extends Drawable {
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int[] colors;
    private final float width, radius;
    private final RectF rect = new RectF();
    private final Matrix matrix = new Matrix();
    private float phase;
    private LinearGradient gradient;

    GradientRing(int appColor, float strokeWidth, float cornerRadius) {
        int[] p = Prefs.gradientFor(appColor);
        colors = new int[]{p[0], p[1], p[2], p[0]};
        width = strokeWidth;
        radius = cornerRadius;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(strokeWidth);
    }

    /** Recolour (e.g. when the wallpaper palette changes). */
    void setStops(int[] p) {
        colors = new int[]{p[0], p[1], p[2], p[0]};
        android.graphics.Rect b = getBounds();
        if (!b.isEmpty()) onBoundsChange(b);
        invalidateSelf();
    }

    /** 0..1, one full turn of the gradient around the card. */
    void setPhase(float p) { phase = p; invalidateSelf(); }

    @Override
    protected void onBoundsChange(android.graphics.Rect b) {
        super.onBoundsChange(b);
        gradient = new LinearGradient(b.left, b.top, b.right, b.bottom, colors, null, Shader.TileMode.CLAMP);
        sheen.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                new int[]{0x2EFFFFFF, 0x00FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas c) {
        android.graphics.Rect b = getBounds();
        if (gradient == null || b.isEmpty()) return;
        rect.set(b);
        c.drawRoundRect(rect, radius, radius, sheen);
        matrix.setRotate(phase * 360f, b.exactCenterX(), b.exactCenterY());
        gradient.setLocalMatrix(matrix);
        stroke.setShader(gradient);
        rect.inset(width / 2f, width / 2f);
        c.drawRoundRect(rect, radius - width / 2f, radius - width / 2f, stroke);
    }

    @Override public void setAlpha(int a) { stroke.setAlpha(a); sheen.setAlpha(a); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter cf) { stroke.setColorFilter(cf); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    static int luminanceText(int c) {
        double l = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
        return l > 0.72 ? 0xFF111111 : Color.WHITE;
    }
}
