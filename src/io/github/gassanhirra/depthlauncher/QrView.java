package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * A round QR code: joined-up rounded strokes, circular corner marks and a thick black ring. The space
 * between the code and the ring is filled with dots that mean nothing, one empty module away from it.
 * At button size every module gets whole pixels, and the ring and filler make way for that, so a phone
 * can still read it when zoomed in.
 */
final class QrView extends View {
    private static final int DARK = 0xFF000000;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path dots = new Path(); // in modules, centred on 0,0
    private final Path filler = new Path();
    private final Path solid = new Path(); // the code without rounding, for button size
    private int n;
    private String text = "";
    private int ring, clear;

    QrView(Context c) { super(c); }

    void setText(String s) {
        if (s.equals(text)) return;
        text = s;
        dots.rewind();
        filler.rewind();
        solid.rewind();
        n = 0;
        if (!s.isEmpty()) build(Qr.encode(s));
        invalidate();
    }

    /** Colour of the ring while focused; 0 for black. */
    void setRing(int color) { ring = color; invalidate(); }

    /** See-through while not focused: only the code, in this colour (and a thin ring when large). 0 keeps the white disc. */
    void setClear(int color) { clear = color; invalidate(); }

    private void build(boolean[][] m) {
        n = m.length;
        int pad = n / 3, size = n + 2 * pad;
        float mid = size / 2f, inside = n * 0.7f; // where the ring begins
        boolean[][] g = new boolean[size][size];
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            int qx = x - pad, qy = y - pad;
            if (qx >= 0 && qy >= 0 && qx < n && qy < n) {
                boolean mark = (qx < 7 && qy < 7) || (qx >= n - 7 && qy < 7) || (qx < 7 && qy >= n - 7);
                g[y][x] = !mark && m[qy][qx];
            } else if (qx < -1 || qy < -1 || qx > n || qy > n) {
                // Filler: the code's own pattern, shifted, so it has the same texture.
                g[y][x] = m[(qy + n + 11) % n][(qx + n + 9) % n] && Math.hypot(x + .5f - mid, y + .5f - mid) < inside - .6f;
            }
        }
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) if (g[y][x]) {
            boolean l = x > 0 && g[y][x - 1], r = x < size - 1 && g[y][x + 1], u = y > 0 && g[y - 1][x], d = y < size - 1 && g[y + 1][x];
            // A corner is round where nothing joins it; a bend gets the full-size curve.
            float k = (l ^ r) && (u ^ d) ? 1f : .5f;
            float a = l || u ? 0 : k, b = r || u ? 0 : k, c = r || d ? 0 : k, e = l || d ? 0 : k;
            boolean code = x >= pad && y >= pad && x < pad + n && y < pad + n;
            if (code) solid.addRect(x - mid, y - mid, x + 1 - mid, y + 1 - mid, Path.Direction.CW);
            (code ? dots : filler).addRoundRect(x - mid, y - mid, x + 1 - mid, y + 1 - mid, new float[]{a, a, b, b, c, c, e, e}, Path.Direction.CW);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        float d = Math.min(getWidth(), getHeight());
        boolean small = n > 0 && d * 0.66f / n < 4;
        c.translate(getWidth() / 2f, getHeight() / 2f);
        p.setStyle(Paint.Style.FILL);
        boolean see = clear != 0 && ring == 0;
        p.setColor(ring != 0 ? ring : DARK);
        if (!see) c.drawCircle(0, 0, d / 2, p);
        p.setColor(0xFFFFFFFF);
        if (!see) c.drawCircle(0, 0, !small ? d * 0.465f : ring != 0 ? d / 2 - 2 : d / 2, p);
        if (n == 0) return;
        if (see && !small) { // large: a thin ring keeps it round
            p.setColor(clear);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(d * 0.012f);
            c.drawCircle(0, 0, d * 0.49f, p);
            p.setStyle(Paint.Style.FILL);
        }
        float cell = small ? Math.max(1, (float) Math.floor(d * 0.7f / n)) : d * 0.66f / n;
        c.scale(cell, cell);
        p.setColor(see ? clear : DARK);
        c.drawPath(small ? solid : dots, p); // rounding would turn 2-pixel dots grey
        if (!small) c.drawPath(filler, p);
        float o = n / 2f - 3.5f;
        for (int i = 0; i < 3; i++) {
            float x = i == 1 ? o : -o, y = i == 2 ? o : -o;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1);
            c.drawCircle(x, y, 3, p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(x, y, 1.5f, p);
        }
    }
}
