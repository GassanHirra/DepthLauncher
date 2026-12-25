package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/** The optional clock faces: a flip clock and an analog clock. */
final class ClockFaces {
    private ClockFaces() { }

    /** Airport-board style: each digit sits on a dark card that flips over when it changes. */
    static final class Flip extends LinearLayout {
        private final TextView[] digits = new TextView[6];
        private final FrameLayout[] cards = new FrameLayout[6];
        private final TextView ampm;
        private final boolean animate;
        private int count;

        Flip(Context c, boolean large, boolean animate) {
            super(c);
            this.animate = animate;
            setGravity(Gravity.BOTTOM);
            setClipChildren(false);
            float d = c.getResources().getDisplayMetrics().density;
            int w = Math.round((large ? 58 : 40) * d), h = Math.round((large ? 82 : 56) * d);
            for (int i = 0; i < 6; i++) {
                if (i == 2 || i == 4) {
                    TextView colon = text(c, large ? 44 : 30, 0xCCFFFFFF);
                    colon.setText(":");
                    colon.setTag(i == 4 ? "secColon" : null);
                    addView(colon, new LayoutParams(-2, h));
                    colon.setGravity(Gravity.CENTER);
                    colon.setPadding(Math.round(3 * d), 0, Math.round(3 * d), Math.round(4 * d));
                }
                FrameLayout card = new FrameLayout(c);
                GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0xE62C2C30, 0xE61A1A1D});
                bg.setCornerRadius(8 * d);
                card.setBackground(bg);
                card.setCameraDistance(8000 * d);
                TextView t = text(c, large ? 54 : 38, Color.WHITE);
                t.setGravity(Gravity.CENTER);
                t.setIncludeFontPadding(false);
                card.addView(t, new FrameLayout.LayoutParams(-1, -1));
                View split = new View(c);
                split.setBackgroundColor(0x99000000);
                card.addView(split, new FrameLayout.LayoutParams(-1, Math.max(1, Math.round(1.5f * d)), Gravity.CENTER_VERTICAL));
                LayoutParams lp = new LayoutParams(w, h);
                lp.setMargins(Math.round(2 * d), 0, Math.round(2 * d), 0);
                addView(card, lp);
                cards[i] = card;
                digits[i] = t;
            }
            ampm = text(c, large ? 16 : 12, 0xCCFFFFFF);
            LayoutParams ap = new LayoutParams(-2, -2);
            ap.setMargins(Math.round(8 * d), 0, 0, Math.round(6 * d));
            addView(ampm, ap);
        }

        private static TextView text(Context c, float sp, int color) {
            TextView t = new TextView(c);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            t.setTextColor(color);
            return t;
        }

        /** hhmm or hhmmss (digits only); am/pm text may be empty. */
        void setTime(String digitsText, String amPm) {
            count = digitsText.length();
            for (int i = 0; i < 6; i++) {
                boolean show = i < count;
                cards[i].setVisibility(show ? VISIBLE : GONE);
                if (!show) continue;
                String now = String.valueOf(digitsText.charAt(i));
                TextView t = digits[i];
                if (now.contentEquals(t.getText())) continue;
                if (!animate || t.getText().length() == 0) { t.setText(now); continue; }
                FrameLayout card = cards[i];
                card.animate().cancel();
                card.animate().rotationX(-90f).setDuration(160).setInterpolator(new AccelerateInterpolator())
                        .withEndAction(() -> {
                            t.setText(now);
                            card.setRotationX(90f);
                            card.animate().rotationX(0f).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
                        }).start();
            }
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if ("secColon".equals(v.getTag())) v.setVisibility(count > 4 ? VISIBLE : GONE);
            }
            ampm.setText(amPm);
        }
    }

    /** A clean analog clock: thin ring, hour marks, rounded hands; optional seconds hand. */
    static final class Analog extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), tick = new Paint(Paint.ANTI_ALIAS_FLAG),
                hand = new Paint(Paint.ANTI_ALIAS_FLAG), sec = new Paint(Paint.ANTI_ALIAS_FLAG), face = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean seconds;
        private final float d;

        Analog(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            face.setColor(0x40000000);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(1.5f * d);
            ring.setColor(0x80FFFFFF);
            tick.setStrokeCap(Paint.Cap.ROUND);
            tick.setColor(0xCCFFFFFF);
            hand.setStrokeCap(Paint.Cap.ROUND);
            hand.setColor(Color.WHITE);
            hand.setShadowLayer(4 * d, 0, d, 0x80000000);
            sec.setStrokeCap(Paint.Cap.ROUND);
            sec.setStrokeWidth(1.4f * d);
            sec.setColor(0xFFFF9F43);
            setLayerType(LAYER_TYPE_SOFTWARE, null); // for the hand shadows
        }

        void setSeconds(boolean s, int accent) { seconds = s; sec.setColor(accent == 0xFFFFFFFF ? 0xFFFF9F43 : accent); invalidate(); }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy) - 3 * d;
            c.drawCircle(cx, cy, r, face);
            c.drawCircle(cx, cy, r, ring);
            for (int i = 0; i < 12; i++) {
                double a = Math.toRadians(i * 30);
                float in = i % 3 == 0 ? r * 0.80f : r * 0.87f;
                tick.setStrokeWidth((i % 3 == 0 ? 2.6f : 1.6f) * d);
                c.drawLine(cx + (float) Math.sin(a) * in, cy - (float) Math.cos(a) * in,
                        cx + (float) Math.sin(a) * r * 0.93f, cy - (float) Math.cos(a) * r * 0.93f, tick);
            }
            Calendar now = Calendar.getInstance();
            float s = now.get(Calendar.SECOND), m = now.get(Calendar.MINUTE) + s / 60f, h = now.get(Calendar.HOUR) + m / 60f;
            drawHand(c, cx, cy, h * 30f, r * 0.52f, 4.2f * d);
            drawHand(c, cx, cy, m * 6f, r * 0.76f, 2.8f * d);
            if (seconds) {
                double a = Math.toRadians(s * 6f);
                c.drawLine(cx - (float) Math.sin(a) * r * 0.15f, cy + (float) Math.cos(a) * r * 0.15f,
                        cx + (float) Math.sin(a) * r * 0.85f, cy - (float) Math.cos(a) * r * 0.85f, sec);
            }
            c.drawCircle(cx, cy, 3.5f * d, hand);
        }

        private void drawHand(Canvas c, float cx, float cy, float deg, float len, float w) {
            double a = Math.toRadians(deg);
            hand.setStrokeWidth(w);
            c.drawLine(cx, cy, cx + (float) Math.sin(a) * len, cy - (float) Math.cos(a) * len, hand);
        }
    }
}
