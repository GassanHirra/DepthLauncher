package io.github.gassanhirra.depthlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Every photo the depth effect suits, each as it looks with the clock. OK shows one full screen;
 * hold OK to leave a photo out of the rotation, use it again, or remove it.
 */
public class DepthPhotos extends Activity {

    private final List<String> photos = new ArrayList<>();
    private final Set<String> out = new HashSet<>();        // the ones not used
    private final ExecutorService small = Executors.newFixedThreadPool(2), large = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(20 << 20) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private GridView grid;
    private TextView count, empty;
    private FrameLayout viewer;
    private ImageView photo;
    private DepthClock.Face face;
    private TextView about;
    private String time = "", date = "";
    private int at = -1;                                     // the photo shown full screen, or -1
    private Depth.Look look;
    private boolean effect, okDown, changed;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF15151A, 0xFF0B0B0E, 0xFF000000}));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(30, "sans-serif-light", Color.WHITE);
        title.setText("Depth effect photos");
        head.addView(title);
        TextView how = text(13, "sans-serif", 0x99FFFFFF);
        how.setLineSpacing(0, 1.2f);
        how.setText("The TV finds the subject of a photo and stands it in front of the clock. These are the photos where that works and the time stays readable."
                + (Depth.only(this) ? "" : " To see only these on the home screen, set \"Photos to use\" to \"Only those that suit the effect\"."));
        head.addView(how, new LinearLayout.LayoutParams(dp(700), -2));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        hp.setMargins(dp(48), dp(24), dp(48), 0);
        root.addView(head, hp);
        count = text(13, "sans-serif-medium", 0xCCFFFFFF);
        count.setGravity(Gravity.END);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        cp.setMargins(0, dp(40), dp(48), 0);
        root.addView(count, cp);

        grid = new GridView(this);
        grid.setNumColumns(4);
        grid.setHorizontalSpacing(dp(6));
        grid.setVerticalSpacing(dp(6));
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        grid.setVerticalScrollBarEnabled(false);
        grid.setPadding(dp(44), dp(4), dp(44), dp(20));
        grid.setClipToPadding(false);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, i, id) -> open(i));
        grid.setOnItemLongClickListener((p, v, i, id) -> { options(i); return true; });
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(-1, -1);
        gp.setMargins(0, dp(112), 0, dp(34));
        root.addView(grid, gp);

        TextView keys = text(12, "sans-serif", 0x99FFFFFF);
        keys.setText("OK: full screen   ·   Hold OK: exclude or remove");
        FrameLayout.LayoutParams kp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        kp.bottomMargin = dp(12);
        root.addView(keys, kp);
        empty = text(15, "sans-serif", 0x99FFFFFF);
        empty.setGravity(Gravity.CENTER);
        empty.setText("Looking…");
        root.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        viewer = new FrameLayout(this);
        viewer.setBackgroundColor(Color.BLACK);
        viewer.setFocusable(true);
        viewer.setVisibility(View.GONE);
        photo = new ImageView(this);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        viewer.addView(photo, new FrameLayout.LayoutParams(-1, -1));
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, DepthClock.SHADE));
        viewer.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        face = new DepthClock.Face(this);
        float k = getResources().getDisplayMetrics().widthPixels / 1920f;
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(Math.round(DepthClock.Face.WIDTH * k), Math.round(DepthClock.Face.HEIGHT * k));
        fp.setMargins(Math.round(DepthClock.Face.LEFT * k), Math.round(DepthClock.Face.TOP * k), 0, 0);
        viewer.addView(face, fp);
        about = text(14, "sans-serif", 0xE6FFFFFF);
        about.setGravity(Gravity.CENTER);
        about.setLineSpacing(0, 1.35f);
        FrameLayout.LayoutParams ap = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        ap.setMargins(dp(48), 0, dp(48), dp(22));
        viewer.addView(about, ap);
        root.addView(viewer, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        Calendar now = Calendar.getInstance();
        String fmt = Prefs.str(this, "clock", "system");
        boolean is24 = "24".equals(fmt) || "system".equals(fmt) && android.text.format.DateFormat.is24HourFormat(this);
        time = new SimpleDateFormat(is24 ? "H:mm" : "h:mm", Locale.getDefault()).format(now.getTime());
        if (!"minimal".equals(Prefs.str(this, "clockStyle", "standard"))) date = new SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(now.getTime());
        face.set(time, date);

        Context ac = getApplicationContext();
        large.execute(() -> {
            List<String> all = Depth.all(ac, Prefs.str(ac, "wallSource", "builtin"));
            java.util.Collections.reverse(all); // the latest first
            Set<String> not = new HashSet<>();
            for (String s : all) if (Depth.excluded(ac, s)) not.add(s);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                photos.addAll(all);
                out.addAll(not);
                listChanged();
                grid.requestFocus();
            });
        });
    }

    @Override
    protected void onDestroy() {
        small.shutdownNow();
        large.shutdownNow();
        super.onDestroy();
    }

    private void listChanged() {
        adapter.notifyDataSetChanged();
        count.setText(photos.size() + (photos.size() == 1 ? " photo" : " photos") + (out.isEmpty() ? "" : "\n" + out.size() + " excluded"));
        empty.setText("None yet. Photos that suit the effect are saved here as they come up.");
        empty.setVisibility(photos.isEmpty() ? View.VISIBLE : View.GONE);
    }

    // ---------------------------------------------------------------- the grid

    private static final class Cell { ImageView pic; TextView note; volatile String src; }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return photos.size(); }
        @Override public Object getItem(int i) { return photos.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Cell c;
            if (v == null) {
                FrameLayout f = new FrameLayout(DepthPhotos.this);
                GradientDrawable ring = new GradientDrawable();
                ring.setCornerRadius(dp(13));
                ring.setStroke(dp(3), Prefs.accent(DepthPhotos.this));
                StateListDrawable s = new StateListDrawable();
                s.addState(new int[]{android.R.attr.state_selected}, ring);
                f.setBackground(s);
                f.setPadding(dp(5), dp(5), dp(5), dp(5));
                c = new Cell();
                c.pic = new ImageView(DepthPhotos.this);
                c.pic.setScaleType(ImageView.ScaleType.FIT_XY);
                GradientDrawable round = new GradientDrawable();
                round.setCornerRadius(dp(9));
                round.setColor(0x1AFFFFFF);
                c.pic.setBackground(round);
                c.pic.setClipToOutline(true);
                f.addView(c.pic, new FrameLayout.LayoutParams(-1, -1));
                c.note = text(12, "sans-serif-medium", Color.WHITE);
                c.note.setText("Excluded");
                GradientDrawable pill = new GradientDrawable();
                pill.setCornerRadius(dp(10));
                pill.setColor(0xD9000000);
                c.note.setBackground(pill);
                c.note.setPadding(dp(9), dp(2), dp(9), dp(3));
                FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
                np.setMargins(dp(7), 0, 0, dp(7));
                f.addView(c.note, np);
                int w = (parent.getWidth() - dp(88) - 3 * dp(6)) / 4 - dp(10);
                f.setLayoutParams(new AbsListView.LayoutParams(-1, w * 9 / 16 + dp(10)));
                f.setTag(c);
                v = f;
            } else c = (Cell) v.getTag();
            String src = photos.get(i);
            boolean not = out.contains(src);
            c.note.setVisibility(not ? View.VISIBLE : View.GONE);
            c.pic.setAlpha(not ? 0.35f : 1f);
            v.setContentDescription("Photo " + (i + 1) + " of " + photos.size() + (not ? ", excluded" : ""));
            if (src.equals(c.src) && c.pic.getDrawable() != null) return v;
            c.src = src;
            Bitmap b = thumbs.get(src);
            c.pic.setImageBitmap(b);
            if (b == null) small.execute(() -> {
                if (!src.equals(c.src)) return; // scrolled past already
                Bitmap t = thumbs.get(src);
                if (t == null) t = thumb(src);
                if (t == null) return;
                thumbs.put(src, t);
                Bitmap done = t;
                runOnUiThread(() -> { if (src.equals(c.src)) c.pic.setImageBitmap(done); });
            });
            return v;
        }
    };

    /** The photo as the home screen shows it, small. */
    private Bitmap thumb(String src) {
        try {
            int w = getResources().getDisplayMetrics().widthPixels * 2 / 9, h = w * 9 / 16;
            Bitmap b = MainActivity.decode(this, src, w);
            if (b == null) return null;
            Bitmap t = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(t);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            Preview.drawCrop(c, b, w, h, p);
            p.setShader(new LinearGradient(0, 0, 0, h, DepthClock.SHADE, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            DepthClock.draw(c, this, time, date, Depth.load(this, src), null, 0, w);
            return t;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- full screen

    private void open(int i) {
        if (i < 0 || i >= photos.size()) return;
        at = i;
        look = null;
        effect = true;
        String src = photos.get(i);
        face.removeCallbacks(forward);
        viewer.setVisibility(View.VISIBLE);
        viewer.requestFocus();
        describe();
        large.execute(() -> {
            if (at < 0 || at >= photos.size() || !src.equals(photos.get(at))) return; // already at another one
            Bitmap b = MainActivity.decode(this, src, getResources().getDisplayMetrics().widthPixels);
            Depth.Look l = Depth.load(this, src);
            String title = Depth.caption(this, src);
            runOnUiThread(() -> {
                if (isDestroyed() || at < 0 || !src.equals(photos.get(at))) return;
                photo.setImageBitmap(b);
                look = l;
                caption = title;
                describe();
                // The clock first, then the subject comes forward: that is what the effect does.
                face.show(null, 0);
                if (effect) face.postDelayed(forward, 700);
            });
        });
    }

    private String caption = "";
    private final Runnable forward = () -> { if (at >= 0 && look != null) face.show(look, anim()); };

    private long anim() { return "off".equals(Prefs.str(this, "anim", "full")) ? 0 : 900; }

    private void describe() {
        about.setText((at + 1) + " of " + photos.size() + (out.contains(photos.get(at)) ? "  ·  Excluded" : "")
                + (caption.isEmpty() || look == null ? "" : "  ·  " + caption)
                + "\nLeft or Right: other photos   ·   Up or Down: effect " + (effect ? "off" : "on") + "   ·   OK: exclude or remove");
    }

    private void close() {
        int i = at;
        at = -1;
        look = null;
        face.removeCallbacks(forward);
        viewer.setVisibility(View.GONE);
        photo.setImageDrawable(null);
        grid.requestFocus();
        grid.setSelection(i);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (at < 0) return super.dispatchKeyEvent(e);
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN, first = down && e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT:
                int to = at + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                if (down && e.getRepeatCount() % 4 == 0 && to >= 0 && to < photos.size()) open(to);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
                if (!first || look == null) return true;
                face.removeCallbacks(forward);
                effect = !effect;
                if (effect) face.show(look, anim()); else face.uncut(anim() / 2);
                describe();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                if (first) okDown = true;
                else if (!down && okDown) { okDown = false; options(at); }
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    @Override
    public void onBackPressed() { if (at >= 0) close(); else super.onBackPressed(); }

    // ---------------------------------------------------------------- exclude and remove

    private void options(int i) {
        if (i < 0 || i >= photos.size()) return;
        String src = photos.get(i);
        boolean not = out.contains(src);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setItems(new String[]{not ? "Use this photo again" : "Exclude  (not shown when only these photos are used)", "Remove…"}, (d, which) -> {
                    if (which == 1) { askRemove(src); return; }
                    if (!Depth.exclude(this, src, !not)) { toast("That couldn't be saved"); return; }
                    if (not) out.remove(src); else out.add(src);
                    changed();
                    toast(not ? "Used again" : "Excluded");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askRemove(String src) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Remove this photo?")
                .setMessage(Depth.isSaved(this, src) ? "The saved copy is deleted and the photo won't be saved again. This can't be undone."
                        : "It won't get the depth effect again. The photo itself is not deleted. This can't be undone.")
                .setPositiveButton("Remove", (d, w) -> {
                    int i = photos.indexOf(src);
                    if (i < 0) return;
                    Depth.drop(this, src);
                    photos.remove(i);
                    out.remove(src);
                    thumbs.remove(src);
                    changed();
                    toast("Removed");
                    if (at < 0) return;
                    if (photos.isEmpty()) { at = 0; close(); } else open(Math.min(i, photos.size() - 1));
                })
                .setNegativeButton("Cancel", null)
                .show()
                .getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    /** Settings and the home screen pick another photo if theirs is no longer used. */
    private void changed() {
        changed = true;
        setResult(RESULT_OK);
        listChanged();
        if (at >= 0 && at < photos.size()) describe();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!changed) return;
        changed = false;
        if (Depth.only(this)) { // the list got shorter or longer: stay at the photo on screen
            int i = Depth.saved(this, Prefs.str(this, "wallSource", "builtin")).indexOf(Frost.shown);
            if (i >= 0) Prefs.sp(this).edit().putInt("wallIndex", i).apply();
        }
        Prefs.bump(this);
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
}
