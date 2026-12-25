package io.github.gassanhirra.depthlauncher;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.ResultReceiver;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * Finds the subject of a picture with a small neural network (U²-Netp), 10 to 30 seconds each. In
 * its own process: its memory goes back when it's done, and a fault in it can't take Home down.
 */
public class DepthService extends Service {
    private static final int N = 320, W = Depth.W, H = Depth.H;
    private static final float[] MEAN = {.485f, .456f, .406f}, STD = {.229f, .224f, .225f};

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable leave = () -> { stopSelf(); Process.killProcess(Process.myPid()); };
    private OrtSession session;

    static void ask(Context c, String src, ResultReceiver done) {
        try { c.startService(new Intent(c, DepthService.class).putExtra("src", src).putExtra("done", done)); }
        catch (RuntimeException e) { Log.w("depthlauncher", "depth: " + e); } // Home isn't in front any more
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String src = i == null ? null : i.getStringExtra("src");
        if (src == null) { handler.post(leave); return START_NOT_STICKY; }
        ResultReceiver done = i.getParcelableExtra("done");
        handler.removeCallbacks(leave);
        work.execute(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            try { analyse(src); }
            catch (Throwable t) { Log.w("depthlauncher", "depth: " + t); }
            Bundle b = new Bundle();
            b.putString("src", src);
            if (done != null) done.send(0, b);
            handler.post(() -> { handler.removeCallbacks(leave); handler.postDelayed(leave, 10_000); });
        });
        return START_NOT_STICKY;
    }

    private void analyse(String src) throws Exception {
        long t0 = android.os.SystemClock.elapsedRealtime();
        Depth.begin(this, src);
        Bitmap photo = MainActivity.decode(this, src, 2 * W);
        if (photo == null) { Depth.write(this, src, "no"); return; }
        Bitmap mid = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        new Canvas(mid).drawBitmap(photo, Depth.crop(photo, W, H), new Paint(Paint.FILTER_BITMAP_FLAG));
        photo.recycle();
        byte[] mask = refine(mid, run(Bitmap.createScaledBitmap(mid, N, N, true)));
        Depth.clean(mask);
        int[] place = Depth.place(this, mask, null);
        String why = Depth.why;
        int looks = 1;
        if (place == null) { // small figures get lost in the whole photo: look at the square in the middle
            int[] around = Depth.around(mask), part = {(W - H) / 2, 0, H};
            mask = look(mid, part);
            place = Depth.place(this, mask, part);
            why += "; " + Depth.why;
            looks++;
            if (place == null) { // and then closely at what little there was
                int[] closer = Depth.around(mask);
                if (closer == null) closer = around;
                if (closer != null) {
                    mask = look(mid, closer);
                    place = Depth.place(this, mask, closer);
                    why += "; " + Depth.why;
                    looks++;
                }
            }
        }
        if (place != null) Depth.save(this, src, mask, place); else Depth.write(this, src, "no");
        Log.i("depthlauncher", "depth: " + src.substring(src.lastIndexOf('/') + 1) + (place == null ? " no effect (" + why + ")" : " clock at " + place[0] + "/" + place[5] + (looks > 1 ? ", look " + looks : ""))
                + ", " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms");
    }

    /** The mask from only a square {left, top, side} of the picture, enlarged. */
    private byte[] look(Bitmap mid, int[] part) throws Exception {
        int s = part[2];
        Bitmap b = Bitmap.createScaledBitmap(Bitmap.createBitmap(mid, part[0], part[1], s, s), W, H, true);
        byte[] wide = refine(b, run(Bitmap.createScaledBitmap(b, N, N, true))), mask = new byte[W * H];
        for (int y = 0; y < s; y++) for (int x = 0; x < s; x++) mask[(part[1] + y) * W + part[0] + x] = wide[y * H / s * W + x * W / s];
        Depth.clean(mask);
        return mask;
    }

    private float[] run(Bitmap small) throws Exception {
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        if (session == null) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(5 << 20);
            try (InputStream in = getAssets().open("u2netp.onnx")) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            }
            OrtSession.SessionOptions so = new OrtSession.SessionOptions();
            so.setIntraOpNumThreads(2); // half the processor, so Home stays smooth
            session = env.createSession(o.toByteArray(), so);
        }
        int[] px = new int[N * N];
        small.getPixels(px, 0, N, 0, 0, N, N);
        int max = 1;
        for (int p : px) max = Math.max(max, Math.max(p >> 16 & 255, Math.max(p >> 8 & 255, p & 255)));
        FloatBuffer fb = ByteBuffer.allocateDirect(4 * 3 * N * N).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int c = 0; c < 3; c++) for (int p : px) fb.put(((p >> (16 - 8 * c) & 255) / (float) max - MEAN[c]) / STD[c]);
        fb.rewind();
        float[] out = new float[N * N];
        try (OnnxTensor t = OnnxTensor.createTensor(env, fb, new long[]{1, 3, N, N});
             OrtSession.Result r = session.run(Collections.singletonMap(session.getInputNames().iterator().next(), t))) {
            ((OnnxTensor) r.get(0)).getFloatBuffer().get(out);
        }
        return out;
    }

    /** Guided filter: snaps the coarse mask to the picture's own edges. */
    private static byte[] refine(Bitmap pic, float[] small) {
        int[] px = new int[W * H]; pic.getPixels(px, 0, W, 0, 0, W, H);
        float[] g = new float[W * H], p = new float[W * H];
        for (int i = 0; i < px.length; i++) g[i] = ((px[i] >> 16 & 255) * .299f + (px[i] >> 8 & 255) * .587f + (px[i] & 255) * .114f) / 255f;
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) { // bilinear
            float fx = Math.max(0, Math.min(N - 1.001f, (x + .5f) * N / W - .5f)), fy = Math.max(0, Math.min(N - 1.001f, (y + .5f) * N / H - .5f));
            int ix = (int) fx, iy = (int) fy, q = iy * N + ix; float u = fx - ix, v = fy - iy;
            p[y * W + x] = (small[q] * (1 - u) + small[q + 1] * u) * (1 - v) + (small[q + N] * (1 - u) + small[q + N + 1] * u) * v;
        }
        int r = 8; float eps = 1e-4f;
        float[] gg = new float[W * H], gp = new float[W * H];
        for (int i = 0; i < g.length; i++) { gg[i] = g[i] * g[i]; gp[i] = g[i] * p[i]; }
        float[] mg = box(g, r), mp = box(p, r); gg = box(gg, r); gp = box(gp, r);
        for (int i = 0; i < g.length; i++) { float k = (gp[i] - mg[i] * mp[i]) / (gg[i] - mg[i] * mg[i] + eps); gg[i] = k; gp[i] = mp[i] - k * mg[i]; }
        gg = box(gg, r); gp = box(gp, r);
        byte[] out = new byte[W * H];
        for (int i = 0; i < out.length; i++) { float v = ((gg[i] * g[i] + gp[i]) - .35f) / .4f; out[i] = (byte) Math.round(255 * Math.max(0, Math.min(1, v))); }
        return out;
    }

    /** Mean over a square, any radius at the same cost. */
    private static float[] box(float[] s, int r) {
        float[] t = new float[W * H], d = new float[W * H];
        for (int y = 0; y < H; y++) { double sum = 0; int n = 0; for (int x = -r; x < W; x++) { if (x + r < W) { sum += s[y * W + x + r]; n++; } if (x - r - 1 >= 0) { sum -= s[y * W + x - r - 1]; n--; } if (x >= 0) t[y * W + x] = (float) (sum / n); } }
        for (int x = 0; x < W; x++) { double sum = 0; int n = 0; for (int y = -r; y < H; y++) { if (y + r < H) { sum += t[(y + r) * W + x]; n++; } if (y - r - 1 >= 0) { sum -= t[(y - r - 1) * W + x]; n--; } if (y >= 0) d[y * W + x] = (float) (sum / n); } }
        return d;
    }
}
