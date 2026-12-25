package io.github.gassanhirra.depthlauncher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;

/** A list or row whose highlight glides from item to item, instead of each item lighting up on its own. */
final class GlideLayout extends LinearLayout {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF at = new RectF(), from = new RectF();
    private final float radius;
    private View target;
    private float lit, litFrom, litTo;   // 1 = focused colours, 0 = resting colour
    private int accent, rest;
    private boolean gradient;
    private ValueAnimator run;

    GlideLayout(Context c, float radius) { super(c); this.radius = radius; }

    /** rest: colour while the focus is elsewhere (0 for none). */
    void colours(int accent, boolean gradient, int rest) {
        this.accent = accent; this.gradient = gradient; this.rest = rest;
        invalidate();
    }

    /** Move the highlight to a child; ms = 0 jumps there. */
    void to(View v, boolean focused, long ms) {
        boolean appear = target == null || (lit == 0 && rest == 0);
        if (v == target && litTo == (focused ? 1 : 0) && run == null) { invalidate(); return; }
        target = v;
        litTo = focused ? 1 : 0;
        if (run != null) { run.cancel(); run = null; }
        if (ms <= 0 || v.getWidth() == 0) { lit = litTo; snap(); return; }
        if (appear) snap();
        from.set(at);
        litFrom = lit;
        ValueAnimator a = ValueAnimator.ofFloat(0, 1);
        a.setDuration(ms);
        a.setInterpolator(new DecelerateInterpolator(2f));
        a.addUpdateListener(x -> {
            if (run != a) return;
            float f = (float) x.getAnimatedValue();
            at.set(mix(from.left, target.getLeft(), f), mix(from.top, target.getTop(), f),
                    mix(from.right, target.getRight(), f), mix(from.bottom, target.getBottom(), f));
            lit = mix(litFrom, litTo, f);
            if (f >= 1) run = null;
            invalidate();
        });
        run = a;
        a.start();
    }

    /** The focus went elsewhere. */
    void leave(long ms) { if (target != null && target.getParent() == this) to(target, false, ms); else { target = null; lit = litTo = 0; invalidate(); } }

    private void snap() {
        if (target != null && target.getWidth() > 0) at.set(target.getLeft(), target.getTop(), target.getRight(), target.getBottom());
        invalidate();
    }

    private static float mix(float a, float b, float f) { return a + (b - a) * f; }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (run == null) snap();
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        if (target != null && target.getParent() == this && at.width() > 0) {
            p.setShader(null);
            if (rest != 0 && lit < 1) { p.setColor(rest); c.drawRoundRect(at, radius, radius, p); }
            if (lit > 0) {
                p.setColor(gradient ? 0xFFFFFFFF : accent);
                if (gradient) p.setShader(new LinearGradient(at.left, 0, at.right, 0, 0xFF7F5AF0, 0xFF2CB1FF, Shader.TileMode.CLAMP));
                p.setAlpha(Math.round(p.getAlpha() * lit));
                c.drawRoundRect(at, radius, radius, p);
            }
        }
        super.dispatchDraw(c);
    }
}
